(ns kevinpy.policy-spec
  (:require [kevinpy.coverage :as coverage]
            [kevinpy.crap :as crap]
            [kevinpy.layout :as layout]
            [kevinpy.mutation :as mutation]
            [kevinpy.options :as options]
            [kevinpy.pytest :as pytest]
            [kevinpy.radon :as radon]
            [speclj.core :refer [describe it should should-not should= should-throw]]))

(describe "Python command options"
  (it "keeps repeatable groups and extras and the pytest arguments apart"
    (let [opts (options/parse "test" ["--group" "test" "--group=lint" "--extra" "io"
                                      "--locked" "--project" "a b" "--" "-k" "x"])]
      (should= ["test" "lint"] (:groups opts))
      (should= ["io"] (:extras opts))
      (should= "a b" (:project opts))
      (should= true (:locked opts))
      (should= ["-k" "x"] (:pytest opts))))
  (it "takes pytest arguments only for test, coverage, crap and mutate"
    (doseq [command ["test" "coverage" "crap" "mutate"]]
      (should= ["-x"] (:pytest (options/parse command ["--" "-x"]))))
    (doseq [command ["property" "dry" "tools"]]
      (should-throw clojure.lang.ExceptionInfo (str command " does not accept pytest arguments")
                    (options/parse command ["--" "-x"]))))
  (it "rejects options that have no meaning for the command"
    (should-throw clojure.lang.ExceptionInfo "test does not accept --all"
                  (options/parse "test" ["--all"]))
    (should-throw clojure.lang.ExceptionInfo "dry does not accept --locked"
                  (options/parse "dry" ["--locked"]))
    (should-throw clojure.lang.ExceptionInfo "--group requires a value"
                  (options/parse "test" ["--group=" "x"]))
    (should-throw clojure.lang.ExceptionInfo "--list takes no value"
                  (options/parse "mutate" ["--list=yes"]))))

(describe "pytest selection"
  (it "excludes marked cases from an ordinary run"
    (should= ["-m" "not property"] (pytest/ordinary-args []))
    (should= ["-k" "calc" "-m" "not property"] (pytest/ordinary-args ["-k" "calc"])))
  (it "keeps the exclusion when the caller passes its own marker expression"
    (should= ["-x" "-m" "not property and (slow or fast)"]
             (pytest/ordinary-args ["-m" "slow" "-x" "-mslow or fast"])))
  (it "selects only marked cases for property"
    (should= ["-m" "property"] pytest/property-args)))

