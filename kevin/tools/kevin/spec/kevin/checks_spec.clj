(ns kevin.checks-spec
  (:require [speclj.core :refer [describe it should should= should-be-nil should-not]]
            [kevin.checks :as checks]))

(def ^:private lint {:name "lint" :globs ["src/**" "*.edn"] :command "make lint"})

(defn- run [verdict failed]
  {:record "check" :checks verdict :text (checks/summary (map #(hash-map :name % :exit 1) failed) [])})

(describe "parse"
  (it "reads a name, comma-separated globs and the rest of the line as the command"
    (should= [{:name "lint" :globs ["src/**" "*.edn"] :command "make lint  --strict"}]
             (checks/parse ["lint src/**,*.edn make lint  --strict"])))

  (it "gives a line without a command a blank one"
    (should= [{:name "lint" :globs ["src/**"] :command ""} {:name "lint" :globs [] :command ""}]
             (checks/parse ["lint src/**" "lint"]))))

(describe "problems"
  (it "has none for checks with distinct names and commands"
    (should= [] (checks/problems [lint (assoc lint :name "unit")])))

  (it "names a check listed twice, a blank command and an unsafe name"
    (should= ["checks.conf: check 'lint' listed twice"
              "checks.conf: 'unit' needs <name> <glob>[,<glob>...] <command>"
              "checks.conf: check name '-x' must be letters, digits, \".\", \"_\" and \"-\""]
             (checks/problems [lint lint (assoc lint :name "unit" :command " ") (assoc lint :name "-x")]))))

(describe "matches?"
  (it "lets ** cross directories and * stay inside one"
    (should (checks/matches? "**" "a/b/c.clj"))
    (should (checks/matches? "src/**" "src/a/b.clj"))
    (should (checks/matches? "**/*.clj" "src/a/b.clj"))
    (should (checks/matches? "*.edn" "bb.edn"))
    (should-not (checks/matches? "*.edn" "src/bb.edn"))
    (should-not (checks/matches? "src/*" "src/a/b.clj")))

  (it "lets ? stand for one character that is not a slash"
    (should (checks/matches? "a?c" "abc"))
    (should-not (checks/matches? "a?c" "a/c")))

  (it "matches the whole path and reads other characters literally"
    (should-not (checks/matches? "src" "src/a"))
    (should-not (checks/matches? "a.clj" "abclj"))
    (should (checks/matches? "a+(b).clj" "a+(b).clj"))))

(describe "applies?"
  (it "is true when any glob matches any path"
    (should (checks/applies? lint ["docs/a.md" "bb.edn"])))

  (it "is false when no glob matches, and without paths"
    (should-not (checks/applies? lint ["docs/a.md"]))
    (should-not (checks/applies? lint []))))

(describe "verdict"
  (it "passes when every check exited 0, also when none ran"
    (should= "pass" (checks/verdict [{:name "a" :exit 0}]))
    (should= "pass" (checks/verdict [])))

  (it "fails when one check exited with another status"
    (should= "fail" (checks/verdict [{:name "a" :exit 0} {:name "b" :exit 2}]))))

(describe "summary"
  (it "lists the passed, failed and skipped names, one line each"
    (should= "passed: a\nfailed: b c\nskipped: d"
             (checks/summary [{:name "a" :exit 0} {:name "b" :exit 1} {:name "c" :exit 127}] ["d"])))

  (it "leaves out a line without a name"
    (should= "skipped: d" (checks/summary [] ["d"])))

  (it "says so when there is no check at all"
    (should= "no checks" (checks/summary [] []))))

(describe "names"
  (it "reads the names of one line of a summary"
    (let [text (checks/summary [{:name "a" :exit 0} {:name "b" :exit 1} {:name "c" :exit 1}] ["d"])]
      (should= ["b" "c"] (checks/names "failed" text))
      (should= ["a"] (checks/names "passed" text))))

  (it "is empty for a line the text lacks"
    (should= [] (checks/names "failed" "passed: a"))
    (should= [] (checks/names "failed" nil))))

(describe "stuck?"
  (it "is true after three failed runs in a row on the same checks"
    (should (checks/stuck? [(run "fail" ["a"]) {:record "question"} (run "fail" ["a"]) (run "fail" ["a"])])))

  (it "is false with fewer runs, a pass among the newest three, or other failed checks"
    (should-not (checks/stuck? [(run "fail" ["a"]) (run "fail" ["a"])]))
    (should-not (checks/stuck? [(run "fail" ["a"]) (run "pass" []) (run "fail" ["a"]) (run "fail" ["a"])]))
    (should-not (checks/stuck? [(run "fail" ["a"]) (run "fail" ["a" "b"]) (run "fail" ["a"])]))))

(describe "refusal"
  (it "asks for a run when the task has no check record"
    (should= "this stage hands off only after its checks pass; run: kevin check t-1"
             (checks/refusal "t-1" nil nil)))

  (it "names the commit of a failed run"
    (should= "checks failed at abc1234; fix the failures, then run: kevin check t-1"
             (checks/refusal "t-1" {:checks "fail" :commit "abc1234"} true)))

  (it "refuses files that changed after the pass"
    (should= "files changed since the checks passed at abc1234; run: kevin check t-1"
             (checks/refusal "t-1" {:checks "pass" :commit "abc1234"} false)))

  (it "is nil for a pass on the same files"
    (should-be-nil (checks/refusal "t-1" {:checks "pass" :commit "abc1234"} true))))
