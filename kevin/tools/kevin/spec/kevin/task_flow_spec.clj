(ns kevin.task-flow-spec
  "The task commands end to end in a throwaway repository."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [speclj.core :refer [around describe it should should-not should= should-not= should-contain should-not-contain]]
            [kevin.repo-support :refer [*dir* captured git with-repo write-conf!]]
            [kevin.shell :as shell]
            [kevin.store :as store]
            [kevin.task :as task]))

(defn- out [f & args]
  (str/trim (with-out-str (apply f args))))

(defn- new-id [& args]
  (out task/new-task (vec args)))

(defn- commit-in-worktree [id file]
  (let [dir (str *dir* "/.worktrees/" id)]
    (spit (str dir "/" file) "x")
    (git dir "add" file)
    (git dir "commit" "-q" "--no-verify" "-m" (str "Add " file))))

(defn- fails-with [text f]
  (let [message (try (f) nil (catch clojure.lang.ExceptionInfo e (ex-message e)))]
    (should-contain text (or message ""))))

(defn- conflicting-task
  "A task at done whose files a and b conflict with main."
  []
  (let [id (new-id "Quick" "--route" "coder")
        dir (str *dir* "/.worktrees/" id)]
    (out task/start [id])
    (doseq [[at text] [[dir "ours"] [*dir* "theirs"]]]
      (doseq [file ["a" "b"]] (spit (str at "/" file) text))
      (git at "add" "a" "b")
      (git at "commit" "-q" "--no-verify" "-m" text))
    (out task/handoff [id] {:reviewed? true})
    id))

(defn- worktree [id]
  (str *dir* "/.worktrees/" id))

(defn- done-task
  "A started task at done with the file a committed in its worktree."
  []
  (let [id (new-id "Quick" "--route" "coder")]
    (out task/start [id])
    (commit-in-worktree id "a")
    (task/handoff [id] {:reviewed? true})
    id))

(defn- commit-on-main [path text]
  (fs/create-dirs (fs/parent (fs/path *dir* path)))
  (spit (str *dir* "/" path) text)
  (git *dir* "add" path)
  (git *dir* "commit" "-q" "--no-verify" "-m" (str "Add " path)))

(defn- snapshot
  "The main checkout's HEAD, the tip of the task branch and whether the worktree exists."
  [id]
  [(git *dir* "rev-parse" "HEAD") (git *dir* "rev-parse" (str "swarm/" id)) (fs/exists? (worktree id))])

