(ns kevinpy.uv
  "Running Python tools through uv in the project's environment."
  (:require [babashka.process :as process]
            [clojure.string :as str]
            [kevincore.outcome :as outcome]
            [kevincore.shell :as shell]
            [kevinpy.artifacts :as artifacts]
            [kevinpy.pins :as pins]
            [kevinpy.pytest :as pytest]))

(defn- base-args [{:keys [locked dir groups extras]}]
  (into ["run" (if locked "--locked" "--frozen") "--project" dir]
        (concat (mapcat #(vector "--group" %) groups)
                (mapcat #(vector "--extra" %) extras))))

(defn environment
  "Scratch locations that keep Python's caches and data files under tmp/."
  [project coverage-file]
  {"PYTHONPYCACHEPREFIX" (artifacts/scratch-dir project "pycache")
   "HYPOTHESIS_STORAGE_DIRECTORY" (artifacts/scratch-dir project "hypothesis")
   "COVERAGE_FILE" (or coverage-file (str (artifacts/scratch-dir project "coverage") "/.coverage"))})

(def ^:private find-modules
  "import importlib.util, sys; print(' '.join(m for m in sys.argv[1:] if importlib.util.find_spec(m) is None))")

(defn- uv-error [{:keys [exit err]}]
  (outcome/usage-error (str "uv failed (exit " exit ")"
                            (when-not (str/blank? err) (str ":\n" (str/trim err))))))

(defn supply
  "The uv run arguments for the project, with --with for each of `modules` the
  project's environment cannot import. Stops with uv's message when uv fails."
  [project modules]
  (let [args (into ["uv"] (concat (base-args project) ["python" "-c" find-modules] modules))
        result (process/shell {:dir (:dir project) :out :string :err :string :continue true
                               :cmd args :extra-env (environment project nil)})]
    (when-not (zero? (:exit result)) (throw (uv-error result)))
    (into (base-args project)
          (mapcat #(vector "--with" (pins/requirements %)))
          (remove str/blank? (str/split (str/trim (:out result)) #"\s+")))))

(defn pytest-args
  "pytest with its cache under tmp/, and tmp/ left out of collection."
  [{:keys [root] :as project}]
  ["-m" "pytest" "-o" (str "cache_dir=" (artifacts/scratch-dir project "pytest-cache"))
   (str "--ignore=" root "/tmp")])

(defn run
  "Runs `args` after uv run's own arguments `uv-args` in the project directory."
  ([project uv-args args] (run project uv-args args nil))
  ([project uv-args args coverage-file]
   (binding [shell/*dir* (:dir project)]
     (shell/run "uv" (concat uv-args args) (environment project coverage-file)))))

(defn pytest
  "Runs pytest with the selection `selection`; returns kevinpy.pytest/outcome."
  [command project selection]
  (let [uv-args (supply project ["pytest"])
        exit (run project uv-args (concat ["python"] (pytest-args project) selection))
        {:keys [message] :as result} (pytest/outcome command exit)]
    (when message (println (str "kevin py: " message)))
    result))

(defn radon-report
  "radon's complexity report for `files`, paths from the Git root."
  [{:keys [root]} files]
  (let [{:keys [exit out]} (binding [shell/*dir* root]
                             (shell/capture (first pins/radon)
                                            (concat (rest pins/radon) ["cc" "-j" "--"] (sort files))))]
    (when-not (zero? exit)
      (throw (outcome/usage-error (str "radon failed (exit " exit ")"))))
    (artifacts/parse-json "radon" out)))
