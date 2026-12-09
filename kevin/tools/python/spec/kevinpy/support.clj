(ns kevinpy.support
  "Scratch Git repositories with a uv project, and a scripted uv, for the specs."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [cheshire.core :as json]
            [kevincore.git :as git]
            [kevincore.shell :as shell]))

(def identity-env
  {"GIT_AUTHOR_NAME" "Kevin" "GIT_AUTHOR_EMAIL" "kevin@example.com"
   "GIT_COMMITTER_NAME" "Kevin" "GIT_COMMITTER_EMAIL" "kevin@example.com"})

(defn write [dir file text]
  (let [path (fs/path dir file)]
    (fs/create-dirs (fs/parent path))
    (spit (str path) text)))

(defn with-repo
  "A Git repository holding a committed uv project, with `respond` answering
  every uv and uvx call as {:exit :out :err}."
  [respond run]
  (fs/create-dirs "tmp")
  (let [dir (str (fs/canonicalize (fs/create-temp-dir {:dir "tmp" :prefix "kevin-py spec-"})))
        shell process/shell]
    (try
      (git/git ["init" "-q" "-b" "main"] :dir dir)
      (write dir ".gitignore" "tmp/\n")
      (write dir "pyproject.toml" "[project]\nname = \"demo\"\n")
      (write dir "src/demo/calc.py" "def a():\n    return 1\n")
      (write dir "tests/test_calc.py" "def test_a():\n    pass\n")
      (git/git ["add" "-A"] :dir dir)
      (process/shell {:dir dir :extra-env identity-env :out :string} "git" "commit" "-qm" "seed")
      (with-redefs [fs/which (fn [program & _] (when (#{"uv" "uvx" "git" "node" "npx"} program) program))
                    process/shell (fn [opts & args]
                                    (let [cmd (or (:cmd opts) args)]
                                      (cond
                                        (= "git" (first cmd)) (apply shell opts args)
                                        (= "--version" (second cmd)) {:exit 0 :out "1.0\n"}
                                        :else
                                        (merge {:exit 0 :out "" :err ""} (respond dir (vec cmd))))))]
        (binding [*out* (java.io.StringWriter.) shell/*dir* dir]
          (run dir)))
      (finally (fs/delete-tree dir)))))

(defn probe? [cmd] (some #{"-c"} cmd))

(defn after [flag cmd] (second (drop-while #(not= flag %) cmd)))

(defn coverage-run [report-files]
  (fn [_ cmd]
    (cond
      (probe? cmd) {}
      (some #{"json"} cmd) (do (spit (after "-o" cmd)
                                     (json/generate-string {"files" report-files "totals" {}}))
                               {})
      :else {})))

(defn radon-calc [cmd]
  (when (= "uvx" (first cmd))
    {:out (json/generate-string
           {"src/demo/calc.py" [{"type" "function" "name" "a" "lineno" 1 "endline" 2
                                 "complexity" 1 "closures" []}]})}))

(defn mutation-run [results]
  (fn [_ cmd]
    (cond
      (radon-calc cmd) (radon-calc cmd)
      (some #{"results"} cmd) {:out results}
      :else {})))