(defn- on-work
  "with-repo, with the main checkout on the branch work made from main: a
  branch that is not protected, so kevin finish merges into it."
  ([run-spec] (on-work {} run-spec))
  ([conf run-spec]
   (with-repo conf #(do (git *dir* "checkout" "-q" "-b" "work") (run-spec)))))

(defn- resolve-conflicts []
  (doseq [file ["a" "b"]] (spit (str *dir* "/" file) "resolved"))
  (git *dir* "add" "a" "b"))

(describe "a task through the pipeline"
  (around [it] (on-work it))

  (it "is created at the first stage of its route and listed"
    (let [id (new-id "Add login" "-m" "Users sign in")]
      (should (re-matches #"add-login-[0-9a-f]{7}" id))
      (should= "specifier" (out task/stage [id]))
      (should= "specifier,coder,cleaner" (out task/route [id]))
      (should= [id] (str/split-lines (out task/next-task ["specifier"])))
      (should= "NO_TASK" (out task/next-task ["coder"]))
      (should= (str id "\tspecifier\t\tspecifier,coder,cleaner\tnone\tAdd login") (out task/ls []))
      (should= "" (out task/ls ["--stage" "coder"]))
      (should= "" (out task/ls ["--needs"]))))

  (it "takes a route by name or by list, and a body from a file"
    (let [body (str *dir* "/body.txt")
          _ (spit body "From a file\n")
          id (new-id "Quick fix" "--route" "quick" "-F" body)]
      (should= "coder" (out task/stage [id]))
      (should-contain "From a file" (out task/show [id]))
      (should= "cleaner" (out task/stage [(new-id "Tidy" "--route" "cleaner")]))))

  (it "stops at the review and moves on at the approval"
    (let [id (new-id "Add login")]
      (out task/review [id "spec" "ready"])
      (should= (str id "\tspecifier\tapproval\tspecifier,coder,cleaner\tnone\tAdd login") (out task/ls ["--needs"]))
      (should= "NO_TASK" (out task/next-task ["specifier"]))
      (fails-with "waiting" #(task/handoff [id] {}))
      (should-contain "HANDOFF" (out task/approve [id]))
      (should= "coder" (out task/stage [id]))))

  (it "records the first review at a commit and hands it on at the approval"
    (let [id (new-id "Add login")]
      (should-contain "REVIEW" (out task/review [id]))
      (should-contain (str "HANDOFF: " id " specifier -> coder") (out task/approve [id]))))

  (it "records each finding the operator approves over as a Rejected trailer of the approval"
    (let [id (new-id "Add login")]
      (out task/review [id])
      (should-contain (str "HANDOFF: " id " specifier -> coder")
                      (out task/approve [id "--rejected" " DEFECT, LOW: a | b | accepted " "--rejected" "C | d"]))
      (let [approval (git *dir* "rev-parse" "--short" (str "swarm/" id "^"))
            trailers (str/split-lines (git *dir* "log" "-1" "--format=%(trailers:only,unfold)" approval))]
        (should= "kevin approval: " (subs (git *dir* "log" "-1" "--format=%s" approval) 0 16))
        (should= ["Rejected: DEFECT, LOW: a | b | accepted" "Rejected: C | d"]
                 (filter #(str/starts-with? % "Rejected:") trailers))
        (should= 1 (count (filter #(re-matches #"Lore-id: [0-9a-f]{8}" %) trailers)))
        (should-contain (str "LORE: " approval " - Rejected: DEFECT, LOW: a | b | accepted\n"
                             "LORE: " approval " - Rejected: C | d")
                        (out task/show [id])))))

  (it "writes no Lore trailer on a plain approval"
    (let [id (new-id "Add login")]
      (out task/review [id])
      (out task/approve [id])
      (should= "" (git *dir* "log" "-1" "--format=%(trailers:key=Rejected,key=Lore-id)" (str "swarm/" id "^")))))

  (it "refuses a bad --rejected and leaves the task waiting for approval"
    (let [id (new-id "Add login")
          tip #(git *dir* "rev-parse" (str "swarm/" id))]
      (out task/review [id])
      (let [before (tip)]
        (doseq [[text args] [["needs a value" ["--rejected"]]
                             ["needs '<finding> | <reason>'" ["--rejected" "A|b"]]
                             ["needs '<finding> | <reason>', got 'A |'" ["--rejected" "A | "]]
                             ["one line" ["--rejected" "A | b\nc"]]
                             ["unknown approve argument '--rejectd'" ["--rejectd" "A | b"]]
                             ["unknown approve argument 'extra'" ["extra"]]]]
          (fails-with text #(task/approve (into [id] args)))
          (should= before (tip)))
        (should= (str id "\tspecifier\tapproval\tspecifier,coder,cleaner\tnone\tAdd login") (out task/ls ["--needs"])))))

  (it "keeps the existing approval refusals with --rejected"
    (let [id (new-id "Add login")]
      (fails-with "not waiting for approval" #(task/approve [id "--rejected" "A | b"]))))

  (it "keeps the task with the specifier on a rejection"
    (let [id (new-id "Add login")]
      (fails-with "not waiting for approval" #(task/reject [id "no"]))
      (out task/review [id])
      (should-contain "stays at stage:specifier" (out task/reject [id "Too vague"]))
      (should-contain "Too vague" (out task/show [id]))))

  (it "refuses direct specifier handoff before review and after rejection or clarification"
    (let [id (new-id "Gate")
          unchanged #(git *dir* "rev-parse" (str "swarm/" id))]
      (doseq [args [[id] [id "--to" "coder"] [id "--to" "done"]]]
        (let [tip (unchanged)]
          (fails-with "requires operator approval" #(task/handoff args {:role "coder" :reviewed? true}))
          (should= tip (unchanged))))
      (out task/review [id])
      (out task/reject [id "Revise"])
      (fails-with "requires operator approval" #(task/handoff [id] {}))
      (out task/review [id])
      (out task/ask [id "Which?"])
      (out task/answer [id "This"])
      (fails-with "requires operator approval" #(task/handoff [id] {}))))

  (it "requires fresh review after a new role commit even when metadata follows it"
    (let [id (new-id "Gate")]
      (out task/start [id])
      (commit-in-worktree id "first")
      (out task/review [id])
      (commit-in-worktree id "second")
      (out task/route [id "specifier,cleaner"])
      (let [tip (git *dir* "rev-parse" (str "swarm/" id))]
        (fails-with "changed since review" #(task/approve [id]))
        (should= tip (git *dir* "rev-parse" (str "swarm/" id))))
      (out task/review [id])
      (should-contain "specifier -> cleaner" (out task/approve [id]))))

  (it "keeps a reviewed role commit valid through a metadata-only route change"
    (let [id (new-id "Gate")]
      (out task/review [id])
      (out task/route [id "specifier,cleaner"])
      (should-contain "specifier -> cleaner" (out task/approve [id]))))

  (it "keeps the task waiting for approval when the handoff would fail"
    (let [id (new-id "Add login")]
      (out task/review [id])
      (write-conf! *dir* "roles.conf" "specifier frontier subagent\ncleaner fast subagent\n")
      (fails-with "unknown role 'coder'" #(task/approve [id]))
      (should= (str id "\tspecifier\tapproval\tspecifier,coder,cleaner\tnone\tAdd login") (out task/ls ["--needs"]))))

  (it "does not approve a task that waits on nothing"
    (let [id (new-id "Add login")]
      (fails-with "not waiting for approval" #(task/approve [id]))))

  (it "refuses a handoff from a dirty worktree and one on another branch"
    (let [id (new-id "Quick" "--route" "coder")
          dir (str *dir* "/.worktrees/" id)]
      (out task/start [id])
      (spit (str dir "/dirty") "x")
      (fails-with "uncommitted changes" #(task/handoff [id] {:reviewed? true}))
      (git dir "add" "dirty")
      (git dir "commit" "-q" "--no-verify" "-m" "Dirty")
      (git dir "checkout" "-q" "-b" "elsewhere")
      (fails-with "expected" #(task/handoff [id] {:reviewed? true}))))

  (it "records the first handoff at a commit"
    (let [id (new-id "Quick" "--route" "coder,cleaner")]
      (out task/start [id])
      (commit-in-worktree id "a")
      (should-contain "HANDOFF" (out task/handoff [id "-m" "done" "coding"] {}))
      (should= "cleaner" (out task/stage [id]))))

  (it "answers a question before a handoff goes on"
    (let [id (new-id "Quick" "--route" "cleaner")]
      (should-contain "ASKED" (out task/ask [id "Which" "one?"]))
      (fails-with "waiting on the operator" #(task/handoff [id] {}))
      (should-contain "resumes at stage:cleaner" (out task/answer [id "the" "first"]))
      (should-contain "HANDOFF" (out task/handoff [id "-m" "x"] {}))))

  (it "runs from start to finish and shows the finished task"
    (let [id (new-id "Quick" "--route" "coder")
          dir (str *dir* "/.worktrees/" id)]
      (should-contain (str "DIR: " dir) (out task/start [id]))
      (commit-in-worktree id "a")
      (task/handoff [id] {:reviewed? true})
      (should= "done" (out task/stage [id]))
      (should= "" (git dir "status" "--porcelain"))
      (should-contain "FINISHED" (out task/finish [id]))
      (should (store/finished? id))
      (should (not (fs/exists? dir)))
      (should-contain "STATUS: finished" (out task/show [id]))
      (fails-with "is finished" #(task/ask [id "q"]))
      (should= "" (out task/ls []))))

  (it "refuses to finish a completed spike without touching either branch or the worktree"
    (git *dir* "branch" "release")
    (let [id (new-id "Spike: Try a different approach" "--route" "coder,cleaner")
          release-tip (git *dir* "rev-parse" "release")]
      (out task/start [id])
      (commit-in-worktree id "experiment")
      (doseq [_ (range 2)] (task/handoff [id] {:reviewed? true}))
      (let [before (snapshot id)]
        (doseq [options [[] ["--into" "release"]]]
          (let [result (captured #(task/finish (into [id] options)))]
            (should= 1 (:status result))
            (should-contain "spike" (:err result))
            (should= "" (:out result))
            (should= before (snapshot id))
            (should= release-tip (git *dir* "rev-parse" "release"))
            (should= "x" (slurp (str (worktree id) "/experiment"))))))))

  (it "stops a conflicting finish with the files and resumes it once the merge is committed"
    (let [id (conflicting-task)
          dir (str *dir* "/.worktrees/" id)
          tip (git *dir* "rev-parse" (str "swarm/" id))]
      (should= {:status 1 :err (str "merge of swarm/" id " into work stopped on conflicts: a b;"
                                    " resolve them, commit, then run: kevin finish " id)}
               (select-keys (captured #(task/finish [id])) [:status :err]))
      (should= tip (git *dir* "rev-parse" "MERGE_HEAD"))
      (should (fs/exists? dir))
      (resolve-conflicts)
      (should= {:status 1 :err "a merge is in progress; commit the merge first"}
               (select-keys (captured #(task/finish [id])) [:status :err]))
      (should= tip (git *dir* "rev-parse" "MERGE_HEAD"))
      (git *dir* "commit" "-q" "--no-verify" "-m" "Resolve")
      (let [resolved (git *dir* "rev-parse" "HEAD")]
        (should= (str "VERIFY: none configured\nFINISHED: " id " merged into work") (out task/finish [id]))
        (should= (str resolved " " tip) (git *dir* "log" "-1" "--format=%P"))
        (should= (git *dir* "rev-parse" (str resolved "^{tree}")) (git *dir* "rev-parse" "HEAD^{tree}")))
      (should= (str "kevin finished: " id) (git *dir* "log" "-1" "--format=%s"))
      (should-contain "Kevin-Merged-Into: work" (git *dir* "log" "-1" "--format=%B"))
      (should-not (fs/exists? dir))
      (should= "" (git *dir* "branch" "--list" (str "swarm/" id)))
      (should-contain "STATUS: finished" (out task/show [id]))
      (fails-with "is finished" #(task/finish [id]))))

  (it "keeps a resolved merge that has the finished record"
    (let [id (conflicting-task)]
      (captured #(task/finish [id]))
      (resolve-conflicts)
      (git *dir* "commit" "-q" "--no-verify" "--no-edit")
      (let [merge (git *dir* "rev-parse" "HEAD")]
        (should= (str "VERIFY: none configured\nFINISHED: " id " merged into work") (out task/finish [id]))
        (should= merge (git *dir* "rev-parse" "HEAD")))
      (should= "" (git *dir* "branch" "--list" (str "swarm/" id)))))

  (it "keeps the worktree and branch when the branch moved after the recorded merge"
    (let [id (conflicting-task)
          dir (str *dir* "/.worktrees/" id)]
      (captured #(task/finish [id]))
      (resolve-conflicts)
      (git *dir* "commit" "-q" "--no-verify" "--no-edit")
      (commit-in-worktree id "late")
      (should= {:status 1 :err (str "swarm/" id " has commits that HEAD does not contain;"
                                    " merge them, then run: kevin finish " id)}
               (select-keys (captured #(task/finish [id])) [:status :err]))
      (should (fs/exists? (str dir "/late")))
      (should-not= "" (git *dir* "branch" "--list" (str "swarm/" id)))))

  (it "merges and records a squash-merged task whose branch remains"
    (let [id (done-task)
          tip (git *dir* "rev-parse" (str "swarm/" id))]
      (git *dir* "merge" "-q" "--squash" (str "swarm/" id))
      (git *dir* "commit" "-q" "--no-verify" "-m" "Squash")
      (should= (str id "\tdone\t\tcoder\tnone\tQuick") (out task/ls []))
      (should= (str "VERIFY: none configured\nFINISHED: " id " merged into work") (out task/finish [id]))
      (should= tip (git *dir* "rev-parse" "HEAD^2"))
      (should= (str "kevin finished: " id) (git *dir* "log" "-1" "--format=%s"))
      (should-contain "STATUS: finished" (out task/show [id]))))

  (it "keeps a merge of the branch tip that the host made, below later commits, and records the finish on top"
    (let [id (done-task)
          tip (git *dir* "rev-parse" (str "swarm/" id))]
      (git *dir* "merge" "-q" "--no-ff" "--no-edit" (str "swarm/" id))
      (commit-on-main "later" "x")
      (let [head (git *dir* "rev-parse" "HEAD")]
        (should= (str "VERIFY: none configured\nFINISHED: " id " merged into work") (out task/finish [id]))
        (should= (str head " " tip) (git *dir* "log" "-1" "--format=%P"))
        (should= (str "kevin finished: " id) (git *dir* "log" "-1" "--format=%s")))
      (should= "" (git *dir* "branch" "--list" (str "swarm/" id)))
      (should-not (fs/exists? (worktree id)))
      (should-contain "STATUS: finished" (out task/show [id]))))

  (it "refuses to finish while the worktree has uncommitted changes, and keeps them"
    (let [id (done-task)
          dir (worktree id)
          before (snapshot id)]
      (spit (str dir "/notes") "draft")
      (should= {:status 1 :err (str "uncommitted changes in " dir "; commit first")}
               (select-keys (captured #(task/finish [id])) [:status :err]))
      (should= "draft" (slurp (str dir "/notes")))
      (git dir "add" "notes")
      (should= {:status 1 :err (str "uncommitted changes in " dir "; commit first")}
               (select-keys (captured #(task/finish [id])) [:status :err]))
      (should= "A  notes" (git dir "status" "--porcelain"))
      (should= before (snapshot id))))

  (it "does not finish a merge that fails verification, and leaves everything as it was"
    (let [id (done-task)
          dir (worktree id)
          _ (commit-on-main "kevin/verify.conf" "true\ntest ! -e a\ntouch never\n")
          before (snapshot id)]
      (should= {:status 1 :out "VERIFY: passed: true"
                :err (str "verification failed on the merge of swarm/" id " into work: test ! -e a exited 1")}
               (select-keys (captured #(task/finish [id])) [:status :out :err]))
      (should= before (snapshot id))
      (should= "" (git dir "status" "--porcelain" "--ignored"))
      (should= (git *dir* "rev-parse" (str "swarm/" id)) (git dir "rev-parse" "HEAD"))
      (should-not (fs/exists? (str *dir* "/a")))))

  (it "verifies the merge candidate, discards what the commands left and merges"
    (let [id (new-id "Quick" "--route" "coder")
          dir (worktree id)]
      (out task/start [id])
      (commit-on-main "c" "from main")
      (spit (str dir "/a") "x")
      (write-conf! dir "verify.conf" "touch made\ntest -e a\ntest -e c\n")
      (git dir "add" "a" "kevin/verify.conf")
      (git dir "commit" "-q" "--no-verify" "-m" "Verify")
      (task/handoff [id] {:reviewed? true})
      (should= (str "VERIFY: passed: touch made\nVERIFY: passed: test -e a\nVERIFY: passed: test -e c\n"
                    "FINISHED: " id " merged into work")
               (out task/finish [id]))
      (should (fs/exists? (str *dir* "/a")))
      (should-not (fs/exists? (str *dir* "/made")))
      (should-not (fs/exists? dir))
      (should= "" (git *dir* "branch" "--list" (str "swarm/" id)))))

  (it "verifies the merge as the target sees it, with the target as the current side"
    (git *dir* "config" "merge.keep-current.driver" "true")
    (commit-on-main ".gitattributes" "a merge=keep-current\n")
    (let [id (new-id "Quick" "--route" "coder")
          dir (worktree id)]
      (out task/start [id])
      (commit-on-main "kevin/verify.conf" "grep -qx main a\n")
      (commit-on-main "a" "main\n")
      (spit (str dir "/a") "task\n")
      (git dir "add" "a")
      (git dir "commit" "-q" "--no-verify" "-m" "Task")
      (task/handoff [id] {:reviewed? true})
      (should= (str "VERIFY: passed: grep -qx main a\nFINISHED: " id " merged into work")
               (out task/finish [id]))
      (should= "main\n" (slurp (str *dir* "/a")))))

  (it "stops with git's error when the merge candidate cannot be built, and changes nothing"
    (let [id (done-task)
          unrelated (git *dir* "commit-tree" "4b825dc642cb6eb9a060e54bf8d69288fbee4904" "-m" "Unrelated")
          _ (git *dir* "branch" "unrelated" unrelated)
          before (snapshot id)
          {:keys [status err]} (captured #(task/finish [id "--into" "unrelated"]))]
      (should= 128 status)
      (should-contain "unrelated histories" err)
      (should= before (snapshot id))
      (should= "" (git (worktree id) "status" "--porcelain"))))

  (it "finishes a task that has no worktree"
    (let [id (new-id "Quick" "--route" "coder")]
      (task/handoff [id "--to" "done"] {:reviewed? true})
      (should= (str "VERIFY: none configured\nFINISHED: " id " merged into work") (out task/finish [id]))
      (should-not (fs/exists? (worktree id)))
      (should= "" (git *dir* "branch" "--list" (str "swarm/" id)))))

  (it "verifies the committed conflict resolution before it records the finish or removes anything"
    (commit-on-main "kevin/verify.conf" "grep -qv resolved a\n")
    (let [id (conflicting-task)
          dir (worktree id)]
      (captured #(task/finish [id]))
      (should= "" (git dir "status" "--porcelain"))
      (resolve-conflicts)
      (git *dir* "commit" "-q" "--no-verify" "-m" "Resolve")
      (let [before (snapshot id)]
        (should= {:status 1 :err (str "verification failed on the merge of swarm/" id " into work: grep -qv resolved a exited 1")}
                 (select-keys (captured #(task/finish [id])) [:status :err]))
        (should= before (snapshot id))
        (should (fs/exists? dir)))
      (spit (str *dir* "/a") "fixed\n")
      (git *dir* "commit" "-q" "--no-verify" "--amend" "-a" "-m" "Resolve")
      (should= (str "VERIFY: passed: grep -qv resolved a\nFINISHED: " id " merged into work") (out task/finish [id]))
      (should= (str "kevin finished: " id) (git *dir* "log" "-1" "--format=%s"))
      (should-not (fs/exists? dir))))

  (it "refuses a --to that leaves the route or skips it to done, and moves nothing"
    (let [id (new-id "Add login" "--route" "coder,cleaner")
          tip #(git *dir* "rev-parse" (str "swarm/" id))
          before (tip)]
      (fails-with "--to done skips the rest of route 'coder,cleaner' after stage:coder"
                  #(task/handoff [id "--to" "done"] {:reviewed? true}))
      (fails-with "--to qa is not on route 'coder,cleaner' at or after stage:coder"
                  #(task/handoff [id "--to" "qa"] {:reviewed? true}))
      (should= before (tip))
      (should-contain "coder -> cleaner" (out task/handoff [id "--to" "cleaner"] {:reviewed? true}))
      (fails-with "--to coder is not on route 'coder,cleaner' at or after stage:cleaner"
                  #(task/handoff [id "--to" "coder"] {:reviewed? true}))
      (should-contain "cleaner -> done" (out task/handoff [id "--to" "done"] {:reviewed? true}))))

  (it "hands a non-specifier task to done and refuses to finish an unfinished one"
    (let [id (new-id "Add login" "--route" "coder")]
      (fails-with "not done" #(task/finish [id]))
      (task/handoff [id "--to" "done" "-F" (str *dir* "/kevin/roles.conf")] {:reviewed? true})
      (should= "done" (out task/stage [id]))))

  (it "moves a task onto a route that holds its stage and refuses one that does not"
    (let [id (new-id "Add login")]
      (should-contain "ROUTE" (out task/route [id "specifier,cleaner"]))
      (should= "specifier,cleaner" (out task/route [id]))
      (fails-with "does not contain" #(task/route [id "coder"]))))

  (it "tells a bad command line from a good one"
    (fails-with "new needs a title" #(task/new-task []))
    (fails-with "unknown new option" #(task/new-task ["Title" "--bogus"]))
    (fails-with "needs a value" #(task/new-task ["Title" "-m"]))
    (fails-with "needs a file" #(task/new-task ["Title" "-F"]))
    (fails-with "next needs a role" #(task/next-task []))
    (fails-with "unknown role" #(task/next-task ["nobody"]))
    (fails-with "no task" #(task/stage ["nothing"]))
    (fails-with "task id required" #(task/stage [""]))
    (let [id (new-id "Add login")]
      (fails-with "--to needs a value" #(task/handoff [id "--to"] {}))
      (fails-with "-m needs a value" #(task/review [id "-m"]))
      (fails-with "-F needs a file" #(task/review [id "-F"]))
      (fails-with "ask needs a question" #(task/ask [id]))
      (fails-with "answer needs text" #(task/answer [id]))
      (fails-with "reject needs a reason" #(task/reject [id]))
      (fails-with "unknown ls option" #(task/ls ["--bogus"]))))

  (it "saves the manifests on a handoff it records and loads them on start"
    (spit (str *dir* "/.git/info/exclude") ".metrics/\n")
    (let [a (new-id "Quick" "--route" "coder,cleaner")
          manifest #(str *dir* "/.worktrees/" % "/.metrics/mutate/a.edn")
          cached #(:exit (shell/run {:dir *dir*} "git" "cat-file" "-e" "kevin/metrics:mutate/a.edn"))]
      (out task/start [a])
      (fs/create-dirs (fs/parent (manifest a)))
      (spit (manifest a) "v1\n")
      (out task/ask [a "Which?"])
      (fails-with "waiting on the operator" #(task/handoff [a] {:reviewed? true}))
      (should-not= 0 (cached))
      (out task/answer [a "This"])
      (should-contain (str "HANDOFF: " a " coder -> cleaner") (out task/handoff [a] {:reviewed? true}))
      (should= 0 (cached))
      (let [b (new-id "Other" "--route" "coder")]
        (should-not-contain "metrics" (out task/start [b]))
        (should= "v1\n" (slurp (manifest b))))))

  (it "installs the hook and names the roles on init"
    (let [text (out task/init [])]
      (should-contain "roles: specifier coder cleaner" text)
      (should-contain "routes: feature quick" text)
      (should (fs/exists? (fs/path *dir* ".git" "hooks" "commit-msg"))))))

(defn- newest-record
  "The message of the newest record commit of the task."
  [id]
  (git *dir* "log" "-1" "--format=%B" (str "swarm/" id)))

(describe "without an audit gate"
  (around [it] (with-repo it))

  (it "records the first handoff, writes no refusal count and leaves an old pending file alone"
    (let [id (new-id "Quick" "--route" "coder,cleaner")
          pending (fs/path *dir* ".kevin" "audit" id "coder")]
      (out task/start [id])
      (commit-in-worktree id "a")
      (fs/create-dirs (fs/parent pending))
      (spit (str pending) (str (git (worktree id) "rev-parse" "--short" "HEAD") "\n5\n"))
      (should-contain "HANDOFF" (out task/handoff [id] {}))
      (should-not-contain "Audit" (newest-record id))
      (should (fs/exists? pending))
      (should-not-contain "audit" (out task/show [id]))))

  (it "records the first review and writes no refusal count"
    (let [id (new-id "Add login")]
      (should-contain "REVIEW" (out task/review [id]))
      (should-not-contain "Audit" (newest-record id))
      (should-not-contain "audit" (out task/start [id])))))

(describe "harvest"
  (around [it] (with-repo it))

  (it "refuses any argument"
    (should= {:status 1 :out "" :err "harvest takes no arguments"}
             (select-keys (captured #(task/harvest ["x"])) [:status :out :err])))

  (it "prints one JSON line per task"
    (let [a (new-id "Add login")
          b (new-id "Add logout")]
      (should= (sort [a b]) (map #(second (re-find #"\"id\":\"([^\"]+)\"" %))
                                 (str/split-lines (out task/harvest []))))))

  (it "warns first, after the argument check, in a shallow repository, and only there"
    (new-id "Add login")
    (let [full (captured #(task/harvest []))
          shallow-line "kevin: shallow repository: older tasks are truncated or missing; run git fetch --unshallow"]
      (should= "" (:err full))
      (spit (str *dir* "/.git/shallow") (str (git *dir* "rev-list" "--max-parents=0" "HEAD") "\n"))
      (should= (assoc full :err shallow-line) (captured #(task/harvest [])))
      (should= "harvest takes no arguments" (:err (captured #(task/harvest ["x"])))))))

(defn- under
  "Calls (f args...) with kevin seeing env as the whole environment."
  [env f & args]
  (with-redefs [shell/env (fn [name default] (get env name default))]
    (apply f args)))

(def ^:private claude-session {"CLAUDECODE" "1"})

(defn- dispatched-on [backend role]
  {"KEVIN_DISPATCHED" role "KEVIN_BACKEND" backend "CLAUDECODE" "1"})

(defn- carried
  "The backend and dispatched trailer values of commit, as backend|dispatched."
  [commit]
  (git *dir* "log" "-1" (str "--format=%(trailers:key=Kevin-Backend,valueonly,separator=)"
                             "|%(trailers:key=Kevin-Dispatched,valueonly,separator=)") commit))

(describe "the backend on records"
  (around [it] (on-work it))

  (it "records nothing when kevin sees no harness, whatever the specs run in"
    (let [id (new-id "Add login")]
      (should= "|" (carried (str "swarm/" id)))
      (should-not-contain "backend:" (out task/show [id]))))

  (it "records the Claude Code session on the created record and shows it last"
    (let [id (under claude-session new-id "Add login")]
      (should= "claude|session" (carried (str "swarm/" id)))
      (should (str/ends-with? (out task/show [id]) "route: specifier,coder,cleaner\nbackend: claude session"))))

  (it "records the backend that dispatch names on a role's record"
    (let [id (new-id "Add login")]
      (under (dispatched-on "codex" "specifier") out task/ask [id "Which?"])
      (should= "codex|dispatched" (carried (str "swarm/" id)))
      (under (dispatched-on "vibe" "specifier") out task/ask [id "Again?"])
      (should= "|" (carried (str "swarm/" id)))))

  (it "gives the approve handoff what the approved review carries, and the approval the operator's"
    (let [id (new-id "Add login")]
      (under (dispatched-on "codex" "specifier") out task/review [id])
      (under claude-session out task/approve [id])
      (should= "codex|dispatched" (carried (str "swarm/" id)))
      (should= "claude|session" (carried (str "swarm/" id "^")))))

  (it "gives the approve handoff nothing when the review carries nothing"
    (let [id (new-id "Add login")]
      (out task/review [id])
      (under claude-session out task/approve [id])
      (should= "|" (carried (str "swarm/" id)))
      (should= "claude|session" (carried (str "swarm/" id "^")))))

  (it "records the backend of kevin finish on the finished merge"
    (let [id (done-task)]
      (under claude-session out task/finish [id])
      (should= "claude|session" (carried "HEAD"))))

  (it "keeps the backend of the kevin finish run that wrote a conflicted merge's message"
    (let [id (conflicting-task)]
      (under claude-session captured #(task/finish [id]))
      (resolve-conflicts)
      (git *dir* "commit" "-q" "--no-verify" "--no-edit")
      (out task/finish [id])
      (should= "claude|session" (carried "HEAD")))))

(def ^:private gated-roles
  "specifier frontier subagent\nfalsifier strong subagent gate\ndoubter strong subagent gate\ncoder strong subagent\ncleaner fast subagent\n")

(describe "the gates of a task"
  (around [it] (with-repo {"roles.conf" gated-roles} it))

  (it "are none without --gates, and shown as none by start, show and ls"
    (let [id (new-id "Add login" "--route" "specifier,coder")]
      (should= "" (out task/gates [id]))
      (should-contain "ROUTE: specifier,coder\nGATES: none\n" (out task/start [id]))
      (should-contain "ROUTE: specifier,coder\nGATES: none\n" (out task/show [id]))
      (should= (str id "\tspecifier\t\tspecifier,coder\tnone\tAdd login") (out task/ls []))))

  (it "are the gate roles --gates names, without duplicates, in catalogue order"
    (let [id (new-id "Add login" "--gates" "doubter,falsifier,doubter")]
      (should= "falsifier\ndoubter" (out task/gates [id]))
      (should-contain "GATES: falsifier,doubter\n" (out task/start [id]))
      (should-contain "GATES: falsifier,doubter\n" (out task/show [id]))
      (should-contain "\tfalsifier,doubter\tAdd login" (out task/ls []))))

  (it "refuses --gates with an empty value or a role that is not a gate, and creates no task"
    (doseq [[value text] [["qa" "--gates: 'qa' is not a gate role"]
                          ["coder" "--gates: 'coder' is not a gate role"]
                          ["" "--gates needs gate roles or none, got ''"]]]
      (fails-with text #(task/new-task ["Gated" "--gates" value])))
    (should= "" (out task/ls [])))

  (it "change on an open task with one gates record that keeps stage, route and needs"
    (let [id (new-id "Add login" "--route" "specifier,coder")
          route (out task/route [id])]
      (should= (str "GATES: " id " falsifier") (out task/gates [id "falsifier"]))
      (should= "falsifier" (out task/gates [id]))
      (should-contain "type: gates\nfrom: operator\ngates: falsifier" (out task/show [id]))
      (should= "specifier" (out task/stage [id]))
      (should= route (out task/route [id]))
      (should= (str "GATES: " id " none") (out task/gates [id "none"]))
      (should= "" (out task/gates [id]))
      (let [tip (git *dir* "rev-parse" (str "swarm/" id))]
        (fails-with "gates: 'qa' is not a gate role" #(task/gates [id "qa"]))
        (should= tip (git *dir* "rev-parse" (str "swarm/" id))))))

  (it "are the operator's to change, but anyone may read them"
    (let [id (new-id "Add login")
          tip #(git *dir* "rev-parse" (str "swarm/" id))
          before (tip)]
      (with-redefs [shell/env (fn [name default] (if (= "KEVIN_DISPATCHED" name) "falsifier" default))]
        (fails-with "gates is the operator's; the dispatched falsifier cannot run it" #(task/gates [id "falsifier"]))
        (should= "" (out task/gates [id])))
      (should= before (tip))))

  (it "refuses an unknown task as kevin route does"
    (fails-with "no task 'nosuch'" #(task/gates ["nosuch"])))

  (it "change while the specification waits for approval, and the gate goes on as before"
    (let [id (new-id "Add login")]
      (out task/review [id])
      (let [revisions (out task/spec-revisions [id])]
        (out task/gates [id "falsifier"])
        (should= (str id "\tspecifier\tapproval\tspecifier,coder,cleaner\tfalsifier\tAdd login") (out task/ls ["--needs"]))
        (should= revisions (out task/spec-revisions [id])))
      (should-contain (str "HANDOFF: " id " specifier -> coder") (out task/approve [id]))
      (should= "falsifier" (out task/gates [id]))))

  (it "are none for a task whose records carry no gates"
    (let [id "legacy-task-1234567"]
      (git *dir* "checkout" "-q" "-b" (str "swarm/" id))
      (git *dir* "commit" "-q" "--allow-empty" "--no-verify" "-m"
           (str "kevin created: " id "\n\nLegacy task\n\nKevin-Task: " id "\nKevin-Record: created\n"
                "Kevin-From: operator\nKevin-Stage: coder\nKevin-Route: coder\nKevin-Needs: none"))
      (git *dir* "checkout" "-q" "main")
      (should= (str id "\tcoder\t\tcoder\tnone\tLegacy task") (out task/ls []))
      (should= "" (out task/gates [id])))))

(def ^:private new-entry
  "The new entry of the global usage, as the specification quotes it."
  (str/join "\n" ["  new <title> [-m text | -F file] [--route NAME|a,b,c] [--gates <gates>]"
                  "      [--fixes <id>|'#N' [--found-by pr-review|ci|operator]] [--lore \"<Key>: <value>\"]..."
                  "                                  create a task on a route; prints its id. <gates> is a"
                  "                                  comma list of gate roles, or none (the default). Each"
                  "                                  --lore records the operator's decision as a Directive"
                  "                                  or Rejected Lore trailer of the created record"]))

(def ^:private text-commands
  {"ask" [task/ask
          "  ask <id> <text>                 record a question and stop: needs operator"
          "ask needs a question that does not start with '-'"]
   "answer" [task/answer
             "  answer <id> <text>              answer a role's question and clear needs operator"
             "answer needs text that does not start with '-'"]
   "reject" [task/reject
             "  reject <id> <text>              send the specification back to the specifier"
             "reject needs a reason that does not start with '-'"]})

(describe "option-like free arguments"
  (around [it] (with-repo it))

  (it "prints the new usage entry for a help title and creates no task"
    (doseq [title ["--help" "-h" " --help "]]
      (should= (str/trim new-entry) (out task/new-task [title])))
    (should= (str new-entry "\n") (with-out-str (task/new-task ["--help"])))
    (should= "" (out task/ls []))
    (doseq [args [["-x"] ["--"] ["--bogus"] ["-m" "body"] [" -x "]]]
      (fails-with "new needs a title that does not start with '-'" #(task/new-task args)))
    (should= "" (out task/ls [])))

  (it "prints the command's usage line for help text and records nothing"
    (let [id (new-id "Probe")]
      (doseq [[cmd [f entry]] text-commands
              arg ["--help" "-h" " --help "]]
        (let [before (out task/show [id])]
          (should= (str/trim entry) (out f [id arg]))
          (should= before (out task/show [id]))))
      (should= (str (get-in text-commands ["ask" 1]) "\n")
               (with-out-str (task/ask [id "--help"])))))

  (it "refuses every other '-'-prefixed text and records nothing"
    (let [id (new-id "Probe")]
      (doseq [[cmd [f _ refusal]] text-commands
              text ["-x" "--help extra"]]
        (let [before (out task/show [id])]
          (fails-with refusal #(f [id text]))
          (should= before (out task/show [id]))))))

  (it "resolves the id before the text check"
    (fails-with "no task '--help'" #(task/ask ["--help"])))

  (it "keeps normal titles and texts working"
    (let [id (new-id "Real title")]
      (should-contain "ASKED" (out task/ask [id "why?"]))
      (should-contain "ANSWERED" (out task/answer [id "see --gates"]))
      (fails-with "new needs a title" #(task/new-task []))
      (fails-with "ask needs a question" #(task/ask [id])))))

(defn- lore-trailers
  "The Lore-id, Directive and Rejected trailers of the commit at rev."
  [rev]
  (filter #(re-find #"^(Lore-id|Directive|Rejected): " %)
          (str/split-lines (git *dir* "log" "-1" "--format=%(trailers:only,unfold)" rev))))

(defn- lore-id? [trailer]
  (boolean (re-matches #"Lore-id: [0-9a-f]{8}" trailer)))

(def ^:private bad-lore
  "Refused --lore values, each with a part of its refusal."
  [["needs a value" ["--lore"]]
   ["--lore needs 'Directive: <value>' or 'Rejected: <finding> | <reason>', got 'Constraint: x'" ["--lore" "Constraint: x"]]
   ["--lore needs 'Directive: <value>' or 'Rejected: <finding> | <reason>', got 'no key'" ["--lore" "no key"]]
   ["--lore needs 'Directive: <value>' or 'Rejected: <finding> | <reason>', got 'directive: x'" ["--lore" "directive: x"]]
   ["--lore needs a value after 'Directive:'" ["--lore" "Directive:   "]]
   ["--lore takes one line" ["--lore" "Directive: a\nb"]]
   ["--lore Rejected needs '<finding> | <reason>', got 'a|b'" ["--lore" "Rejected: a|b"]]
   ["--lore Rejected needs '<finding> | <reason>', got '| b'" ["--lore" "Rejected:  | b"]]])

(describe "decision Lore"
  (around [it] (on-work it))

  (it "puts each --lore of kevin new on the created record, trimmed and in order"
    (let [id (new-id "Add login" "--lore" " Directive: Operator chose feature, as advised: route feature "
                     "--lore" "Rejected: gates falsifier | operator chose none")
          created (git *dir* "rev-parse" "--short" (str "swarm/" id))
          trailers (lore-trailers created)]
      (should (lore-id? (first trailers)))
      (should= ["Directive: Operator chose feature, as advised: route feature"
                "Rejected: gates falsifier | operator chose none"]
               (rest trailers))
      (let [lines (str "LORE: " created " - Directive: Operator chose feature, as advised: route feature\n"
                       "LORE: " created " - Rejected: gates falsifier | operator chose none")]
        (should-contain lines (out task/show [id]))
        (should-contain lines (out task/start [id])))))

  (it "writes no Lore trailer on a created record without --lore"
    (let [id (new-id "Add login")]
      (should= [] (lore-trailers (str "swarm/" id)))))

  (it "refuses a bad --lore on kevin new and creates no task"
    (let [before (git *dir* "for-each-ref" "refs/heads/swarm/")]
      (doseq [[text args] bad-lore]
        (fails-with text #(task/new-task (into ["Add login"] args)))
        (should= before (git *dir* "for-each-ref" "refs/heads/swarm/")))))

  (it "puts each --lore of kevin approve after the --rejected trailers"
    (let [id (new-id "Add login")]
      (out task/review [id])
      (should-contain (str "HANDOFF: " id " specifier -> coder")
                      (out task/approve [id "--lore" " Directive: Operator chose approve " "--rejected" "C | d"
                                         "--lore" "Rejected: approve | operator chose to approve over C"]))
      (let [approval (git *dir* "rev-parse" "--short" (str "swarm/" id "^"))
            trailers (lore-trailers approval)]
        (should (lore-id? (first trailers)))
        (should= ["Rejected: C | d" "Directive: Operator chose approve" "Rejected: approve | operator chose to approve over C"]
                 (rest trailers))
        (should-contain (str "LORE: " approval " - Directive: Operator chose approve") (out task/show [id])))))

  (it "refuses a bad --lore on kevin approve and leaves the task waiting for approval"
    (let [id (new-id "Add login")
          tip #(git *dir* "rev-parse" (str "swarm/" id))]
      (out task/review [id])
      (let [before (tip)]
        (doseq [[text args] bad-lore]
          (fails-with text #(task/approve (into [id] args)))
          (should= before (tip)))
        (should= "approval" (:needs (store/state id))))))

  (it "records kevin decide as a decision record and prints its LORE lines"
    (let [id (new-id "Add login")
          _ (out task/review [id])
          printed (out task/decide [id "--lore" " Directive: Operator chose opus " "--lore" "Rejected: keep | operator chose opus"])
          decision (git *dir* "rev-parse" "--short" (str "swarm/" id))
          state (store/state id)]
      (should= (str "LORE: " decision " - Lore-id: " (subs (first (lore-trailers decision)) 9) "\n"
                    "LORE: " decision " - Directive: Operator chose opus\n"
                    "LORE: " decision " - Rejected: keep | operator chose opus")
               printed)
      (should= (str "kevin decision: " id) (git *dir* "log" "-1" "--format=%s" decision))
      (should (lore-id? (first (lore-trailers decision))))
      (should= ["decision" "operator" "specifier" "approval" "specifier,coder,cleaner"]
               ((juxt :record :from :stage :needs :route) state))
      (should-contain "type: decision\nfrom: operator" (out task/show [id]))
      (should-contain (str/join "\n" (rest (str/split-lines printed))) (out task/start [id]))
      (should-contain (str "HANDOFF: " id " specifier -> coder") (out task/approve [id]))))

  (it "records kevin decide on a spike at done and on a task that needs the operator"
    (let [spike (new-id "Spike: Does it scale" "--route" "coder")
          asked (new-id "Add login")]
      (out task/start [spike])
      (task/handoff [spike] {:reviewed? true})
      (out task/ask [asked "Which page?"])
      (doseq [id [spike asked]
              :let [before (store/state id)]]
        (should-contain "LORE: " (out task/decide [id "--lore" "Directive: Operator chose no follow-up"]))
        (should= ((juxt :stage :needs :route :gates) before) ((juxt :stage :needs :route :gates) (store/state id))))))

  (it "refuses kevin decide without a valid --lore, with another argument, on a finished task or when dispatched"
    (let [id (new-id "Add login")
          tip #(git *dir* "rev-parse" (str "swarm/" id))
          before (tip)]
      (doseq [[text args] (concat [["decide needs --lore \"<Key>: <value>\"" []]
                                   ["unknown decide argument 'extra'" ["--lore" "Directive: x" "extra"]]]
                                  bad-lore)]
        (fails-with text #(task/decide (into [id] args)))
        (should= before (tip)))
      (with-redefs [shell/env (fn [name default] (if (= "KEVIN_DISPATCHED" name) "coder" default))]
        (fails-with "decide is the operator's; the dispatched coder cannot run it"
                    #(task/decide [id "--lore" "Directive: x"])))
      (should= before (tip))
      (fails-with "task id required" #(task/decide [])))
    (let [id (done-task)]
      (out task/finish [id])
      (fails-with "is finished" #(task/decide [id "--lore" "Directive: x"])))))
