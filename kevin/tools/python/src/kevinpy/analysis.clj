(ns kevinpy.analysis
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [kevincore.jscpd :as jscpd]
            [kevincore.outcome :as outcome]
            [kevincore.shell :as shell]
            [kevinpy.artifacts :as artifacts]
            [kevinpy.coverage :as coverage]
            [kevinpy.crap :as crap]
            [kevinpy.project :as project]
            [kevinpy.pytest :as pytest]
            [kevinpy.radon :as radon]
            [kevinpy.tools :as tools]
            [kevinpy.uv :as uv]))

(defn- measure [project uv-args data-file raw]
  (let [exit (uv/run project uv-args
                     (concat ["python" "-m" "coverage" "run" "-m"] (rest (uv/pytest-args project))
                             (pytest/ordinary-args (:pytest project)))
                     data-file)
        {:keys [status message]} (pytest/outcome "coverage" exit)]
    (when message (println (str "kevin py: " message)))
    (when (zero? status)
      (let [exit (uv/run project uv-args ["python" "-m" "coverage" "json" "-q" "--data-file" data-file "-o" raw]
                         data-file)]
        (when-not (and (zero? exit) (fs/regular-file? raw))
          (throw (outcome/usage-error (str "coverage json failed (exit " exit ") for " data-file))))))
    status))

(defn- collect-coverage
  "Runs the ordinary tests under coverage.py. On success writes the production
  report and returns {:status 0 :data line-data}; otherwise leaves no report."
  [{:keys [root prefix] :as project} files]
  (let [uv-args (uv/supply project ["pytest" "coverage"])
        dir (artifacts/run-dir project "coverage")
        data-file (str (fs/path dir ".coverage"))
        raw (str (fs/path dir "raw.json"))
        report (fs/path dir "coverage.json")
        status (try (measure project uv-args data-file raw)
                    (catch Exception e (fs/delete-tree dir) (throw e)))]
    (if (zero? status)
      (let [selected (coverage/select-report (artifacts/json-report "coverage.py" raw) prefix files root)
            data (coverage/line-data selected prefix root)]
        (fs/delete-if-exists raw)
        (fs/delete-if-exists data-file)
        (spit (str report) (json/generate-string selected {:pretty true}))
        (println (str "coverage written to " report))
        {:status 0 :data data})
      (do (fs/delete-tree dir) {:status status}))))

(defn coverage [project]
  (let [files (project/source-files project)
        changed (project/changed-lines project files)
        {:keys [status data]} (collect-coverage project files)]
    (when (zero? status)
      (let [[hits total] (coverage/changed-coverage data changed)]
        (println (format "changed lines covered: %d/%d%s" hits total
                         (if (zero? total) " (no coverage data for changed lines)" "")))))
    status))

(defn radon-report [{:keys [root]} files]
  (let [{:keys [exit out]} (binding [shell/*dir* root]
                             (shell/capture (first uv/radon)
                                            (concat (rest uv/radon) ["cc" "-j" "--"] (sort files))))]
    (when-not (zero? exit)
      (throw (outcome/usage-error (str "radon failed (exit " exit ")"))))
    (artifacts/parse-json "radon" out)))

(defn crap [project]
  (let [files (project/source-files project)
        scoped (if (:all project) files (set (keys (project/changed-lines project files))))]
    (if (empty? scoped)
      (do (println "no changed production Python files to score") 0)
      (let [{:keys [status data]} (collect-coverage project files)]
        (if (zero? status)
          (shell/emit (crap/review (crap/score (radon/functions (radon-report project scoped)) data)))
          status)))))

(defn- jscpd-report [{:keys [root] :as project} files]
  (let [dir (artifacts/run-dir project "jscpd")
        report (fs/path dir "jscpd-report.json")
        config (fs/path dir "jscpd.json")]
    (if (empty? files)
      (spit (str report) "{\"duplicates\":[]}\n")
      (do
        (spit (str config) "{}\n")
        (let [max-bytes (reduce max 0 (map #(fs/size (fs/path root %)) files))
              args (into (vec (rest tools/jscpd))
                         (concat ["--format" "python" "--min-tokens" "30" "--min-lines" "5"
                                  "--max-lines" (str (inc max-bytes))
                                  "--max-size" (str (inc max-bytes) "b")
                                  "--reporters" "json" "--output" (str dir) "--config" (str config)
                                  "--absolute" "--no-gitignore" "--silent" "--noTips" "--"]
                                 (map #(str (fs/path root %)) (sort files))))
              exit (shell/run (first tools/jscpd) args)]
          (when-not (zero? exit)
            (throw (outcome/usage-error (str "jscpd failed (exit " exit ")")))))))
    (let [json (artifacts/json-report "jscpd" report)]
      (when-not (vector? (get json "duplicates"))
        (throw (outcome/usage-error (str "jscpd report is missing its duplicates array: " report))))
      (println (str "jscpd report written to " report))
      json)))

(defn dry [project]
  (tools/require-tools "dry" ["Node.js" "npx"])
  (let [files (project/source-files project)
        changed (project/changed-lines project files)
        report (jscpd-report project files)
        known (when changed (merge (zipmap files (repeat #{})) changed))]
    (shell/emit (jscpd/review (jscpd/parse-clones report) known (:root project)))))
