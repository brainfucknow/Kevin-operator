(ns kevin.task
  "The commands that create, move, and close tasks."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kevin.checks :as checks]
            [kevin.config :as config]
            [kevin.exclude :as exclude]
            [kevin.flow :as flow]
            [kevin.git :as plumbing]
            [kevin.harvest :as harvest]
            [kevin.history :as history]
            [kevin.hook :as hook]
            [kevin.lore :as lore]
            [kevin.metrics :as metrics]
            [kevin.missing-tools :as missing-tools]
            [kevin.options :as options]
            [kevin.project-agents :as project-agents]
            [kevin.record :as record]
            [kevin.runtime :as runtime]
            [kevin.installed :as installed]
            [kevin.spec-revisions :as spec-revisions]
            [kevin.shell :as shell]
            [kevin.stats :as stats]
            [kevin.store :as store]
            [kevin.tool :as tool]
            [kevin.verify :as verify]))

(defn- git [dir & args]
  (shell/chomp (apply shell/must {:dir dir} "git" args)))

(defn- worktree-of [id]
  (str (shell/repo-root) "/" (hook/worktree-dir) "/" id))

(defn- acting-role [state]
  (or (shell/kevin-env "ROLE" nil) (:stage state)))

(defn- refuse
  "Stops with the refusal, when there is one."
  [refusal]
  (when refusal (shell/die refusal)))

(defn- operator-only!
  "Stops when a role or gate that kevin dispatch runs tries the operator's command."
  [command]
  (refuse (flow/operator-refusal command (shell/kevin-env "DISPATCHED" nil))))

(defn- open-task
  "The task that arg names; requires a live task branch."
  [arg]
  (let [id (store/resolve-id arg)]
    (when (store/finished? id) (shell/die "task " id " is finished"))
    (when-not (store/has-branch? id) (shell/die "task " id " has no local branch; history is unclosed"))
    id))

(defn- write!
  "Appends the record that follows the current state: type, from (a value, or
  a function of the state), and the fields that (change state) returns."
  [id type from change]
  (store/write! id (fn [records]
                     (let [state (last records)]
                       (flow/follow state type (if (fn? from) (from state) from) (change state))))))

(defn- require-task-branch [dir id]
  (let [branch (git dir "rev-parse" "--abbrev-ref" "HEAD")]
    (when (not= branch (record/branch id))
      (shell/die "worktree is on '" branch "', expected '" (record/branch id) "'"))))

(defn- add-worktree
  "The task worktree, added on the task branch when missing."
  [id]
  (let [dir (worktree-of id)]
    (when-not (fs/directory? dir)
      (git (shell/repo-root) "worktree" "add" "--quiet" dir (record/branch id)))
    dir))

(defn worktree!
  "The task worktree, added when missing; stops when it is on another branch."
  [id]
  (doto (add-worktree id) (require-task-branch id)))

(defn- check-worktree!
  "Stops unless the task's worktree, when it has one, is on the task branch
  with no uncommitted changes."
  [id]
  (let [dir (worktree-of id)]
    (when (fs/directory? dir)
      (when (seq (git dir "status" "--porcelain"))
        (shell/die "uncommitted changes in " dir "; commit first"))
      (require-task-branch dir id))))

(defn- role-head
  "The role's commit at the tip of the task branch, below any records. When
  the task has a worktree, it must be on the task branch and have no
  uncommitted changes."
  [id]
  (check-worktree! id)
  (flow/role-commit (git (shell/repo-root) "rev-parse" "--short" (store/ref-of id))
                    (last (store/records-at (store/ref-of id) id))))

