(ns kevinpy.hardening-spec
  "Command-level behavior that the adapter specs leave open: help, missing
  prerequisites, the options handed to child processes and report details."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.string :as str]
            [kevinpy.cli :as cli]
            [kevinpy.mutation :as mutation]
            [kevinpy.project :as project]
            [kevinpy.pytest :as pytest]
            [kevinpy.support :refer [after coverage-run mutation-run probe? with-repo write]]
            [kevinpy.tools :as tools]
            [kevinpy.uv :as uv]
            [speclj.core :refer [describe it should should-contain should-not-contain should= should-throw]]))

(defn- without-uv [run]
  (with-redefs [fs/which (fn [program & _] (when (#{"git" "node" "npx"} program) program))]
    (run)))

(defn- recording
  "Runs `run` with every process call (options and command) added to `seen`."
  [seen run]
  (let [scripted process/shell]
    (with-redefs [process/shell (fn [opts & args]
                                  (swap! seen conj [opts (vec (or (:cmd opts) args))])
                                  (apply scripted opts args))]
      (run))))

(defn- failure-message [thunk]
  (try (thunk) nil (catch clojure.lang.ExceptionInfo e (ex-message e))))

(defn- continuing?
  "Whether every recorded call whose command satisfies `match?` continues past a failing exit."
  [seen match?]
  (let [calls (filter (fn [[_ cmd]] (match? cmd)) @seen)]
    (and (seq calls) (every? (fn [[opts _]] (true? (:continue opts))) calls))))

(describe "kevin py help"
  (it "prints the usage and exits 0 without a command or for a help request"
    (doseq [args [[] ["help"] ["--help"] ["-h"] ["test" "--help"] ["mutate" "-h"]]]
      (let [output (with-out-str (should= 0 (cli/main args)))]
        (should-contain "usage: kevin py" output))))
  (it "rejects an unknown command"
    (should (str/starts-with? (failure-message #(cli/main ["nope"])) "unknown command 'nope'\nusage:"))))

(describe "kevin py without uv"
  (it "requires uv for every command except dry"
    (with-repo (fn [_ _] {})
      (fn [dir]
        (without-uv
         (fn []
           (doseq [command ["test" "property" "coverage" "crap" "mutate"]]
             (should-throw clojure.lang.ExceptionInfo (str command " requires uv. Run kevin py tools")
                           (cli/main [command "--project" dir]))))))))
  (it "runs dry without uv"
    (with-repo (fn [_ cmd]
                 (when (= "npx" (first cmd))
                   (spit (str (after "--output" cmd) "/jscpd-report.json") "{\"duplicates\":[]}")
                   {}))
      (fn [dir]
        (without-uv
         (fn [] (should= 0 (cli/main ["dry" "--project" dir])))))))
  (it "lists the tools that need uv as unavailable and exits 2"
    (with-repo (fn [_ _] {})
      (fn [_]
        (without-uv
         (fn []
           (let [output (with-out-str (should= 2 (cli/main ["tools"])))]
             (doseq [label ["uv" "Python" "pytest" "coverage.py" "mutmut"]]
               (should-contain (str label ": unavailable") output))
             (should-contain "Node.js: 1.0" output))))))))

(describe "kevin py tools"
  (it "names the version of each tool uv supplies"
    (with-repo (fn [_ _] {})
      (fn [_]
        (let [output (with-out-str (should= 0 (cli/main ["tools"])))]
          (should-contain "pytest: the project's own, else 9.0.3 through uv" output)
          (should-contain "coverage.py: the project's own, else 7.18.0 through uv" output)
          (should-contain (if (tools/windows?) "mutmut: unavailable" "mutmut: 3.9.0 through uv") output)))))
  (it "keeps going when a probe exits with an error"
    (let [seen (atom [])]
      (with-repo (fn [_ _] {})
        (fn [_]
          (recording seen #(with-out-str (cli/main ["tools"])))
          (should (continuing? seen #(= ["uv" "--version"] %))))))))

(describe "kevin py continues past failing child processes"
  (it "reads the exit of the uv probe and of mutmut results itself"
    (let [seen (atom [])]
      (with-repo (mutation-run "    demo.calc.x_a__mutmut_1: killed\n")
        (fn [dir]
          (write dir "src/demo/calc.py" "def a():\n    return 2\n")
          (recording seen #(with-out-str (cli/main ["mutate" "--project" dir])))
          (should (continuing? seen probe?))
          (should (continuing? seen #(some #{"results"} %))))))))

(describe "kevin py project directory"
  (it "rejects a directory that does not exist, is a file or lies outside the worktree"
    (with-repo (fn [_ _] {})
      (fn [dir]
        (let [outside (str (fs/create-temp-dir {:prefix "kevin-py outside-"}))]
          (try
            (write outside "pyproject.toml" "[project]\nname = \"other\"\n")
            (doseq [requested [(str dir "/missing") (str dir "/pyproject.toml") outside]]
              (should-throw clojure.lang.ExceptionInfo
                            (str "the project must be a directory in the Git worktree " dir ": " requested)
                            (project/load-project {:project requested})))
            (finally (fs/delete-tree outside)))))))
  (it "resolves a relative project path against the current directory"
    (with-repo (fn [_ _] {})
      (fn [dir]
        (let [loaded (project/load-project {:project "tests/.."})]
          (should= dir (:dir loaded))
          (should= "" (:prefix loaded))))))
  (it "renders a nested project's prefix with Git's forward slashes on Windows"
    (with-repo (fn [_ _] {})
      (fn [dir]
        (with-redefs [fs/file-separator "\\"
                      fs/relativize (fn [_ _] "services\\api")]
          (should= "services/api/" (:prefix (project/load-project {:project dir})))))))
  (it "leaves symbolic links out of the project files"
    (with-repo (fn [_ _] {})
      (fn [dir]
        (fs/create-sym-link (fs/path dir "src/demo/link.py") (fs/path dir "src/demo/calc.py"))
        (let [files (project/project-files (project/load-project {:project dir}))]
          (should-contain "src/demo/calc.py" files)
          (should-not-contain "src/demo/link.py" files))))))

(describe "kevin py pytest marker expressions"
  (it "combines a separate -m expression with the exclusion"
    (should= ["-m" "not property and (slow)"] (pytest/ordinary-args ["-m" "slow"]))))

(describe "kevin py mutant selection"
  (it "keeps the results that match any prefix"
    (let [results {"a.x_f__mutmut_1" "killed" "b.x_g__mutmut_1" "survived" "c.x_h__mutmut_1" "killed"}]
      (should= {"a.x_f__mutmut_1" "killed" "b.x_g__mutmut_1" "survived"}
               (mutation/select-results results ["a.x_f__mutmut_" "b.x_g__mutmut_"]))
      (should= {"killed" 1 "survived" 1}
               (mutation/tally results ["a.x_f__mutmut_" "b.x_g__mutmut_"])))))

(describe "kevin py uv environment"
  (it "uses the given coverage data file, else one under tmp/python"
    (with-repo (fn [_ _] {})
      (fn [dir]
        (let [loaded (project/load-project {:project dir})]
          (should= "elsewhere/.coverage" (get (uv/environment loaded "elsewhere/.coverage") "COVERAGE_FILE"))
          (should= (str dir "/tmp/python/coverage/.coverage") (get (uv/environment loaded nil) "COVERAGE_FILE"))))))
  (it "prints pytest's message for a run that selects zero tests, and nothing for a clean run"
    (with-repo (fn [_ cmd] (if (probe? cmd) {} {:exit 5}))
      (fn [dir]
        (should-contain "kevin py: pytest selected zero tests" (with-out-str (cli/main ["test" "--project" dir])))))
    (with-repo (fn [_ _] {})
      (fn [dir]
        (should-not-contain "kevin py:" (with-out-str (should= 0 (cli/main ["test" "--project" dir]))))))))

(describe "kevin py coverage reports"
  (it "prints pytest's message when the tests select nothing, and nothing when they pass"
    (with-repo (fn [_ cmd] (if (probe? cmd) {} {:exit 5}))
      (fn [dir]
        (should-contain "kevin py: pytest selected zero tests"
                        (with-out-str (should= 1 (cli/main ["coverage" "--project" dir]))))))
    (with-repo (coverage-run {})
      (fn [dir]
        (should-not-contain "kevin py:" (with-out-str (should= 0 (cli/main ["coverage" "--project" dir])))))))
  (it "fails when coverage json fails or leaves no report"
    (doseq [[exit writes?] [[1 true] [1 false] [0 false]]]
      (with-repo (fn [_ cmd]
                   (cond
                     (probe? cmd) {}
                     (some #{"json"} cmd) (do (when writes? (spit (after "-o" cmd) "{}")) {:exit exit})
                     :else {}))
        (fn [dir]
          (should (str/starts-with? (failure-message #(cli/main ["coverage" "--project" dir]))
                                    (str "coverage json failed (exit " exit ") for ")))))))
  (it "writes an indented report and says when no changed line has data"
    (with-repo (coverage-run {"src/demo/calc.py" {"executed_lines" [1] "missing_lines" [2]}})
      (fn [dir]
        (let [output (with-out-str (should= 0 (cli/main ["coverage" "--project" dir])))
              [report] (fs/glob dir "tmp/coverage/run-*/coverage.json")]
          (should-contain "changed lines covered: 0/0 (no coverage data for changed lines)" output)
          (should-contain "\n  " (slurp (str report)))))))
  (it "does not say that when a changed line has data"
    (with-repo (coverage-run {"src/demo/calc.py" {"executed_lines" [1] "missing_lines" [2]}})
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (let [output (with-out-str (should= 0 (cli/main ["coverage" "--project" dir])))]
          (should-contain "changed lines covered: 0/1\n" output)
          (should-not-contain "no coverage data" output))))))

(def ^:private clone-report
  (fn [dir]
    (let [side (fn [] {"name" (str dir "/src/demo/calc.py") "start" 1 "end" 2})]
      (json/generate-string {"duplicates" [{"tokens" 50 "lines" 5 "firstFile" (side) "secondFile" (side)}]}))))

(defn- jscpd-writing [report calls]
  (fn [dir cmd]
    (when (= "npx" (first cmd))
      (swap! calls conj cmd)
      (spit (str (after "--output" cmd) "/jscpd-report.json") (report dir))
      {})))

(describe "kevin py dry"
  (it "sizes the clone search by the largest production file"
    (let [calls (atom [])]
      (with-repo (jscpd-writing (constantly "{\"duplicates\":[]}") calls)
        (fn [dir]
          (should= 0 (cli/main ["dry" "--project" dir]))
          (let [cmd (first @calls)]
            (should= "23" (after "--max-lines" cmd))
            (should= "23b" (after "--max-size" cmd)))))))
  (it "sizes the search for an empty file as one"
    (let [calls (atom [])]
      (with-repo (jscpd-writing (constantly "{\"duplicates\":[]}") calls)
        (fn [dir]
          (fs/delete (fs/path dir "src/demo/calc.py"))
          (write dir "src/demo/empty.py" "")
          (should= 0 (cli/main ["dry" "--project" dir]))
          (let [cmd (first @calls)]
            (should= "1" (after "--max-lines" cmd))
            (should= "1b" (after "--max-size" cmd)))))))
  (it "runs no jscpd without production source"
    (let [calls (atom [])]
      (with-repo (jscpd-writing (constantly "{\"duplicates\":[]}") calls)
        (fn [dir]
          (fs/delete (fs/path dir "src/demo/calc.py"))
          (should-contain "jscpd report written to" (with-out-str (should= 0 (cli/main ["dry" "--project" dir]))))
          (should= [] @calls)))))
  (it "passes a clone that touches no changed line, and fails it under --all"
    (let [calls (atom [])]
      (with-repo (jscpd-writing clone-report calls)
        (fn [dir]
          (should= 0 (cli/main ["dry" "--project" dir]))
          (should= 1 (cli/main ["dry" "--all" "--project" dir]))))))
  (it "fails a clone that touches a changed line"
    (let [calls (atom [])]
      (with-repo (jscpd-writing clone-report calls)
        (fn [dir]
          (write dir "src/demo/calc.py" "def a():\n    return 2\n")
          (should= 1 (cli/main ["dry" "--project" dir])))))))

(defn- listing [entry]
  (fn [_ cmd]
    (when (= "uvx" (first cmd))
      {:out (json/generate-string {"src/demo/calc.py" [entry]})})))

(describe "kevin py mutate"
  (it "lists a function with its file, line and mutant prefix"
    (with-repo (listing {"type" "function" "name" "a" "lineno" 1 "endline" 2 "complexity" 1 "closures" []})
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (should-contain "src/demo/calc.py:1  a  demo.calc.x_a__mutmut_*\n"
                        (with-out-str (should= 0 (cli/main ["mutate" "--list" "--project" dir])))))))
  (it "lists a method with its class"
    (with-repo (listing {"type" "method" "name" "m" "classname" "K" "lineno" 1 "endline" 2
                         "complexity" 1 "closures" []})
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (should-contain "src/demo/calc.py:1  K.m  demo.calc.xǁKǁm__mutmut_*\n"
                        (with-out-str (should= 0 (cli/main ["mutate" "--list" "--project" dir])))))))
  (it "writes an indented outcomes report"
    (with-repo (mutation-run "    demo.calc.x_a__mutmut_1: killed\n")
      (fn [dir]
        (write dir "src/demo/calc.py" "def a():\n    return 2\n")
        (should= 0 (cli/main ["mutate" "--project" dir]))
        (let [[report] (fs/glob dir "tmp/mutation/run-*/outcomes.json")]
          (should-contain "\n  " (slurp (str report))))))))
