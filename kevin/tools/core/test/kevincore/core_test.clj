(ns kevincore.core-test
  "Boundaries and defaults of the shared core that the language suites do not
  pin: diff edge cases, path matching, scoring thresholds, report text, git
  and process edges."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [kevincore.changes :as changes]
            [kevincore.command :as command]
            [kevincore.crap :as crap]
            [kevincore.git :as git]
            [kevincore.jscpd :as jscpd]
            [kevincore.outcome :as outcome]
            [kevincore.shell :as shell]
            [kevincore.stryker :as stryker]))

(defn- diff [& lines] (str/join "\n" lines))

(deftest diff-deletions-change-the-line-after-them
  (testing "a deletion changes the new-side line that now follows it"
    (is (= {"a.js" #{3}}
           (changes/changed-lines-from-diff
            (diff "--- a/a.js" "+++ b/a.js" "@@ -3 +2,0 @@" "-gone"))))
    (is (= {"a.js" #{10}}
           (changes/changed-lines-from-diff
            (diff "--- a/a.js" "+++ b/a.js" "@@ -10,2 +9,0 @@" "-one" "-two")))))
  (testing "a deletion at the top of the file changes line 1"
    (is (= {"a.js" #{1}}
           (changes/changed-lines-from-diff
            (diff "--- a/a.js" "+++ b/a.js" "@@ -1,2 +0,0 @@" "-one" "-two")))))
  (testing "a deletion between context lines changes the line that follows it"
    (is (= {"a.js" #{2}}
           (changes/changed-lines-from-diff
            (diff "--- a/a.js" "+++ b/a.js" "@@ -1,3 +1,2 @@"
                  " first" "-gone" " last")))))
  (testing "a contextual hunk anchors each deletion, including after the last context line"
    (is (= {"a.js" #{1 2 3}}
           (changes/changed-lines-from-diff
            (diff "--- a/a.js" "+++ b/a.js" "@@ -1,5 +1,2 @@"
                  "-one" " first" "-two" " last" "-three"
                  "\\ No newline at end of file")))))
  (testing "deletions and additions in one file"
    (is (= {"a.js" #{2 7}}
           (changes/changed-lines-from-diff
            (diff "--- a/a.js" "+++ b/a.js" "@@ -2 +2 @@" "-old" "+new" "@@ -8 +6,0 @@" "-gone")))))
  (testing "a deleted file has no new side"
    (is (= {}
           (changes/changed-lines-from-diff
            (diff "--- a/a.js" "+++ /dev/null" "@@ -1,2 +0,0 @@" "-one" "-two"))))))

(deftest diff-file-headers
  (testing "a file named twice keeps the lines found so far"
    (is (= {"a.js" #{2 9}}
           (changes/changed-lines-from-diff
            (diff "--- a/a.js" "+++ b/a.js" "@@ -1,0 +2 @@" "+x"
                  "--- a/a.js" "+++ b/a.js" "@@ -8,0 +9 @@" "+y")))))
  (testing "an added line that looks like a file header is a line, not a file"
    (is (= {"a.js" #{4 5}}
           (changes/changed-lines-from-diff
            (diff "--- a/a.js" "+++ b/a.js" "@@ -3,0 +4,2 @@" "+++ b/b.js" "+z"))))))

(deftest context-advances-the-new-side-line-number
  (is (= {"a.js" #{3 6}}
         (changes/changed-lines-from-diff
          (diff "--- a/a.js" "+++ b/a.js" "@@ -2,5 +2,5 @@"
                " first" "-old one" "+new one" " between" " between again"
                "-old two" "\\ No newline at end of file" "+new two")))))

(deftest path-matching-among-several-changed-files
  (let [changed {"src/a.js" #{1} "src/b.js" #{2}}]
    (is (= "src/b.js" (changes/to-changed-path "/elsewhere/src/b.js" changed "/repo")))
    (is (= "src/a.js" (changes/to-changed-path "/elsewhere/src/a.js" changed "/repo")))
    (is (nil? (changes/to-changed-path "/elsewhere/src/c.js" changed "/repo")))))

(deftest crap-thresholds-and-rows
  (is (false? (crap/over? crap/crap-limit {:crap 10.0})))
  (is (true? (crap/over? crap/crap-limit {:crap 10.01})))
  (is (= "ok   crap   10.0  cc   4  cov  25%  a.js:1 f"
         (crap/format-row crap/crap-limit {:crap 10.0 :complexity 4 :coverage 0.25 :file "a.js" :line 1 :name "f"})))
  (is (= "OVER crap   12.0  cc 2.5  cov  67%  a.js:1 f"
         (crap/format-row crap/crap-limit {:crap 12.0 :complexity 2.5 :coverage 0.666 :file "a.js" :line 1 :name "f"}))))

(deftest a-wrapper-may-set-its-own-crap-limit
  (let [unit {:crap 15.0 :complexity 12 :coverage 0.5 :file "a.rb" :line 1 :name "f"}]
    (is (= {:lines ["ok   crap   15.0  cc  12  cov  50%  a.rb:1 f" "1 method(s), 0 over CRAP 20"] :status 0}
           (crap/review 20 [unit] crap/format-row "method" nil)))
    (is (= {:lines ["OVER crap   20.5  cc  12  cov  50%  a.rb:1 f" "1 method(s), 1 over CRAP 20"] :status 1}
           (crap/review 20 [(assoc unit :crap 20.5)] crap/format-row "method" nil)))))

(deftest stryker-mutants-and-score
  (let [mutants (stryker/parse-mutants
                 {"files" {"a.js" {"mutants" [{"status" "Survived" "mutatorName" "M"
                                               "description" "described" "replacement" "swapped"
                                               "location" {"start" {"line" 3}}}
                                              {"status" "Killed" "mutatorName" "M"}]}}})]
    (is (= [["a.js" 0 "Killed"] ["a.js" 3 "Survived"]]
           (map (juxt :file :line :status) mutants)))
    (is (= "Survived   a.js:3  M  described" (stryker/format-mutant (second mutants))))
    (is (= "Killed     a.js:0  M" (stryker/format-mutant (first mutants)))))
  (testing "the score is the share of scored mutants that were killed"
    (let [statuses (concat (repeat 3 "Killed") ["Survived"])]
      (is (= 75.0 (:score (stryker/summarize (map (fn [s] {:status s}) statuses))))))))

(deftest jscpd-sides-need-an-overlap-to-count-as-changed
  (let [clone {:tokens 60 :lines 5 :sides [{:file "a" :start 1 :end 2} {:file "b" :start 5 :end 6}]}
        [touching] (jscpd/clones-touching-changes [clone] {"a" #{1} "b" #{9}} "/r")]
    (is (= [true false] (map :changed (:sides touching))))))

(deftest clones-print-their-size-and-every-side
  (is (= "60 tokens  a:1-2 (changed)  ==  b:5-6"
         (jscpd/format-clone {:tokens 60 :sides [{:file "a" :start 1 :end 2 :changed true} {:file "b" :start 5 :end 6}]})))
  (is (= "34 mass  a:1-2  ==  b:5-6  ==  c:7-9 (changed)"
         (jscpd/format-clone {:mass 34 :sides [{:file "a" :start 1 :end 2} {:file "b" :start 5 :end 6}
                                               {:file "c" :start 7 :end 9 :changed true}]}))))

(deftest selection-keeps-units-touching-changes-worst-first
  (let [units [{:file "a" :line 1 :last-line 3 :crap 2.0}
               {:file "a" :line 5 :last-line 9 :crap 8.0}
               {:file "b" :line 1 :last-line 9 :crap 30.0}]]
    (is (= [8.0 2.0] (map :crap (crap/select units {"a" #{3 6}}))))
    (is (= [30.0 8.0 2.0] (map :crap (crap/select units nil))))))

(deftest outcomes
  (is (true? (:usage (ex-data (outcome/usage-error "m")))))
  (is (= [0 1 2] [outcome/exit-ok outcome/exit-findings outcome/exit-usage])))

(defn with-out-str-status [f]
  (let [result (volatile! nil)]
    (with-out-str (vreset! result (f)))
    @result))

(deftest shell-edges
  (is (= 1 (with-out-str-status #(shell/run "false" []))))
  (is (= 0 (with-out-str-status #(shell/run "true" []))))
  (is (true? (shell/available? "bb")))
  (is (false? (shell/available? "no-such-command-xyz"))))

(deftest run-adds-and-shows-environment-variables
  (let [printed (with-out-str (is (= 4 (shell/run "bash" ["-c" "exit $SFX"] {"SFX" "4"}))))]
    (is (= "$ SFX=4 bash -c exit $SFX\n" printed))))

(deftest capture-shows-the-command-and-keeps-its-output
  (let [printed (with-out-str (is (= {:exit 3 :out "report\n"}
                                     (shell/capture "bash" ["-c" "echo report; exit 3"]))))]
    (is (= "$ bash -c echo report; exit 3\n" printed)))
  (is (thrown-with-msg? Exception #"no-such-command-xyz"
                        (with-out-str (shell/capture "no-such-command-xyz" [])))))

(deftest capture-can-keep-stderr-separate-from-stdout
  (with-out-str
    (is (= {:exit 3 :out "result\n" :err "diagnostic\n"}
           (shell/capture "bash" ["-c" "echo result; echo diagnostic >&2; exit 3"]
                          {:err :string})))))

(deftest warnings-go-to-stderr
  (let [err (java.io.StringWriter.)
        out (with-out-str (binding [*err* err] (shell/warn "kevin-x" "look here")))]
    (is (= "" out))
    (is (= "kevin-x: warning: look here\n" (str err)))))

;; Git, in scratch repositories.

(defn- sh [dir & args]
  (apply p/shell {:dir (str dir) :out :string :err :string} args))

(defn- scratch-repo
  "A repository whose only branch is `branch`, with one committed file."
  [branch]
  (let [dir (str (fs/canonicalize (fs/create-temp-dir {:prefix "kevincore-git"})))]
    (sh dir "git" "init" "--quiet" (str "--initial-branch=" branch))
    (sh dir "git" "config" "user.email" "t@example.com")
    (sh dir "git" "config" "user.name" "T")
    (sh dir "git" "config" "commit.gpgsign" "false")
    (spit (str (fs/path dir "a.js")) "one\n")
    (sh dir "git" "add" ".")
    (sh dir "git" "commit" "--quiet" "-m" "base")
    dir))

(defmacro with-repo [[sym branch] & body]
  `(let [~sym (scratch-repo ~branch)]
     (try ~@body (finally (fs/delete-tree ~sym)))))

(deftest git-reports-its-own-failures
  (with-repo [dir "main"]
    (is (str/starts-with? (try (git/git ["rev-parse" "--verify" "nope"] :dir dir)
                               (catch clojure.lang.ExceptionInfo e (ex-message e)))
                          "git rev-parse --verify nope: "))
    (is (= (str dir) (git/repo-root :dir dir)))))

(deftest refs-are-checked-in-the-given-or-bound-directory
  (with-repo [dir "only-here"]
    (is (true? (git/ref-exists? "only-here" dir)))
    (is (false? (git/ref-exists? "nope" dir)))
    (binding [shell/*dir* dir]
      (is (true? (git/ref-exists? "only-here" nil))))))

(deftest the-default-base-is-the-first-existing-candidate
  (with-repo [dir "main"]
    (is (= "main" (git/default-base dir))))
  (with-repo [dir "trunk"]
    (is (= "no base branch found; pass --base <ref> or set KEVIN_BASE"
           (try (git/default-base dir) (catch clojure.lang.ExceptionInfo e (ex-message e))))))
  (is (= "main" (git/first-existing ["nope" nil "main" "master"] #{"main" "master"})))
  (is (nil? (git/first-existing [nil "nope"] #{"main"})))
  (is (= "feature" (git/base-ref {:base "feature"}))))

(deftest the-base-variable-is-kevin-base-else-the-legacy-one
  (is (= "new" (git/base-env {"KEVIN_BASE" "new" "SWARMFORGE_BASE" "old"})))
  (is (= "old" (git/base-env {"SWARMFORGE_BASE" "old"})))
  (is (= "old" (git/base-env {"KEVIN_BASE" " " "SWARMFORGE_BASE" "old"})))
  (is (nil? (git/base-env {}))))

(deftest untracked-files-count-whole-files
  (with-repo [dir "main"]
    (spit (str (fs/path dir "new.js")) "a\nb\nc\n")
    (let [changed (git/collect-changed-lines {:base "main" :dir dir :pathspecs ["*.js"]})
          lines (get changed "new.js")]
      (is (every? lines [1 2 3]))
      (is (not (contains? lines 0)))
      (is (= #{"new.js"} (set (keys changed)))))
    (is (nil? (git/changed-since-base {:all true} ["*.js"])))))

(deftest changed-lines-ignore-git-display-settings
  (with-repo [dir "main"]
    (let [file (str (fs/path dir "b" "a.js"))
          base "one\ntwo\nthree\nfour\nfive\nsix\nseven\n"
          settings ["diff.mnemonicPrefix" "diff.noprefix" "diff.interHunkContext"]]
      (fs/create-dirs (fs/path dir "b"))
      (spit file base)
      (sh dir "git" "add" "b/a.js")
      (sh dir "git" "commit" "--quiet" "-m" "seven source lines")
      (sh dir "git" "switch" "--quiet" "-c" "task")
      (spit file (str/replace base "three" "third"))
      (sh dir "git" "commit" "--quiet" "-am" "change line three")
      (spit file (str/replace (slurp file) "seven" "seventh"))
      (spit (str (fs/path dir "notes.txt")) "outside the source scope\n")
      (doseq [values [["false" "false" "0"] ["true" "false" "0"]
                      ["false" "true" "0"] ["false" "false" "5"]
                      ["true" "true" "5"]]]
        (testing (pr-str (zipmap settings values))
          (doseq [[setting value] (map vector settings values)]
            (sh dir "git" "config" "--local" setting value))
          (is (= {"b/a.js" #{3 7}}
                 (git/collect-changed-lines {:base "main" :dir dir :pathspecs ["*.js"]})))
          (is (= values (mapv #(str/trim (git/git ["config" "--local" "--get" %] :dir dir)) settings))))))))

(deftest commands-receive-their-arguments
  (let [seen (atom nil)
        spec (fn [help-option?]
               {:usage "usage: x" :help-option? help-option?
                :option-spec {:coerce {:all :boolean :help :boolean} :alias {:h :help}}
                :commands {"run" (fn [call] (reset! seen call) 7)}})
        main (fn [help-option? & argv] (let [result (volatile! nil)] (with-out-str (vreset! result (command/main (spec help-option?) (vec argv)))) @result))]
    (testing "arguments, options and the words after --"
      (is (= 7 (main false "run" "a" "--all" "--" "x" "y")))
      (is (= {:args ["a" "--all" "--" "x" "y"] :opts {:all true} :extra ["x" "y"]} @seen)))
    (testing "no words after -- means no extras"
      (main false "run" "a")
      (is (= [] (:extra @seen))))
    (testing "help, no command, or an unknown command"
      (is (= 0 (main false)))
      (is (= "usage: x\n" (with-out-str (command/main (spec false) []))))
      (is (= 0 (main false "help")))
      (is (= 0 (main false "--help")))
      (is (= 0 (main false "-h")))
      (is (= "unknown command 'nope'\nusage: x"
             (try (main false "nope") (catch clojure.lang.ExceptionInfo e (ex-message e))))))
    (testing "--help after a command: usage when asked, else the command's own"
      (reset! seen nil)
      (is (= 0 (main true "run" "--help")))
      (is (nil? @seen))
      (is (= 7 (main false "run" "--help")))
      (is (= {:help true} (:opts @seen))))))

(deftest pass-through-commands-receive-their-words-unparsed
  (let [seen (atom nil)
        spec {:usage "usage: x" :help-option? true
              :option-spec {:coerce {:min-tokens :long :help :boolean} :alias {:h :help}}
              :commands {"pass" (fn [call] (reset! seen call) 3)}
              :pass-through #{"pass"}}
        main (fn [& argv] (let [result (volatile! nil)] (with-out-str (vreset! result (command/main spec (vec argv)))) @result))]
    (is (= 3 (main "pass" "--help")))
    (is (= {:args ["--help"]} @seen) "--help reaches the command")
    (is (= 3 (main "pass" "-h" "--min-tokens" "many" "--" "x")))
    (is (= {:args ["-h" "--min-tokens" "many" "--" "x"]} @seen) "no option is parsed or coerced")))

(deftest a-pass-through-name-without-a-command-is-unknown
  (let [spec {:usage "usage: x" :commands {} :option-spec {} :pass-through #{"gone"}}]
    (is (thrown-with-msg? Exception #"unknown command 'gone'" (command/main spec ["gone" "x"])))))