(defn- missing-tools!
  "Stops with exit 4 when a Not-tested trailer of the role's commits up to head
  since the newest milestone names a missing tool, unless allow? and an
  answered question accepts each one. Returns the missing tools that the
  record carries, or nil."
  [id head allow?]
  (let [records (store/records-at (store/ref-of id) id)
        commits (store/trailers-between (flow/last-milestone-commit records) head)
        missing (filterv tool/missing? (missing-tools/named-in-commits (tool/wrapped-names) commits))
        refused (when allow? (remove (missing-tools/accepted missing records) missing))]
    (when (seq missing)
      (when (or (not allow?) (seq refused))
        (run! println (missing-tools/refusal id missing refused))
        (shell/fail 4 nil))
      (str/join " " missing))))

(def ignored-lines
  "The lines kevin init adds to the shared .git/info/exclude."
  [(str (hook/worktree-dir) "/") ".kevin/" "tmp/" ".metrics/"])

(defn committed-install?
  "True when the index of the main checkout holds a committed Kevin install:
  kevin/bin/kevin and kevin/constitution/articles/project.md."
  [root]
  (every? #(seq (git root "ls-files" "--" %)) ["kevin/bin/kevin" "kevin/constitution/articles/project.md"]))

(defn- append-line
  "text with line appended on a line of its own."
  [text line]
  (str text (when-not (or (str/blank? text) (str/ends-with? text "\n")) "\n") line "\n"))

(defn- write-project-md!
  "Writes the starter kevin/project.md when it is missing, and the runtime's
  version as the minimum when the file names none."
  [root]
  (let [file (fs/path root "kevin" "project.md")
        text (if (fs/exists? file) (slurp (str file)) (shell/template "project-starter.md"))
        version (installed/version)]
    (when (and version (nil? (runtime/minimum-value text)))
      (fs/create-dirs (fs/parent file))
      (spit (str file) (append-line text (str runtime/minimum-label " " version))))))

(defn setup!
  "The project setup that kevin init and kevin init --convert share: the
  project article, the exclude lines, the hook and the project agents. Prints the identity, roles
  and routes."
  []
  (shell/quietly config/check)
  (let [[name email] (plumbing/author)]
    (println (str "identity: " name " <" email ">")))
  (let [root (shell/repo-root)]
    (write-project-md! root)
    (exclude/add! root ignored-lines)
    (fs/create-dirs (str root "/" (hook/worktree-dir)))
    (hook/install root)
    (project-agents/sync!))
  (println (str "roles: " (str/join " " (config/pipeline))))
  (println (str "routes: " (str/join " " (map first (config/named-routes))))))

(defn init [_]
  (when (committed-install? (shell/repo-root))
    (shell/die "this project has a committed Kevin install; run kevin init --convert"))
  (setup!))

(defn- gate-choice
  "The :gates value that spec names, or nil for none; stops on a refusal,
  which label names."
  [label spec]
  (let [gate-roles (config/gates)]
    (refuse (flow/gates-refusal label spec gate-roles))
    (flow/gates-value spec gate-roles)))

(defn new-task [[title & args]]
  (operator-only! "new")
  (let [complaint "new needs a title"]
    (when (str/blank? title) (shell/die complaint))
    (when-not (options/option-like "new" (str/trim title) complaint)
      (let [{:keys [body route fixes found-by gates] :or {body title}}
            (options/parse "new" args {"-m" :body "-F" [:body options/read-file] "--route" :route
                                       "--fixes" :fixes "--found-by" :found-by "--gates" :gates}
                           {} #{"--fixes" "--found-by"})
            route (if route (config/resolve-route route) (config/default-route))
            gates (when gates (gate-choice "--gates" gates))
            _ (refuse (record/link-refusal {:fixes fixes :found-by found-by}))
            fixes (if (and fixes (not (record/pull-request? fixes))) (store/resolve-id fixes) fixes)
            title (record/one-line title)
            id (store/new-id title)]
        (store/create! id (record/message (merge (cond-> (assoc (flow/created title body route) :task id)
                                                   gates (assoc :gates gates)
                                                   fixes (assoc :fixes fixes)
                                                   found-by (assoc :found-by found-by))
                                                 (store/recording-backend))))
        (println id)))))

(defn- recorded-value [id field]
  (let [value (get (store/state id) field)]
    (when (str/blank? value)
      (shell/die "task " id " has no available recorded " (name field)))
    value))

(defn route [[id-arg spec]]
  (if (str/blank? spec)
    (println (recorded-value (store/resolve-id id-arg) :route))
    (let [_ (operator-only! "route")
          id (open-task id-arg)
          route (config/resolve-route spec)]
      (write! id "route" "operator"
              (fn [state] (refuse (flow/route-refusal state route)) {:route route}))
      (println (str "ROUTE: " id " " route)))))

(defn gates
  "Prints the task's gates, one per line, or records the operator's change of
  them."
  [[id-arg spec & more]]
  (cond
    (seq more) (shell/die "gates takes [<id> [<gates>]]")
    (nil? spec) (run! println (flow/gates-list (:gates (store/state (store/resolve-id id-arg)))))
    :else (let [_ (operator-only! "gates")
                id (open-task id-arg)
                value (gate-choice "gates" spec)]
            (write! id "gates" "operator" (constantly {:gates value}))
            (println (str "GATES: " id " " (record/shown-gates value))))))

(defn ls [args]
  (let [{:keys [stage needs]} (options/parse "ls" args {"--stage" :stage} {"--needs" :needs})]
    (doseq [id (store/open-ids)
            :let [records (store/open-records id)
                  state (last records)]
            :when (and (or (nil? stage) (= stage (:stage state)))
                       (or (not needs) (flow/waiting? state)))]
      (println (str/join "\t" [id (:stage state) (if (flow/waiting? state) (:needs state) "")
                               (:route state) (flow/gates-shown state)
                               (:title (store/title-and-request records))])))))

(defn next-task [[role]]
  (when (str/blank? role) (shell/die "next needs a role"))
  (config/require-role role)
  (let [ready (filter #(let [state (store/state %)]
                         (and (= role (:stage state)) (not (flow/waiting? state))))
                      (store/open-ids))]
    (if (seq ready)
      (run! println ready)
      (println "NO_TASK"))))

(defn stage [[id-arg]]
  (println (recorded-value (store/resolve-id id-arg) :stage)))

(defn show [[id-arg]]
  (let [id (store/resolve-id id-arg)
        {:keys [title status state] :as view} (history/view id)]
    (println (str "TASK: " id))
    (println (str "TITLE: " title))
    (println (str "STATUS: " status))
    (println (str "STAGE: " (:stage state)))
    (println (str "ROUTE: " (:route state)))
    (println (str "GATES: " (flow/gates-shown state)))
    (history/print-body view)))

(defn start [[id-arg]]
  (let [id (open-task id-arg)
        dir (add-worktree id)]
    (hook/install (shell/repo-root))
    (metrics/load! dir)
    (let [{:keys [title state] :as view} (history/view id)]
      (println (str "TASK: " id))
      (println (str "TITLE: " title))
      (println (str "STAGE: " (:stage state)))
      (println (str "ROUTE: " (:route state)))
      (println (str "GATES: " (flow/gates-shown state)))
      (doseq [[key value] (record/link-fields (first (:records view)))]
        (println (str (str/upper-case key) ": " value)))
      (println (str "BRANCH: " (record/branch id)))
      (println (str "DIR: " dir))
      (history/print-brief id view))))

(defn- to-refusal [state target records]
  (flow/to-refusal state target (config/sends-back? (:stage state)) records))

(defn- tree-of [commit]
  (git (shell/repo-root) "rev-parse" (str commit "^{tree}")))

(defn- checks-refusal
  "Why the stage of state cannot hand off head, or nil: a stage whose role is
  checked needs a passing check record for head's tree."
  [id state records head]
  (when (config/checked? (:stage state))
    (let [newest (last (filter #(= "check" (:record %)) records))]
      (checks/refusal id newest (and newest (= (tree-of (:commit newest)) (tree-of head)))))))

(defn- handoff-entry
  "The store/write! step of handoff: re-checks the refusals against the records
  it appends to, then returns the handoff record."
  [id target {:keys [from to head summary missing carried]}]
  (fn [records]
    (let [state (last records)]
      (refuse (flow/handoff-refusal state (role-head id)))
      (refuse (to-refusal state target records))
      (refuse (checks-refusal id state records head))
      (cond-> (flow/handoff state from to head summary)
        missing (assoc :missing-tools missing)
        carried (merge carried)))))

(defn handoff
  "Records HEAD and moves the task on. role overrides the acting role,
  reviewed? skips the missing-tool check, which the review ran at the same
  commit, and carried, the :backend and :dispatched of another
  record, replaces the recording backend."
  [[id-arg & args] {:keys [role reviewed? carried]}]
  (let [id (open-task id-arg)
        {target :to :keys [summary allow?]} (options/handoff args)
        state (store/state id)
        _ (refuse (flow/handoff-refusal state))
        _ (refuse (to-refusal state target (store/open-records id)))
        from (or role (acting-role state))
        to (flow/next-stage state target)
        _ (when (not= "done" to) (config/require-role to))
        head (role-head id)]
    (refuse (flow/handoff-refusal state head))
    (refuse (checks-refusal id state (store/open-records id) head))
    (store/write! id (handoff-entry id target {:from from :to to :head head :summary summary
                                               :missing (when-not reviewed? (missing-tools! id head allow?))
                                               :carried carried}))
    (metrics/save! id (worktree-of id))
    (when (and (= "done" to) (fs/directory? (worktree-of id)))
      (git (worktree-of id) "reset" "--quiet" "--hard"))
    (println (str "HANDOFF: " id " " from " -> " to " at " head))))

(defn- configured-checks
  "The checks of kevin/checks.conf as the commit the task branch started from
  has it, so a task cannot loosen its own checks. Stops with exit 2 when that
  commit has no usable checks.conf."
  [records]
  (let [base (flow/created-commit records)
        result (shell/run {:dir (shell/repo-root)} "git" "show" (str base ":kevin/checks.conf"))
        found (when (shell/ok? result) (checks/parse (shell/conf-lines (:out result))))
        problems (cond (not (shell/ok? result)) ["kevin/checks.conf: missing on the branch the task started from"]
                       (empty? found) ["kevin/checks.conf: no checks"]
                       :else (checks/problems found))]
    (when (seq problems)
      (doseq [problem problems] (println (str "CHECKS: MISCONFIGURED: " problem)))
      (shell/fail 2 nil))
    {:base base :checks found}))

(defn- run-check
  "The check with the exit status of its command, run with bash -c from dir
  with its output on stderr. Prints the CHECK line."
  [dir {:keys [name command] :as check}]
  (let [exit (:exit (shell/run {:dir dir :out *err* :err *err*} "bash" "-c" command))]
    (binding [*out* *err*] (flush))
    (println (str "CHECK: " (if (zero? exit) "passed" "failed") ": " name
                  (when-not (zero? exit) (str " (exit " exit ")"))))
    (assoc check :exit exit)))

(defn check
  "Runs the checks that the task's changed files call for on the role's
  commit, and records the result. Exits 0 on pass, 1 on fail, 2 when the
  checks are misconfigured, 3 when the same checks failed three runs in a row."
  [[id-arg & more]]
  (when (seq more) (shell/die "check takes [<id>]"))
  (let [id (open-task id-arg)
        dir (worktree! id)
        head (role-head id)
        {:keys [base] found :checks} (configured-checks (store/open-records id))
        changed (shell/lines (git dir "diff" "--name-only" "--no-renames" base head))
        applicable (filter #(checks/applies? % changed) found)
        results (mapv #(run-check dir %) applicable)
        verdict (checks/verdict results)
        skipped (map :name (remove (set applicable) found))]
    (write! id "check" acting-role (constantly {:checks verdict :text (checks/summary results skipped)}))
    (println (str "CHECKS: " id " " verdict " at " head))
    (cond (checks/stuck? (store/open-records id))
          (do (println (str "STUCK: the same checks failed " checks/stuck-after " runs in a row; run: kevin ask " id " \"<question>\""))
              (shell/fail 3 nil))
          (= "fail" verdict) (shell/fail 1 nil))))

(defn ask [[id-arg & args]]
  (let [id (open-task id-arg)
        complaint "ask needs a question"
        text (options/free-text args complaint)]
    (when-not (options/option-like "ask" text complaint)
      (write! id "question" acting-role (constantly {:text text :needs "operator"}))
      (println (str "ASKED: " id " waits for the operator")))))

(defn answer [[id-arg & args]]
  (operator-only! "answer")
  (let [id (open-task id-arg)
        complaint "answer needs text"
        text (options/free-text args complaint)]
    (when-not (options/option-like "answer" text complaint)
      (let [rec (write! id "answer" "operator" (constantly {:text text :needs "none"}))]
        (println (str "ANSWERED: " id " resumes at stage:" (:stage rec)))))))

(defn review [[id-arg & args]]
  (let [id (open-task id-arg)
        [allow? args] (options/allow-missing-tool args)
        summary (str/trim (options/message "specification ready for review" args))
        head (role-head id)
        role (acting-role (store/state id))
        missing (missing-tools! id head allow?)]
    (write! id "review" role (constantly (cond-> {:text summary :needs "approval"
                                                  :reviewed (git (shell/repo-root) "rev-parse" head)}
                                           missing (assoc :missing-tools missing))))
    (println (str "REVIEW: " id " waits for operator approval"))))

(defn- approval-fields
  "The approval record's fields: with a Lore-id and the rejected values when
  the operator approved over any findings."
  [rejected]
  (cond-> {:needs "none"}
    (seq rejected) (assoc :lore-id (lore/new-id) :rejected rejected)))

(defn- approved-review
  "The newest review record, with :backend and :dispatched nil when it carries
  nothing."
  [records]
  (merge {:backend nil :dispatched nil} (last (filter #(= "review" (:record %)) records))))

(defn approve [[id-arg & args]]
  (operator-only! "approve")
  (let [id (open-task id-arg)
        rejected (options/rejections args)
        state (store/state id)
        to (flow/next-stage state nil)]
    (refuse (flow/approval-refusal state))
    ;; The handoff's own checks run before the approval is recorded, so a
    ;; handoff that cannot happen leaves the task waiting for approval.
    (when (not= "done" to) (config/require-role to))
    (store/write! id
                  (fn [records]
                    (let [state (last records)]
                      (refuse (flow/approval-refusal state (flow/reviewed-commit records) (role-head id)))
                      (flow/follow state "approval" "operator" (approval-fields rejected)))))
    ;; The review that asked for approval passed the missing-tool check at this
    ;; commit. Thus the handoff must not run it again. The
    ;; handoff is the role's, so it carries the backend of the role's review,
    ;; not the operator's.
    (handoff [id] {:role (acting-role state) :reviewed? true
                   :carried (select-keys (approved-review (store/open-records id)) [:backend :dispatched])})))

(defn- print-total-growth-warnings
  "Prints the WARNING lines of the task's newest spec revision after kevin reject."
  [id]
  (run! println (spec-revisions/warnings (:spec-revisions (history/spec-revisions (store/open-records id))))))

(defn reject [[id-arg & args]]
  (operator-only! "reject")
  (let [id (open-task id-arg)
        complaint "reject needs a reason"
        text (options/free-text args complaint)]
    (when-not (options/option-like "reject" text complaint)
      (let [rec (write! id "changes-requested" "operator"
                        (fn [state] (refuse (flow/approval-refusal state)) {:text text :needs "none"}))]
        (println (str "REJECTED: " id " stays at stage:" (:stage rec)))
        (when (= "specifier" (:stage rec))
          (print-total-growth-warnings id))))))

(defn spec-verdict
  "Records the spec-judge's spec verdict on the newest spec revision. Continue
  is an automatic send-back that kevin refuses when a limit holds."
  [[id-arg spec-verdict & args]]
  (operator-only! "spec-verdict")
  (let [id (open-task id-arg)
        text (record/free-text args)
        spec-judge (config/spec-judge)]
    (store/write! id
                  (fn [records]
                    (let [state (last records)
                          fields {:spec-verdict spec-verdict :text text}]
                      (refuse (spec-revisions/spec-verdict-refusal
                               (assoc fields :state state :spec-judge spec-judge
                                      :revisions (spec-revisions/spec-revisions records))))
                      (if (= "continue" spec-verdict)
                        (do (refuse (first (:limits (history/spec-revisions records))))
                            (flow/follow state "changes-requested" spec-judge (assoc fields :needs "none")))
                        (flow/follow state "spec-verdict" spec-judge fields)))))
    (println (str "SPEC-VERDICT: " id " " spec-verdict))))

(defn spec-revisions
  "Prints the spec revisions of the task's specification gate, with the record
  texts under --full. Reads only."
  [[id-arg & flags]]
  (when-not (contains? #{[] ["--full"]} (vec flags))
    (shell/die "spec-revisions takes <id> [--full]"))
  (let [{:keys [records]} (history/view (store/resolve-id id-arg))
        {found :spec-revisions limits :limits} (history/spec-revisions records)]
    (run! println (spec-revisions/report found (concat limits (spec-revisions/warnings found) (spec-revisions/notes found))
                                         (= ["--full"] flags)))))

(defn- finished-message [id state target]
  (record/message (merge (assoc (flow/finished state target) :task id) (store/recording-backend))))

(defn- verified!
  "Stops when the verification of the checkout at dir fails."
  [id target dir]
  (when-let [{:keys [command exit]} (verify/check! dir)]
    (shell/die "verification failed on the merge of " (record/branch id) " into " target ": "
               command " exited " exit)))

(defn- detached!
  "Calls (f dir) with the task's worktree at dir detached at commit. Then
  returns the worktree to the branch tip with no uncommitted change, discarding
  what f created or changed there."
  [id commit f]
  (let [dir (add-worktree id)]
    (git dir "checkout" "--quiet" "--detach" commit)
    (try
      (f dir)
      (finally
        (git dir "reset" "--quiet" "--hard")
        (git dir "clean" "--quiet" "-d" "--force")
        (git dir "checkout" "--quiet" (record/branch id))))))

(defn- verify-candidate!
  "Verifies the merge of the task branch into target, built without a commit in
  the task's worktree detached at target, so target is the current side as in
  the real merge. A candidate with conflicts is not verified; the merge into
  target reports them."
  [id target]
  (detached! id (or (plumbing/rev target) (shell/die "no branch " target))
             (fn [dir]
               (let [merged (shell/run {:dir dir :env (plumbing/author-env)}
                                       "git" "merge" "--no-ff" "--no-commit" "--quiet" (record/branch id))]
                 (cond (shell/ok? merged) (verified! id target dir)
                       (seq (shell/lines (git dir "diff" "--name-only" "--diff-filter=U"))) nil
                       :else (shell/fail (:exit merged) (shell/chomp (:err merged))))))))

(defn- verify-head!
  "Verifies the main checkout's HEAD as committed, in the task's worktree
  detached there, so uncommitted changes in the main checkout count for
  nothing."
  [id target]
  (detached! id (git (shell/repo-root) "rev-parse" "HEAD") #(verified! id target %)))

(defn- merge-task!
  "Merges the task into target, or stops with the conflicted files."
  [id state target]
  (git (shell/repo-root) "checkout" "--quiet" target)
  (when-let [files (store/merge! id (finished-message id state target))]
    (shell/die "merge of " (record/branch id) " into " target " stopped on conflicts: " (str/join " " files)
               "; resolve them, commit, then run: kevin finish " id)))

(defn- finish-by!
  "Does what flow/finish-action decided for the task and target: merges the
  branch, or verifies the merge already in HEAD and records the finished merge
  on top of it when HEAD lacks one and target is not protected, or stops."
  [id state target action]
  (case action
    :merge (do (verify-candidate! id target)
               (merge-task! id state target))
    (:keep :clean) (verify-head! id target)
    :record (do (verify-head! id target)
                (store/record-merge! id (finished-message id state target)))
    :protected (shell/die (flow/protected-refusal id target))
    :unmerged (shell/die (record/branch id) " has commits that HEAD does not contain; merge them, then run: kevin finish " id)
    (shell/die "task " id " is finished")))

(defn- finish-plan
  "The flow/finish-action for the task and the branch it lands on: into, or
  the current branch when into is blank, for a merge; the current branch for
  every action on HEAD. protected? tells whether a branch is protected."
  [id into protected?]
  (let [current (git (shell/repo-root) "rev-parse" "--abbrev-ref" "HEAD")
        tip (store/tip id)
        recorded? (some? (store/finished-record id))
        merged? (boolean (and tip (store/in-head? tip)))
        merge-target (if (str/blank? into) current into)
        action (flow/finish-action recorded? tip merged? (protected? (if (or merged? recorded?) current merge-target)))]
    [action (if (= :merge action) merge-target current)]))

(defn finish
  "Verifies the merge of a done task into its target, merges it, and removes
  its worktree and branch. Refuses a worktree with uncommitted changes, and
  never commits on a protected branch: there it only verifies and cleans up
  a merge already in HEAD. Run again after the operator commits a conflicting
  merge, it completes it."
  [[id-arg & args]]
  (operator-only! "finish")
  (let [id (store/resolve-id id-arg)
        _ (store/refuse-unclosed! id)
        {:keys [target]} (options/parse "finish" args {"--into" :target} {})
        _ (when (store/merging?) (shell/die "a merge is in progress; commit the merge first"))
        state (store/state id)
        _ (when (not= "done" (:stage state)) (shell/die "task is at stage:" (:stage state) ", not done"))
        _ (when (store/spike? id) (shell/die "task " id " is a spike and cannot be finished"))
        _ (check-worktree! id)
        protected? (let [default (store/default-branch)] #(flow/protected-branch? % default))
        _ (when (and (not (str/blank? target)) (protected? target)) (shell/die (flow/protected-refusal id target)))
        root (shell/repo-root)
        dir (worktree-of id)
        [action target] (finish-plan id target protected?)]
    (finish-by! id state target action)
    (when (fs/directory? dir) (git root "worktree" "remove" dir))
    (git root "branch" "-D" (record/branch id))
    (println (str "FINISHED: " id " merged into " target))))

(defn stats
  "Prints, per route, the tasks and how many a later task repaired, by who
  found the defect; then, per check, its runs and failures. Reads only."
  [args]
  (when (seq args) (shell/die "stats takes no arguments"))
  (when (plumbing/shallow?)
    (shell/warn "shallow repository: older tasks are truncated or missing; run git fetch --unshallow"))
  (let [tasks (for [{:keys [id records]} (history/harvest)
                    :let [created (first (filter #(= "created" (:record %)) records))]]
                {:id id :route (:route (last records)) :fixes (:fixes created) :found-by (:found-by created)
                 :records records})
        subjects (shell/lines (git (shell/repo-root) "log" "--merges" "--format=%s" "HEAD"))]
    (run! println (stats/lines (stats/route-rows tasks (stats/pull-requests subjects))
                               (stats/check-rows (mapcat :records tasks))))))

(defn harvest
  "Prints each task kevin knows as one JSON line: the finished ones first, after
  a warning on stderr in a shallow repository. Reads only; writes nothing."
  [args]
  (when (seq args) (shell/die "harvest takes no arguments"))
  (when (plumbing/shallow?)
    (shell/warn "shallow repository: older tasks are truncated or missing; run git fetch --unshallow"))
  (run! (comp println harvest/line) (history/harvest)))
