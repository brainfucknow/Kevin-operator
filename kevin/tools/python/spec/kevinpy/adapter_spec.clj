(ns kevinpy.adapter-spec
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.string :as str]
            [kevincore.git :as git]
            [kevincore.shell :as shell]
            [kevinpy.cli :as cli]
            [kevinpy.project :as project]
            [speclj.core :refer [describe it should should-contain should-not-contain should= should-throw]]))

(def ^:private identity-env
  {"GIT_AUTHOR_NAME" "Kevin" "GIT_AUTHOR_EMAIL" "kevin@example.com"
   "GIT_COMMITTER_NAME" "Kevin" "GIT_COMMITTER_EMAIL" "kevin@example.com"})

(defn- write [dir file text]
  (let [path (fs/path dir file)]
    (fs/create-dirs (fs/parent path))
    (spit (str path) text)))

(defn- with-repo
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

(defn- probe? [cmd] (some #{"-c"} cmd))

(defn- after [flag cmd] (second (drop-while #(not= flag %) cmd)))

(describe "kevin py project"
  (it "rejects a directory without pyproject.toml"
    (with-repo (fn [_ cmd] (throw (ex-info "unexpected" {:cmd cmd})))
      (fn [dir]
        (should-throw clojure.lang.ExceptionInfo (str "pyproject.toml is missing in " dir "/src")
                      (project/load-project {:project (str dir "/src")})))))
  (it "keeps tests, test directories and tmp/ out of production source"
    (with-repo (fn [_ _] {})
      (fn [dir]
        (write dir "src/demo/testing.py" "x = 1\n")
        (write dir "calc_test.py" "x = 1\n")
        (write dir "tests/helpers.py" "x = 1\n")
        (write dir "tmp/copy/a.py" "x = 1\n")
        (should= #{"src/demo/calc.py" "src/demo/testing.py"}
                 (set (project/source-files (project/load-project {:project dir}))))))))

(describe "kevin py runs through uv"
  (it "supplies pytest when the project cannot import it and leaves out marked cases"
    (let [runs (atom [])]
      (with-repo (fn [_ cmd]
                   (if (probe? cmd) {:out "pytest\n"} (do (swap! runs conj cmd) {:exit 0})))
        (fn [dir]
          (should= 0 (cli/main ["test" "--group" "test" "--project" dir "--" "-k" "a"]))
          (let [[cmd] @runs]
            (should= ["uv" "run" "--frozen"] (take 3 cmd))
            (should= "test" (after "--group" cmd))
            (should= "pytest==9.0.2" (after "--with" cmd))
            (should= "not property" (last cmd))
            (should-contain "-k" cmd))))))
  (it "uses the project's own pytest and --locked when asked"
    (let [runs (atom [])]
      (with-repo (fn [_ cmd] (when-not (probe? cmd) (swap! runs conj cmd)) {})
        (fn [dir]
          (should= 0 (cli/main ["property" "--locked" "--project" dir]))
          (should-not-contain "--with" (first @runs))
          (should-contain "--locked" (first @runs))
          (should= ["-m" "property"] (take-last 2 (first @runs)))))))
  (it "stops with uv's message when uv cannot run the project"
    (with-repo (fn [_ _] {:exit 2 :err "error: Unable to find lockfile at `uv.lock`"})
      (fn [dir]
        (should-throw clojure.lang.ExceptionInfo "uv failed (exit 2):\nerror: Unable to find lockfile at `uv.lock`"
                      (cli/main ["test" "--project" dir])))))
  (it "maps a zero-test run to 1 and a collection error to 2"
    (doseq [[exit status] [[5 1] [2 2] [1 1]]]
      (with-repo (fn [_ cmd] (if (probe? cmd) {} {:exit exit}))
        (fn [dir] (should= status (cli/main ["test" "--project" dir])))))))

(defn- coverage-run [report-files]
  (fn [_ cmd]
    (cond
      (probe? cmd) {}
      (some #{"json"} cmd) (do (spit (after "-o" cmd)
                                     (json/generate-string {"files" report-files "totals" {}}))
                               {})
      :else {})))

(describe "kevin py coverage"
  (it "writes production files only and counts changed lines with data"
    (with-repo (coverage-run {"src/demo/calc.py" {"executed_lines" [1] "missing_lines" [2]}
                              "tests/test_calc.py" {"executed_lines" [1] "missing_lines" []}})
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (let [output (with-out-str (should= 0 (cli/main ["coverage" "--project" dir])))
              [report] (fs/glob dir "tmp/coverage/run-*/coverage.json")]
          (should-contain "changed lines covered: 0/1" output)
          (should= ["src/demo/calc.py"] (keys (get (json/parse-string (slurp (str report))) "files")))
          (should= [] (fs/glob dir "tmp/coverage/run-*/{raw.json,.coverage}"))))))
  (it "writes no report when the tests fail"
    (with-repo (fn [_ cmd] (if (probe? cmd) {} {:exit 1}))
      (fn [dir]
        (should= 1 (cli/main ["coverage" "--project" dir]))
        (should= [] (fs/glob dir "tmp/coverage/run-*"))))))

(describe "kevin py crap and mutate scope"
  (it "run no tests when no production source changed"
    (with-repo (fn [_ cmd] (throw (ex-info "unexpected tool call" {:cmd cmd})))
      (fn [dir]
        (write dir "tests/test_calc.py" "def test_a():\n    assert True\n")
        (should= 0 (cli/main ["crap" "--project" dir]))
        (should= 0 (cli/main ["mutate" "--project" dir])))))
  (it "scores the functions of changed files from radon and fresh coverage"
    (with-repo (fn [dir cmd]
                 (if (= "uvx" (first cmd))
                   {:out (json/generate-string
                          {"src/demo/calc.py" [{"type" "function" "name" "a" "lineno" 1 "endline" 2
                                                "complexity" 6 "closures" []}]})}
                   ((coverage-run {"src/demo/calc.py" {"executed_lines" [1] "missing_lines" [2]}}) dir cmd)))
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (let [output (with-out-str (should= 1 (cli/main ["crap" "--project" dir])))]
          (should (str/includes? output "src/demo/calc.py:1 a"))
          (should-contain "1 function(s), 1 over CRAP 10" output)))))
  (it "lists the changed functions for mutation without running tests"
    (with-repo (fn [_ cmd]
                 (should= "uvx" (first cmd))
                 {:out (json/generate-string
                        {"src/demo/calc.py" [{"type" "function" "name" "a" "lineno" 1 "endline" 2
                                              "complexity" 1 "closures" []}]})})
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (should-contain "demo.calc.x_a__mutmut_*"
                        (with-out-str (should= 0 (cli/main ["mutate" "--list" "--project" dir]))))))))

(defn- radon-calc [cmd]
  (when (= "uvx" (first cmd))
    {:out (json/generate-string
           {"src/demo/calc.py" [{"type" "function" "name" "a" "lineno" 1 "endline" 2
                                 "complexity" 1 "closures" []}]})}))

(defn- mutation-run [results]
  (fn [_ cmd]
    (cond
      (radon-calc cmd) (radon-calc cmd)
      (some #{"results"} cmd) {:out results}
      :else {})))

(describe "kevin py mutate"
  (it "runs mutmut on the changed functions and passes when every mutant is killed"
    (with-repo (mutation-run "    demo.calc.x_a__mutmut_1: killed\n    demo.calc.x_b__mutmut_1: survived\n")
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (let [output (with-out-str (should= 0 (cli/main ["mutate" "--project" dir])))]
          (should-contain "mutants: 1, killed 1" output)
          (should= 1 (count (fs/glob dir "tmp/mutation/run-*/outcomes.json")))))))
  (it "fails when a selected mutant survives"
    (with-repo (mutation-run "    demo.calc.x_a__mutmut_1: survived\n")
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (should= 1 (cli/main ["mutate" "--project" dir])))))
  (it "stops with mutmut's message when it cannot report results"
    (with-repo (fn [_ cmd] (if (some #{"results"} cmd) {:exit 3 :err "boom"} (radon-calc cmd)))
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (should-throw clojure.lang.ExceptionInfo "mutmut results failed (exit 3): boom"
                      (cli/main ["mutate" "--project" dir]))))))

(describe "kevin py dry"
  (it "reports the clones jscpd finds in the production source"
    (with-repo (fn [_ cmd]
                 (when (= "npx" (first cmd))
                   (spit (str (after "--output" cmd) "/jscpd-report.json") "{\"duplicates\":[]}")
                   {}))
      (fn [dir]
        (should-contain "jscpd report written to" (with-out-str (should= 0 (cli/main ["dry" "--project" dir]))))))))

(describe "kevin py tools"
  (it "lists each tool with its version and succeeds when uv is available"
    (with-repo (fn [_ _] {})
      (fn [_]
        (let [output (with-out-str (should= 0 (cli/main ["tools"])))]
          (should-contain "uv: 1.0" output)
          (should-contain "Node.js: 1.0" output))))))
