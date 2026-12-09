(ns kevinpy.dry
  "dry: jscpd clones in the production source."
  (:require [babashka.fs :as fs]
            [kevincore.jscpd :as jscpd]
            [kevincore.outcome :as outcome]
            [kevincore.shell :as shell]
            [kevinpy.artifacts :as artifacts]
            [kevinpy.pins :as pins]
            [kevinpy.project :as project]
            [kevinpy.tools :as tools]))

(defn- jscpd-args [dir config root files]
  (let [max-bytes (reduce max 0 (map #(fs/size (fs/path root %)) files))]
    (into (vec (rest pins/jscpd))
          (concat ["--format" "python" "--min-tokens" "30" "--min-lines" "5"
                   "--max-lines" (str (inc max-bytes))
                   "--max-size" (str (inc max-bytes) "b")
                   "--reporters" "json" "--output" (str dir) "--config" (str config)
                   "--absolute" "--no-gitignore" "--silent" "--noTips" "--"]
                  (map #(str (fs/path root %)) (sort files))))))

(defn- run-jscpd [dir config root files]
  (spit (str config) "{}\n")
  (let [exit (shell/run (first pins/jscpd) (jscpd-args dir config root files))]
    (when-not (zero? exit)
      (throw (outcome/usage-error (str "jscpd failed (exit " exit ")"))))))

(defn- jscpd-report [{:keys [root] :as project} files]
  (let [dir (artifacts/run-dir project "jscpd")
        report (fs/path dir "jscpd-report.json")]
    (if (empty? files)
      (spit (str report) "{\"duplicates\":[]}\n")
      (run-jscpd dir (fs/path dir "jscpd.json") root files))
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
