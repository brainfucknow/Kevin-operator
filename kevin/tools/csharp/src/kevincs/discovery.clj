(ns kevincs.discovery
  "Selects the projects and test target shared by .NET coverage and Expecto."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [cheshire.factory :as factory]
            [clojure.string :as str]
            [kevincore.outcome :as outcome]
            [kevincore.shell :as shell]))

(def ^:private skipped-dir-names #{"bin" "obj" "tmp" "node_modules"})
(def ^:private project-extensions #{"csproj" "fsproj" "vbproj"})
(def ^:private solution-extensions #{"sln" "slnx"})

(defn- extension [path]
  (str/lower-case (or (fs/extension path) "")))

(defn- skipped-dir? [path]
  (let [name (fs/file-name path)]
    (or (skipped-dir-names name) (str/starts-with? name "."))))

(defn- walked-projects [dir]
  (mapcat (fn [path]
            (cond
              (fs/directory? path {:nofollow-links true})
              (when-not (skipped-dir? path) (walked-projects path))

              (project-extensions (fs/extension path)) [path]))
          (fs/list-dir dir)))

(def ^:private json-comment #"//[^\r\n]*|(?s:/\*.*?\*/)")

(def ^:private jsonc-tokens
  (re-pattern (str #"\"(?:[^\"\\]|\\.)*\"" "|" json-comment
                   "|,(?=(?:\\s++|" json-comment ")*+[}\\]])")))

(defn- without-trailing-commas [contents]
  ;; Babashka 1.12.216 supports JSON comments but ignores the trailing-comma option.
  (str/replace contents jsonc-tokens #(if (= "," %) "" %)))

(defn- native-mtp? [root]
  (when-let [config (->> (iterate fs/parent root)
                         (take-while some?)
                         (map #(fs/path % "global.json"))
                         (some #(when (fs/regular-file? %) %)))]
    (= "Microsoft.Testing.Platform"
       (get-in (try
                 (binding [factory/*json-factory*
                           (factory/make-json-factory {:allow-comments true})]
                   (json/parse-string (without-trailing-commas (slurp (str config)))))
                 (catch Exception _ nil))
               ["test" "runner"]))))

(def ^:private value-options
  #{"-s" "--settings" "-e" "--environment" "--filter" "--test-adapter-path"
    "-l" "--logger" "-o" "--output" "--artifacts-path" "-d" "--diag"
    "--results-directory" "--collect" "--blame-crash-dump-type" "--blame-hang-dump-type"
    "--blame-hang-timeout" "-c" "--configuration" "-f" "--framework" "-v" "-verbosity"
    "--verbosity" "-r" "--runtime" "-a" "--arch" "--os" "-p" "--property"
    "--test-modules" "--root-directory" "--results-directory-layout" "--config-file"
    "--diagnostic-output-directory" "--max-parallel-test-modules" "--minimum-expected-tests"
    "--report-trx-filename" "--coverage-output" "--coverage-output-format" "--coverage-settings"})

(defn- duplicate-target []
  (outcome/usage-error "multiple dotnet test targets; select one project or solution"))

(defn- msbuild-slash-switch? [arg]
  (boolean (re-find #"(?i)^/(?:[\w-]+[:=]|(?:m|maxcpucount|nologo|nr|nodereuse|bl|binarylogger|restore|noconsolelogger|norc|noautoresponse)$)" arg)))

(defn- test-arguments
  "Keeps non-target arguments in order, including the separator and its tail."
  [mtp? args]
  (loop [[arg & more] args target nil remaining []]
    (cond
      (or (nil? arg) (= "--" arg))
      {:target target :remaining (if arg (into (conj remaining arg) more) remaining)}

      :else
      (let [[option value] (str/split arg #"[=:]" 2)]
        (cond
          (#{"--project" "--solution"} option)
          (do
            (when-not mtp?
              (throw (outcome/usage-error (str option " requires native Microsoft.Testing.Platform; use a positional path with VSTest"))))
            (when target (throw (duplicate-target)))
            (let [path (or value (first more))]
              (when (or (str/blank? path) (str/starts-with? path "-"))
                (throw (outcome/usage-error (str option " requires a target path"))))
              (recur (if value more (rest more))
                     {:option option :path path :tokens (if value [arg] [arg path])}
                     remaining)))

          (and (nil? value) (value-options option) (seq more) (not= "--" (first more)))
          (recur (rest more) target (conj remaining arg (first more)))

          (or (str/starts-with? arg "-") (msbuild-slash-switch? arg))
          (recur more target (conj remaining arg))

          :else
          (do
            (when target (throw (duplicate-target)))
            (recur more {:path arg :tokens [arg]} remaining)))))))

(defn- solution-files [files]
  (filter #(solution-extensions (extension %)) files))

(defn- explicit-directory
  "Resolves the runner's immediate project/solution search in an explicit directory."
  [dir option mtp?]
  (let [files (filter fs/regular-file? (fs/list-dir dir))
        [solution :as solutions] (solution-files files)
        solution-only? (= "--solution" option)
        [project :as projects] (when-not solution-only? (filter #(str/ends-with? (extension %) "proj") files))
        solutions-count (count solutions)
        projects-count (count projects)
        same-name? (if mtp? = (fn [a b] (.equalsIgnoreCase ^String a b)))]
    (cond
      (> solutions-count 1)
      (throw (outcome/usage-error (str dir ": multiple solutions; specify the solution file")))

      (and (= solutions-count 1) (= projects-count 1))
      (if (same-name? (fs/strip-ext (fs/file-name solution)) (fs/strip-ext (fs/file-name project)))
        solution
        (throw (outcome/usage-error (str dir ": ambiguous project or solution; specify the file"))))

      (> projects-count 1)
      (or (when (= projects-count 2)
            (let [generic (filter #(= "proj" (extension %)) projects)]
              (when (= 1 (count generic)) (first generic))))
          (throw (outcome/usage-error (str dir ": multiple projects; specify the project file"))))

      :else
      (or solution project
          (throw (outcome/usage-error (str dir ": no " (if solution-only? "solution" "project or solution") " file found")))))))

(defn- explicit-file [root mtp? {:keys [path option]}]
  (let [file (.resolve root path)
        selected (if (fs/directory? file) (explicit-directory file option mtp?) file)]
    (when-not (fs/regular-file? selected)
      (throw (outcome/usage-error (str path ": dotnet test target does not exist"))))
    (when (and (= "--solution" option) (not (solution-extensions (extension selected))))
      (throw (outcome/usage-error (str path ": --solution requires a .sln or .slnx file or a solution directory"))))
    selected))

(defn- implicit-solution [root mtp?]
  (let [[solution & others] (->> (fs/list-dir root) (filter fs/regular-file?) solution-files sort)]
    (when (seq others)
      (throw (outcome/usage-error
              (str "multiple solutions in " root ": "
                   (str/join ", " (map fs/file-name (cons solution others)))
                   "; select one with a positional solution path"
                   (when mtp? " or --solution PATH")))))
    solution))

(defn- relative-path [root path]
  (let [relative (str (fs/relativize root (fs/normalize path)))]
    (if (str/starts-with? relative "-") (str (fs/path "." relative)) relative)))

(defn- solution-projects [root solution]
  (let [path (relative-path root solution)
        {:keys [exit out]} (shell/capture "dotnet" ["sln" path "list"])]
    (when-not (zero? exit)
      (throw (outcome/usage-error (str "could not list projects in " path
                                      " (dotnet sln list exited " exit ")"
                                      (when-not (str/blank? out) (str ": " (str/trim out)))))))
    (let [dir (fs/parent solution)]
      (->> (str/split-lines out)
           (filter #(project-extensions (extension %)))
           (map #(.resolve dir %))))))

(defn project-target [mtp? path]
  (if mtp? ["--project" path] [path]))

(defn select-projects
  "Returns sorted paths relative to root, a whole-run argument list split around
  its filter, and the original arguments with the target removed for fan-out."
  [root args]
  (let [mtp? (native-mtp? root)
        {:keys [target remaining]} (test-arguments mtp? args)
        file (if target (explicit-file root mtp? target) (implicit-solution root mtp?))
        projects (cond
                   (nil? file) (walked-projects root)
                   (solution-extensions (extension file)) (solution-projects root file)
                   (project-extensions (extension file)) [file]
                   :else (throw (outcome/usage-error (str (:path target) ": expected a .NET project or solution"))))
        prefix (cond
                 (and target mtp? (nil? (:option target))) (:tokens target)
                 target []
                 file (if mtp? ["--solution" (relative-path root file)] [(relative-path root file)])
                 :else [])]
    {:projects (into (sorted-set) (map (partial relative-path root)) projects)
     :mtp? mtp?
     :prefix prefix
     :args (if (and target (empty? prefix)) args remaining)
     :remaining remaining}))