(describe "pytest exit status"
  (it "maps pytest exits for the ordinary runs"
    (should= 0 (:status (pytest/outcome "test" 0)))
    (should= 1 (:status (pytest/outcome "test" 1)))
    (let [{:keys [status message]} (pytest/outcome "coverage" 5)]
      (should= 1 status)
      (should (re-find #"zero tests.*python_files" message)))
    (doseq [exit [2 3 4 127]]
      (let [{:keys [status message]} (pytest/outcome "crap" exit)]
        (should= 2 status)
        (should (re-find (re-pattern (str "pytest exit " exit)) message)))))
  (it "passes a property run that selects zero marked cases"
    (let [{:keys [status message]} (pytest/outcome "property" 5)]
      (should= 0 status)
      (should= "zero property cases ran" message))
    (should= 1 (:status (pytest/outcome "property" 1)))
    (should= 2 (:status (pytest/outcome "property" 4)))))

(describe "Python file layout"
  (it "classes files under test directories and with test names as tests"
    (doseq [file ["tests/helpers.py" "pkg/test/data.py" "tests/conftest.py" "calc_test.py"
                  "src/demo/test_calc.py" "conftest.py"]]
      (should (layout/test-file? file))
      (should-not (layout/production-file? file))))
  (it "keeps other Python files as production source"
    (doseq [file ["src/demo/testing.py" "src/demo/calc.py" "testbed.py" "src/latest/a.py"]]
      (should (layout/production-file? file)))
    (should-not (layout/production-file? "src/demo/calc.pyi")))
  (it "names a module as mutmut does"
    (should= "demo.calc" (layout/module-name "src/demo/calc.py"))
    (should= "demo" (layout/module-name "src/demo/__init__.py"))
    (should= "pkg.mod" (layout/module-name "pkg/mod.py"))))

(def radon-report
  {"src/demo/calc.py"
   [{"type" "function" "name" "outer" "lineno" 10 "endline" 20 "complexity" 1
     "closures" [{"type" "function" "name" "inner" "lineno" 11 "endline" 14 "complexity" 5
                  "closures" [{"type" "function" "name" "deep" "lineno" 12 "endline" 13
                               "complexity" 1 "closures" []}]}]}
    {"type" "class" "name" "Box" "lineno" 30 "endline" 32 "complexity" 2
     "methods" [{"type" "method" "name" "size" "classname" "Box" "lineno" 31 "endline" 32
                 "complexity" 1 "closures" []}]}
    {"type" "method" "name" "size" "classname" "Box" "lineno" 31 "endline" 32
     "complexity" 1 "closures" []}]})

(describe "radon functions"
  (it "lists functions, methods and nested functions but no class entries"
    (should= [["outer" 10 20 1 [[11 14]]]
              ["outer.inner" 11 14 5 [[12 13]]]
              ["outer.inner.deep" 12 13 1 []]
              ["Box.size" 31 32 1 []]]
             (mapv (juxt :name :line :last-line :complexity :nested)
                   (get (radon/functions radon-report) "src/demo/calc.py"))))
  (it "keeps only top-level functions and methods as mutation units"
    (should= [["outer" nil] ["size" "Box"]]
             (mapv (juxt :name :classname)
                   (get (radon/mutation-units radon-report) "src/demo/calc.py"))))
  (it "rejects a file radon could not read"
    (should-throw clojure.lang.ExceptionInfo "radon could not analyse bad.py: invalid syntax"
                  (radon/functions {"bad.py" {"error" "invalid syntax"}}))))

(describe "coverage.py reports"
  (it "keeps production files, keyed from the Git root"
    (let [report {"meta" {"version" "7.18.0"}
                  "files" {"src/demo/calc.py" {"executed_lines" [1 2] "missing_lines" [3]}
                           "tests/test_calc.py" {"executed_lines" [1] "missing_lines" []}}
                  "totals" {}}
          selected (coverage/select-report report "proj/" #{"proj/src/demo/calc.py"})]
      (should= {"proj/src/demo/calc.py" {:executed #{1 2} :missing #{3}}}
               (coverage/line-data selected "proj/"))
      (should= ["src/demo/calc.py"] (keys (get selected "files")))
      (should= nil (get selected "totals"))))
  (it "rejects a report without per-file line lists"
    (should-throw clojure.lang.ExceptionInfo "coverage.py JSON lacks line lists for a.py"
                  (coverage/line-data {"files" {"a.py" {"executed_lines" [1]}}} "")))
  (it "counts changed lines that have coverage data"
    (let [data {"a.py" {:executed #{1 2} :missing #{3}}}]
      (should= [1 2] (coverage/changed-coverage data {"a.py" #{2 3 4}}))
      (should= [0 0] (coverage/changed-coverage data {"a.py" #{9} "b.py" #{1}})))))

(def ^:private crap-units (get (radon/functions radon-report) "src/demo/calc.py"))

(def ^:private crap-data {:executed #{10 11 12 13 15} :missing #{14 16 20 31 32}})

(describe "Python CRAP"
  (it "measures a function without the lines of its nested functions"
    (should= 0.5 (crap/line-coverage crap-data (first crap-units)))
    (should= 0.5 (crap/line-coverage crap-data (second crap-units))))
  (it "counts a function with no measured lines as covered and a file without data as uncovered"
    (should= 1.0 (crap/line-coverage {:executed #{} :missing #{}} (first crap-units)))
    (should= 0.0 (crap/line-coverage nil (first crap-units))))
  (it "scores each function and fails above ten"
    (let [scored (crap/score {"src/demo/calc.py" crap-units} {})
          by-name (into {} (map (juxt :name identity)) scored)]
      (should= 30.0 (:crap (by-name "outer.inner")))
      (should= 2.0 (:crap (by-name "outer")))
      (should= 1 (:status (crap/review scored)))
      (should= 0 (:status (crap/review (crap/score {"src/demo/calc.py" crap-units}
                                                  {"src/demo/calc.py" {:executed (set (range 1 40))
                                                                       :missing #{}}})))))))

(def ^:private mutation-units (radon/mutation-units radon-report))

(describe "Python mutation selection"
  (it "selects the top-level units that changed lines touch"
    (should= [["outer" "demo.calc.x_outer__mutmut_"]]
             (mapv (juxt :name :prefix) (mutation/eligible mutation-units {"src/demo/calc.py" #{12}} ""))))
  (it "names methods with mutmut's class separator, from the project directory"
    (should= ["demo.calc.xǁBoxǁsize__mutmut_"]
             (mapv :prefix (mutation/eligible {"p/src/demo/calc.py" (get mutation-units "src/demo/calc.py")}
                                              {"p/src/demo/calc.py" #{32}} "p/"))))
  (it "ignores units no changed line touches"
    (should= [] (mutation/eligible mutation-units {"src/demo/calc.py" #{25}} "")))
  (it "gives mutmut top-level source directories and the top-level files that hold a selected unit"
    (should= ["main.py" "pkg" "src"]
             (mutation/source-paths "p/" ["p/src/demo/calc.py" "p/pkg/a.py" "p/main.py" "p/other.py"]
                                    [{:file "p/main.py"} {:file "p/src/demo/calc.py"}]))))

(def ^:private mutmut-results
  (mutation/parse-results (str "    demo.calc.x_f__mutmut_1: killed\n"
                               "    demo.calc.x_f__mutmut_2: no tests\n"
                               "    demo.calc.x_g__mutmut_1: survived\n"
                               "    demo.calc.x_f2__mutmut_1: survived\n")))

(describe "mutmut outcomes"
  (it "keeps the results of the selected functions only"
    (should= ["demo.calc.x_f__mutmut_1" "demo.calc.x_f__mutmut_2"]
             (keys (mutation/select-results mutmut-results ["demo.calc.x_f__mutmut_"]))))
  (it "counts the selected mutants by outcome"
    (should= {"killed" 1 "no tests" 1}
             (mutation/tally mutmut-results ["demo.calc.x_f__mutmut_"])))
  (it "fails on any selected mutant that is not killed"
    (should= 1 (mutation/verdict {"killed" 1 "no tests" 1}))
    (should= 1 (mutation/verdict {"suspicious" 1}))
    (should= 0 (mutation/verdict {"killed" 4 "caught by type check" 1}))
    (should= 0 (mutation/verdict {}))))
