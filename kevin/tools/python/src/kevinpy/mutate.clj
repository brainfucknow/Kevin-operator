(ns kevinpy.mutate
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.string :as str]
            [kevincore.outcome :as outcome]
            [kevincore.shell :as shell]
            [kevinpy.analysis :as analysis]
            [kevinpy.artifacts :as artifacts]
            [kevinpy.mutation :as mutation]
            [kevinpy.project :as project]
            [kevinpy.pytest :as pytest]
            [kevinpy.radon :as radon]
            [kevinpy.tools :as tools]
            [kevinpy.uv :as uv]))

(def ^:private launcher
  "Runs mutmut with the source paths and pytest arguments kevin py chose, on
  top of the project's own mutmut configuration."
  "import json, os, sys
from pathlib import Path
import mutmut.configuration as configuration

settings = json.loads(os.environ['KEVIN_PY_MUTMUT'])
configuration._guess_source_paths = lambda: settings['source_paths']
config = configuration._load_config()
config.source_paths = [Path(p) for p in settings['source_paths']]
config.resolved_mutated_source_paths = [
    (Path.cwd() / config.mutants_dir / p).resolve() for p in settings['source_paths']]
config.pytest_add_cli_args = list(config.pytest_add_cli_args) + settings['pytest_args']
configuration._config = config

from mutmut.__main__ import cli
sys.argv = ['mutmut'] + sys.argv[1:]
cli()
")

(defn- source-paths
  "mutmut's source paths: the top-level directories of production source, and
  the top-level files that hold a selected function."
  [{:keys [prefix]} files selected]
  (let [top (fn [file] (first (str/split (subs file (count prefix)) #"/")))
        dirs (keep #(let [relative (subs % (count prefix))]
                      (when (str/includes? relative "/") (top %)))
                   files)
        tops (keep #(let [relative (subs (:file %) (count prefix))]
                      (when-not (str/includes? relative "/") relative))
                   selected)]
    (vec (sort (set (concat dirs tops))))))

(defn- copy-project [{:keys [root prefix] :as project} target]
  (doseq [file (project/project-files project)
          :when (not (str/starts-with? file "tmp/"))
          :let [destination (fs/path target (subs file (count prefix)))]]
    (fs/create-dirs (fs/parent destination))
    (fs/copy (fs/path root file) destination {:replace-existing true})))

(defn- mutmut [project uv-args copy env args capture?]
  (binding [shell/*dir* (str copy)]
    (if capture?
      (let [{:keys [exit out err]} (process/shell
                                    {:dir (str copy) :out :string :err :string :continue true
                                     :extra-env env
                                     :cmd (into ["uv"] (concat uv-args ["python" "../mutmut_launcher.py"] args))})]
        (when-not (zero? exit)
          (throw (outcome/usage-error (str "mutmut " (first args) " failed (exit " exit "): " (str/trim err)))))
        out)
      (let [exit (shell/run "uv" (concat uv-args ["python" "../mutmut_launcher.py"] args) env)]
        (when-not (zero? exit)
          (throw (outcome/usage-error (str "mutmut run failed (exit " exit ") in " copy))))))))

(defn- run-mutants [project files selected]
  (let [dir (artifacts/run-dir project "mutation")
        copy (fs/path dir "project")
        outcomes (fs/path dir "outcomes.json")
        prefixes (mapv :prefix selected)
        uv-args (uv/supply project ["pytest" "mutmut"])
        env (assoc (uv/environment project nil)
                   "KEVIN_PY_MUTMUT" (json/generate-string
                                      {:source_paths (source-paths project files selected)
                                       :pytest_args (pytest/ordinary-args (:pytest project))}))]
    (copy-project project copy)
    (spit (str (fs/path dir "mutmut_launcher.py")) launcher)
    (mutmut project uv-args copy env (into ["run" "--max-children" "4"] (map #(str % "*") prefixes)) false)
    (let [results (mutation/parse-results (mutmut project uv-args copy env ["results" "--all" "true"] true))
          selected-results (into (sorted-map) (filter (fn [[name _]] (some #(str/starts-with? name %) prefixes))) results)
          counts (into (sorted-map) (mutation/tally results prefixes))]
      (spit (str outcomes) (json/generate-string {:counts counts :mutants selected-results} {:pretty true}))
      (println (str "mutants: " (count selected-results)
                    (apply str (map (fn [[status n]] (str ", " status " " n)) counts))))
      (println (str "mutation outcomes written to " outcomes))
      (mutation/verdict counts))))

(defn- print-selection [selected]
  (doseq [{:keys [file line name classname prefix]} selected]
    (println (str file ":" line "  " (when classname (str classname ".")) name "  " prefix "*"))))

(defn mutate [{:keys [list prefix] :as project}]
  (when (tools/windows?)
    (throw (outcome/usage-error "mutate needs mutmut, which does not run on native Windows; use WSL")))
  (let [files (project/source-files project)
        changed (project/changed-lines project files)
        selected (if (empty? changed)
                   []
                   (mutation/eligible (radon/mutation-units (analysis/radon-report project (keys changed)))
                                      changed prefix))]
    (cond
      (empty? selected) (do (println "no eligible functions") 0)
      list (do (print-selection selected) 0)
      :else (let [{:keys [status]} (uv/pytest "mutate" project (pytest/ordinary-args (:pytest project)))]
              (if (zero? status)
                (run-mutants project files selected)
                status)))))
