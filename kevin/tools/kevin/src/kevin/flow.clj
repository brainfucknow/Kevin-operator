(ns kevin.flow
  "How records move a task along its route, as plain values. state is the
  newest record of a task: its :stage, :route, :gates and :needs. A refusal is
  the message a command stops with, or nil to go on."
  (:require [clojure.string :as str]
            [kevin.record :as record]))

(defn route-list [route]
  (if (str/blank? route) [] (str/split route #",")))

(defn gates-list
  "The gate roles of a task's :gates value; empty for none."
  [gates]
  (route-list gates))

(defn gates-shown
  "The task's gates as kevin prints them: the comma list, or none."
  [{:keys [gates]}]
  (record/shown-gates gates))

(defn gates-refusal
  "Why spec cannot name a task's gates, or nil: it is none or a comma list of
  gate-roles. label names the option or command in the message."
  [label spec gate-roles]
  (let [names (str/split (str spec) #"," -1)]
    (cond (= "none" spec) nil
          (some str/blank? names) (str label " needs gate roles or none, got '" spec "'")
          :else (when-let [bad (first (remove (set gate-roles) names))]
                  (str label ": '" bad "' is not a gate role (see kevin gates), got '" spec "'")))))

(defn gates-value
  "The :gates value of a spec that gates-refusal accepts: its gate roles once
  each, in the order of gate-roles, or nil for none."
  [spec gate-roles]
  (when-not (= "none" spec)
    (not-empty (str/join "," (filter (set (route-list spec)) gate-roles)))))

(defn waiting?
  "True when the task waits on the operator."
  [{:keys [needs]}]
  (not= "none" needs))

(defn next-stage
  "to when it is given, else the role after the stage on the route, else done."
  [{:keys [stage route]} to]
  (or (not-empty to) (second (drop-while #(not= stage %) (route-list route))) "done"))

(def send-back-cap
  "The send-backs a task may have."
  2)

(defn- sent-back?
  "True when rec is a handoff whose target comes before its sender on the
  route the record carries."
  [{:keys [record route stage from]}]
  (let [at #(.indexOf ^java.util.List (route-list route) %)]
    (and (= "handoff" record) (< -1 (at stage) (at from)))))

(defn send-backs
  "The number of send-backs among records, each counted against its own route."
  [records]
  (count (filter sent-back? records)))

(defn- earlier? [{:keys [stage route]} to]
  (boolean (some #{to} (take-while #(not= stage %) (route-list route)))))

(defn- send-back-refusal
  "Refuses a send-back to the specifier, and the one past the cap."
  [to records]
  (let [sent (send-backs records)]
    (cond (= "specifier" to) "--to specifier: a task cannot go back to the specifier"
          (>= sent send-back-cap) (str "--to " to ": task was sent back " sent " times; ask the operator"))))

(defn to-refusal
  "Refuses a --to that skips past the route: to must be the stage, a later role
  on the route, or done after the route's last role. When send-back? (the
  stage's role has the send-back flag), to may also be an earlier role on the
  route other than the specifier, while records, the task's records, hold
  fewer than send-back-cap send-backs."
  ([state to] (to-refusal state to false []))
  ([{:keys [stage route] :as state} to send-back? records]
   (cond
     (or (str/blank? to)
         (some #{to} (drop-while #(not= stage %) (route-list route)))
         (= to (next-stage state nil)))
     nil
     (and send-back? (earlier? state to))
     (send-back-refusal to records)
     (= "done" to)
     (str "--to done skips the rest of route '" route "' after stage:" stage "; hand off to the next role")
     :else
     (str "--to " to " is not on route '" route "' at or after stage:" stage))))

(defn handoff-refusal
  ([state] (handoff-refusal state (:commit state)))
  ([state head]
   (cond
     (waiting? state)
     (str "task is waiting on the operator (needs:" (:needs state) "); handoff refused")
     (= "specifier" (:stage state))
     (cond
       (not (and (= "approval" (:record state)) (= "operator" (:from state))))
       "specification requires operator approval; run kevin review and kevin approve"
       (not= (:commit state) head)
       "specification changed since approval; run kevin review again"))))

(defn approval-refusal
  ([state]
   (when (not= "approval" (:needs state)) "task is not waiting for approval"))
  ([state reviewed head]
   (or (approval-refusal state)
       (when-not (record/same-commit? reviewed head)
         "specification changed since review; run kevin review again"))))

(defn operator-refusal
  "Refuses the operator's command when dispatched names the role or gate that
  kevin dispatch runs: new tasks, approval, decisions, answers, rejections,
  routes, gates and finishing are the operator's."
  [command dispatched]
  (when-not (str/blank? dispatched)
    (str command " is the operator's; the dispatched " dispatched " cannot run it")))

(defn operator-record
  "The first record that the operator wrote among records, or nil."
  [records]
  (first (filter #(= "operator" (:from %)) records)))

(defn reviewed-commit
  "The commit the newest review record reviewed: the one it names, else, for a
  review made before kevin named it, the commit the record sits on. A rebase
  moves the record onto another commit but keeps the one it names."
  [records]
  (let [{:keys [reviewed commit]} (last (filter #(= "review" (:record %)) records))]
    (or reviewed commit)))

(defn route-refusal
  "Refuses a route that drops the stage of an open task."
  [{:keys [stage]} route]
  (when-not (or (= "done" stage) (some #{stage} (route-list route)))
    (str "route '" route "' does not contain the current stage '" stage "'")))

(defn created
  "The first record of a task on route; its free text holds the title and the request."
  [title request route]
  {:record "created" :from "operator" :text (record/created-text title request)
   :stage (first (route-list route)) :route route :needs "none"})

(defn follow
  "The record of type by from after state: its stage, route, gates and needs,
  with fields over them."
  [state type from fields]
  (merge (select-keys state [:stage :route :gates :needs]) {:record type :from from} fields))

(defn- with-gates
  "rec with the :gates of state, when the task has any."
  [rec state]
  (cond-> rec (:gates state) (assoc :gates (:gates state))))

(defn handoff
  "The record that hands the role's commit head from from to to. A blank
  summary says the work is complete."
  [state from to head summary]
  (with-gates {:record "handoff" :from from :stage to :route (:route state) :needs "none" :commit head
               :text (or (not-empty (str/trim (str summary))) (str from " work complete"))}
              state))

(defn finished
  "The record of the merge into target."
  [state target]
  (with-gates {:record "finished" :from "operator" :stage "done" :route (:route state) :needs "none"
               :merged-into target}
              state))

(def ^:private protected-names #{"main" "master" "develop" "release"})

(defn protected-branch?
  "True when kevin finish must not commit on branch: it is main, master,
  develop or release, or the repository's default branch."
  [branch default-branch]
  (or (contains? protected-names branch) (= default-branch branch)))

(defn protected-refusal
  "Why kevin finish does not merge the task into the protected branch, and
  how the work reaches it instead."
  [id branch]
  (let [task-branch (record/branch id)]
    (str "refusing to merge " task-branch " into " branch ": " branch " is a protected branch; push " task-branch
         ", open a pull request into " branch ", merge it with a merge commit, pull " branch
         ", then run: kevin finish " id)))

(defn finish-action
  "What kevin finish does with a done task, from whether HEAD's history has its
  finished record (recorded?), its branch tip (nil when it has no branch),
  whether HEAD contains the tip (tip-merged?) and whether the branch the
  action lands on is protected (protected?): :keep HEAD when it has the record
  and the tip; on a protected branch, :clean up when HEAD contains the tip and
  refuse with :protected when it does not; else :unmerged when the branch
  moved after the recorded merge, :record the finished merge on top of HEAD
  when HEAD contains the tip, :merge the branch when HEAD has neither; nil when
  the task is finished. No action rewrites a commit HEAD already has, and none
  writes a commit on a protected branch."
  [recorded? tip tip-merged? protected?]
  (cond (nil? tip) nil
        (and recorded? tip-merged?) :keep
        protected? (if tip-merged? :clean :protected)
        recorded? :unmerged
        tip-merged? :record
        :else :merge))

(defn role-commit
  "The role's commit at the branch tip: the tip itself, or the commit under the
  newest record when the tip is that record."
  [tip newest]
  (if (= tip (:sha newest)) (:commit newest) tip))

(defn created-commit
  "The commit the task branch started from."
  [records]
  (:commit (first (filter #(= "created" (:record %)) records))))

(defn last-milestone-commit
  "The role's commit of the newest created, review or handoff record."
  [records]
  (:commit (last (filter record/milestone? records))))
