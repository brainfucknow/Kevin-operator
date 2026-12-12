(ns kevin.history-spec
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [speclj.core :refer [describe it should= should-be-nil should-throw around]]
            [kevin.shell :as shell]
            [kevin.history :as history]
            [kevin.flow :as flow]
            [kevin.lore]
            [kevin.record :as record]
            [kevin.store :as store]
            [kevin.task :as task]))

(def ^:dynamic *dir* nil)

(defn- git [dir & args]
  (shell/chomp (apply shell/must {:dir dir} "git" "-c" "user.name=t" "-c" "user.email=t@x" args)))

(defn- with-repo [run-spec]
  (let [dir (str (fs/create-temp-dir {:prefix "history-spec-"}))]
    (try
      (git dir "init" "-q" "-b" "main")
      (git dir "commit" "-q" "--allow-empty" "-m" "Base\n\nTested: base")
      (with-redefs [shell/repo-root (constantly dir)]
        (binding [*dir* dir] (run-spec)))
      (finally (fs/delete-tree dir)))))

(def ^:private lore-commits @#'kevin.history/lore-commits)

(defn- lore-lines [rev records]
  (some-> (lore-commits rev records) kevin.lore/lines))

(describe "lore-commits"
  (around [it] (with-repo it))

  (it "prints the LORE: lines of the first-parent commits after the created record"
    (let [base (git *dir* "rev-parse" "--short" "HEAD")
          _ (git *dir* "commit" "-q" "--allow-empty" "-m" "Code\n\nBy coder.\n\nConstraint: keep it\n")
          head (git *dir* "rev-parse" "--short" "HEAD")]
      (should= [(str "LORE: " head " coder Constraint: keep it")]
               (lore-lines "HEAD" [{:record "created" :commit base}]))))

  (it "keeps the Lore of the created record's own commit, which also holds a task trailer"
    (let [created (do (git *dir* "commit" "-q" "--allow-empty" "-m"
                           "Create task\n\nDirective: Operator chose spike\nKevin-Task: t-1\nKevin-Record: created\n")
                      (git *dir* "rev-parse" "--short" "HEAD"))]
      (should= [(str "LORE: " created " - Directive: Operator chose spike")]
               (lore-lines "HEAD" [{:record "created" :commit created}]))))

  (it "leaves out the commit a task started from, which holds no task trailer"
    (let [base (git *dir* "rev-parse" "--short" "HEAD")]
      (should= [] (lore-lines "HEAD" [{:record "created" :commit base}]))))

  (it "leaves out the commits that a merge brings in"
    (let [base (git *dir* "rev-parse" "--short" "HEAD")]
      (git *dir* "checkout" "-q" "-b" "other")
      (git *dir* "commit" "-q" "--allow-empty" "-m" "Other\n\nTested: other\n")
      (git *dir* "checkout" "-q" "main")
      (git *dir* "merge" "-q" "--no-ff" "--no-edit" "other")
      (should= [] (lore-lines "HEAD" [{:record "created" :commit base}]))))

  (it "is nil when there is no created record"
    (should-be-nil (lore-lines "HEAD" [{:record "question"}])))

  (it "reads commit messages that hold 0x1f and 0x1e whole"
    (let [base (git *dir* "rev-parse" "--short" "HEAD")
          _ (git *dir* "commit" "-q" "--allow-empty" "-m" "Code\u001fwith 0x1f\n\nBy coder.\n\nTested: control\n")
          _ (git *dir* "commit" "-q" "--allow-empty" "-m" "Docs\u001ewith 0x1e\n\nBy qa.\n")
          commits (lore-commits "HEAD" [{:record "created" :commit base}])]
      (should= [(git *dir* "rev-parse" "--short" "HEAD~1") (git *dir* "rev-parse" "--short" "HEAD")]
               (map :sha commits))
      (should= ["Code\u001fwith 0x1f\n\nBy coder.\n\nTested: control\n" "Docs\u001ewith 0x1e\n\nBy qa.\n"]
               (map :message commits))
      (should= [["Tested: control"] []] (map :trailers commits)))))

(defn- finish-through-second-parent!
  "Task t-1 in dir, finished into the branch pr, which main then merges: its
  finished record is reached only through HEAD's second parent."
  [dir]
  (store/create! "t-1" (record/message (assoc (flow/created "Add login" "Users log in." "coder") :task "t-1")))
  (git dir "checkout" "-q" "-b" "pr")
  (git dir "commit" "-q" "--allow-empty" "-m" "Code\n\nBy coder.\n\nTested: it\n")
  (git dir "merge" "-q" "--no-ff" "-m" (record/message {:task "t-1" :record "finished" :from "operator" :stage "done"
                                                         :route "coder" :needs "none" :merged-into "pr"})
       "swarm/t-1")
  (git dir "branch" "-q" "-D" "swarm/t-1")
  (git dir "checkout" "-q" "main")
  (git dir "merge" "-q" "--no-ff" "--no-edit" "pr"))

(describe "view of a finished task"
  (around [it] (with-repo it))

  (it "reads the finished record through a second parent and the records of the merged branch"
    (finish-through-second-parent! *dir*)
    (let [{:keys [status state title request records]} (history/view "t-1")]
      (should= ["finished" "done" "Add login" "Users log in."] [status (:stage state) title request])
      (should= [["created" nil] ["finished" "pr"]] (map (juxt :record :merged-into) records)))))

(defn- view [records & commits]
  {:request "Users log in." :records records :commits commits})

(def ^:private routes (repeat 11 {:record "route" :from "operator" :route "a,b"}))

(def ^:private superseding
  [{:sha "c1" :message "S\n\nBy specifier.\n" :trailers ["Lore-id: 1" "Directive: one" "Tested: t"]}
   {:sha "c2" :message "C\n\nBy coder.\n" :trailers ["Lore-id: 2" "Directive: two" "Supersedes: 1"]}])

(describe "print-brief"
  (it "leads the records with a RECORDS line that counts the records left out"
    (should= (str "---\nUsers log in.\n\nRECORDS: 1 earlier records omitted; kevin show t-1 prints them\n\n"
                  (str/join "\n\n" (repeat 10 "type: route\nfrom: operator\nroute: a,b")) "\n")
             (with-out-str (history/print-brief "t-1" (view routes)))))

  (it "leads the LORE: lines with a LORE-OMITTED line that counts the lines left out"
    (should= (str "---\nUsers log in.\n\nLORE-OMITTED: 4 superseded or evidence lines; kevin show t-1 prints them\n"
                  "LORE: c2 coder Directive: two\nLORE: c2 coder Supersedes: 1\n")
             (with-out-str (history/print-brief "t-1" (apply view [] superseding)))))

  (it "prints no omission line when it leaves nothing out"
    (should= "---\nUsers log in.\n\ntype: question\nfrom: qa\nquestion: q\n\nLORE: c1 qa Directive: d\n"
             (with-out-str (history/print-brief "t-1" (view [{:record "question" :from "qa" :text "q"}]
                                                            {:sha "c1" :message "M\n\nBy qa.\n" :trailers ["Directive: d"]}))))))

(describe "print-body"
  (it "prints every record and every LORE: line"
    (let [out (with-out-str (history/print-body (apply view routes superseding)))]
      (should= 11 (count (re-seq #"type: route" out)))
      (should= 6 (count (re-seq #"(?m)^LORE: " out)))
      (should-be-nil (re-find #"RECORDS|LORE-OMITTED" out)))))

(defn- harvested []
  (let [err (java.io.StringWriter.)
        tasks (binding [*err* err] (doall (history/harvest)))]
    {:tasks tasks :err (str err)}))

(describe "harvest"
  (around [it] (with-repo it))

  (it "reads the finished tasks first, then the open ones by id"
    (store/create! "t-9" (record/message (assoc (flow/created "Later" "Open request." "coder") :task "t-9")))
    (finish-through-second-parent! *dir*)
    (store/create! "t-0" (record/message (assoc (flow/created "Open" "Another." "coder") :task "t-0")))
    (let [{:keys [tasks err]} (harvested)]
      (should= [["t-1" "finished" false "Add login" "Users log in."]
                ["t-0" "open" false "Open" "Another."]
                ["t-9" "open" false "Later" "Open request."]]
               (map (juxt :id :status :truncated :title :request) tasks))
      (should= [["created" "finished"] ["created"] ["created"]]
               (map #(map :record (:records %)) tasks))
      (should= [] (:commits (first tasks)))
      (should= "" err)))

  (it "skips a swarm branch without records and names it on stderr"
    (store/create! "t-0" (record/message (assoc (flow/created "Open" "Another." "coder") :task "t-0")))
    (git *dir* "branch" "swarm/experiment")
    (let [{:keys [tasks err]} (harvested)]
      (should= ["t-0"] (map :id tasks))
      (should= "kevin: swarm/experiment has no records; skipped\n" err)))

  (it "reads a branch whose history has no created record as truncated, Lore after its oldest record"
    (git *dir* "checkout" "-q" "-b" "swarm/t-2")
    (git *dir* "commit" "-q" "--allow-empty" "-m"
         (record/message {:task "t-2" :record "handoff" :from "coder" :stage "qa" :route "coder,qa" :needs "none"
                          :text "done"}))
    (git *dir* "commit" "-q" "--allow-empty" "-m" "QA\n\nBy qa.\n\nTested: it\n")
    (git *dir* "checkout" "-q" "main")
    (let [[task] (:tasks (harvested))]
      (should= ["t-2" "open" true "" ""] ((juxt :id :status :truncated :title :request) task))
      (should= ["handoff"] (map :record (:records task)))
      (should= [["Tested: it"]] (map :trailers (:commits task))))))

(defn- merge-without-finish!
  "Task t-3, its newest record at stage, merged into main by a host that
  wrote no finished record; its branch deleted."
  ([] (merge-without-finish! "qa"))
  ([stage]
   (store/create! "t-3" (record/message (assoc (flow/created "Hosted merge" "Keep history." "coder") :task "t-3")))
   (git *dir* "checkout" "-q" "swarm/t-3")
   (git *dir* "commit" "-q" "--allow-empty" "-m" "Implementation\n\nBy coder.\n\nTested: real check")
   (store/write! "t-3" (fn [_] {:record "handoff" :from "coder" :stage stage :route "coder" :needs "none"}))
   (git *dir* "checkout" "-q" "main")
   (git *dir* "merge" "-q" "--no-ff" "-m" "Hosted merge" "swarm/t-3")
   (git *dir* "branch" "-q" "-D" "swarm/t-3")))

(describe "reachable history closed at done by a host's merge"
  (around [it] (with-repo it))

  (it "is finished, and lists the done record once as the last record"
    (merge-without-finish! "done")
    (let [[task] (:tasks (harvested))
          {:keys [status state records]} (history/view "t-3")]
      (should= ["t-3" "finished" "Hosted merge"] ((juxt :id :status :title) task))
      (should= ["created" "handoff"] (map :record (:records task)))
      (should= ["real check"] (map :value (kevin.lore/entries (:commits task))))
      (should= "finished" status)
      (should= "done" (:stage state))
      (should= ["created" "handoff"] (map :record records))
      (should= [] (store/open-ids))))

  (it "refuses start as a finished task"
    (merge-without-finish! "done")
    (should-throw clojure.lang.ExceptionInfo "task t-3 is finished" (task/start ["t-3"]))))

(describe "reachable history without lifecycle closure"
  (around [it] (with-repo it))

  (it "exports a hosted merge without falsely marking it finished or open"
    (merge-without-finish!)
    (let [[task] (:tasks (harvested))]
      (should= ["t-3" "unclosed" "Hosted merge" "Keep history."]
               ((juxt :id :status :title :request) task))
      (should= ["created" "handoff"] (map :record (:records task)))
      (should= ["real check"] (map :value (kevin.lore/entries (:commits task))))
      (should= [] (store/open-ids))
      (should= [] (store/finished-ids))))

  (it "resolves its id and shows its last recorded stage and full history"
    (merge-without-finish!)
    (should= "t-3" (store/resolve-id "3"))
    (let [{:keys [status state records]} (history/view "t-3")]
      (should= "unclosed" status)
      (should= "qa" (:stage state))
      (should= ["created" "handoff"] (map :record records))))

  (it "rejects lifecycle writes and start without recreating the branch"
    (merge-without-finish!)
    (should-throw clojure.lang.ExceptionInfo "task t-3 has no local branch; history is unclosed"
                  (task/start ["t-3"]))
    (should-throw clojure.lang.ExceptionInfo "task t-3 has no local branch; history is unclosed"
                  (task/handoff ["t-3"] {}))
    (should= false (store/has-branch? "t-3")))

  (it "does not export records reachable only from another branch"
    (store/create! "t-4" (record/message (assoc (flow/created "Unmerged" "Not on HEAD." "coder") :task "t-4")))
    (git *dir* "branch" "archive" "swarm/t-4")
    (git *dir* "branch" "-q" "-D" "swarm/t-4")
    (should= [] (:tasks (harvested)))))
