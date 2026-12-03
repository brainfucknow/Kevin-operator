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
(def ^:private assembly-extensions #{"dll" "exe"})

(defn- extension [path]
  (str/lower-case (or (fs/extension path) "")))

(defn- solution-filter? [path]
  (= "slnf" (extension path)))

(defn- solution-target? [path]
  (or (solution-extensions (extension path)) (solution-filter? path)))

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

(defn- read-global-json [config]
  (try
    (binding [factory/*json-factory* (factory/make-json-factory {:allow-comments true})]
      (json/parse-string (str/replace-first (slurp (str config)) #"^\uFEFF" "")))
    (catch Exception e
      (throw (outcome/usage-error (str "could not read " config ": " (ex-message e)))))))

(defn- native-mtp? [root]
  (when-let [config (->> (iterate fs/parent root)
                         (take-while some?)
                         (map #(fs/path % "global.json"))
                         (some #(when (fs/regular-file? %) %)))]
    (.equalsIgnoreCase "Microsoft.Testing.Platform"
                       (get-in (read-global-json config) ["test" "runner"]))))

(def ^:private value-options
  #{"-s" "--settings" "-e" "--environment" "--filter" "--test-adapter-path"
    "-l" "--logger" "-o" "--output" "--artifacts-path" "-d" "--diag"
    "--results-directory" "--collect" "--blame-crash-dump-type" "--blame-hang-dump-type"
    "--blame-hang-timeout" "-c" "--configuration" "-f" "--framework" "-v" "-verbosity"
    "--verbosity" "-r" "--runtime" "-a" "--arch" "--os" "-p" "--property"
    "--root-directory" "--results-directory-layout" "--config-file"
    "--diagnostic-output-directory" "--max-parallel-test-modules" "--minimum-expected-tests"
    "--report-trx-filename" "--coverage-output" "--coverage-output-format" "--coverage-settings"})

(defn- duplicate-target []
  (outcome/usage-error "multiple dotnet test targets; select one project or solution"))

(defn- msbuild-slash-switch? [arg]
  (boolean (re-find #"(?i)^/(?:[\w-]+[:=]|(?:m|maxcpucount|nologo|nr|nodereuse|bl|binarylogger|restore|noconsolelogger|norc|noautoresponse)$)" arg)))

(def ^:private named-targets #{"--project" "--solution" "--test-modules"})

(defn- named-target [mtp? option path]
  (when-not mtp?
    (throw (outcome/usage-error (str option " requires native Microsoft.Testing.Platform; use a positional path with VSTest"))))
  (when (or (str/blank? path) (str/starts-with? path "-"))
    (throw (outcome/usage-error (str option " requires a target " (if (= "--test-modules" option) "expression" "path")))))
  {:option option :path path})

(defn- positional-target? [root mtp? arg]
  (and (not (str/starts-with? arg "-"))
       (not (msbuild-slash-switch? arg))
       (or (not mtp?)
           (let [ext (extension arg)]
             (or (project-extensions ext) (solution-target? arg) (assembly-extensions ext)
                 (fs/directory? (fs/path root arg)))))))

(defn- take-option-value? [option inline-value next-arg]
  (and (nil? inline-value) (value-options option) next-arg (not= "--" next-arg)))

(defn- read-test-argument [root mtp? [arg & more]]
  (let [[option value] (str/split arg #"[=:]" 2)
        next-arg (first more)]
    (cond
      (named-targets option)
      {:target (named-target mtp? option (or value next-arg))
       :tail (if value more (rest more))}

      (take-option-value? option value next-arg)
      {:forward [arg next-arg] :tail (rest more)}

      (positional-target? root mtp? arg)
      {:target {:path arg} :tail more}

      :else {:forward [arg] :tail more})))

(defn- combine-targets [mtp? current new]
  (cond
    (nil? new) current
    (nil? current) new
    (and (not mtp?) (every? #(assembly-extensions (extension (:path %))) [current new])) current
    :else (throw (duplicate-target))))

(defn- test-arguments [root mtp? original]
  (loop [args original target nil remaining []]
    (if (or (empty? args) (= "--" (first args)))
      {:target target :remaining (into remaining args)}
      (let [{next-target :target :keys [forward tail]} (read-test-argument root mtp? args)]
        (recur tail (combine-targets mtp? target next-target) (into remaining forward))))))

(defn- solution-files [files]
  (filter #(solution-extensions (extension %)) files))

(defn- matching-solution [dir mtp? solution project]
  (let [solution-name (fs/strip-ext (fs/file-name solution))
        project-name (fs/strip-ext (fs/file-name project))]
    (if (if mtp? (= solution-name project-name) (.equalsIgnoreCase ^String solution-name project-name))
      solution
      (throw (outcome/usage-error (str dir ": ambiguous project or solution; specify the file"))))))

(defn- choose-project [dir projects]
  (let [[generic & others] (filter #(= "proj" (extension %)) projects)]
    (if (and (= 2 (count projects)) generic (empty? others))
      generic
      (throw (outcome/usage-error (str dir ": multiple projects; specify the project file"))))))

(defn- choose-directory-target [dir mtp? [solution & other-solutions] [project & other-projects :as projects]]
  (cond
    (seq other-solutions)
    (throw (outcome/usage-error (str dir ": multiple solutions; specify the solution file")))

    (seq other-projects)
    (choose-project dir projects)

    (and solution project)
    (matching-solution dir mtp? solution project)

    :else (or solution project)))

(defn- explicit-directory
  "Resolves the runner's immediate project/solution search in an explicit directory."
  [dir option mtp?]
  (let [files (filter fs/regular-file? (fs/list-dir dir))
        solution-only? (= "--solution" option)
        projects (when-not solution-only? (filter #(str/ends-with? (extension %) "proj") files))]
    (or (choose-directory-target dir mtp? (solution-files files) projects)
        (throw (outcome/usage-error (str dir ": no " (if solution-only? "solution" "project or solution") " file found"))))))

(defn- explicit-file [root mtp? {:keys [path option]}]
  (let [file (.resolve root path)
        selected (if (fs/directory? file) (explicit-directory file option mtp?) file)]
    (when-not (fs/regular-file? selected)
      (throw (outcome/usage-error (str path ": dotnet test target does not exist"))))
    (when (and (= "--solution" option) (not (solution-target? selected)))
      (throw (outcome/usage-error (str path ": --solution requires a .sln, .slnx, or .slnf file or a solution directory"))))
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

(defn- prebuilt-target? [{:keys [option path]}]
  (or (= "--test-modules" option)
      (and path (nil? option) (assembly-extensions (extension path)))))

(defn- selected-projects [root file]
  (let [ext (when file (extension file))]
    (cond
      (nil? file) (walked-projects root)
      (solution-extensions ext) (solution-projects root file)
      (project-extensions ext) [file]
      :else (throw (outcome/usage-error (str file ": expected a .NET project or solution"))))))

(defn- whole-run-prefix [root mtp? target file]
  (cond
    ;; MTP only considers the first unmatched argument for positional targets.
    (and mtp? target (nil? (:option target))) [(:path target)]
    (and (nil? target) file) (cond->> [(relative-path root file)] mtp? (into ["--solution"]))
    :else []))

(defn select-projects
  "Returns sorted paths relative to root, a whole-run argument list split around
  its filter, and the original arguments with the target removed for fan-out."
  [root args]
  (let [mtp? (native-mtp? root)
        {:keys [target remaining]} (test-arguments root mtp? args)
        prebuilt? (boolean (prebuilt-target? target))
        file (cond
               (nil? target) (implicit-solution root mtp?)
               (not prebuilt?) (explicit-file root mtp? target))
        prefix (whole-run-prefix root mtp? target file)
        whole-run-only? (or prebuilt? (boolean (some-> file solution-filter?)))]
    {:projects (into (sorted-set) (map (partial relative-path root))
                     (selected-projects root (when-not whole-run-only? file)))
     :mtp? mtp?
     :whole-run-only? whole-run-only?
     :prefix prefix
     :args (if (and target (empty? prefix)) args remaining)
     :remaining remaining}))
