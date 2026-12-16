(ns kevin.stats
  "What kevin stats prints, as plain values: per route, how many tasks a later
  task repaired and who found the defect; per check, how often it ran and
  failed."
  (:require [clojure.string :as str]
            [kevin.checks :as checks]))

(def finders
  "The columns that count repairs, by who found the defect. A repair without a
  found-by value was found by a later task."
  ["pr-review" "ci" "operator" "later-task"])

(defn pull-requests
  "The task of each pull request number among the subjects of merge commits:
  `Merge pull request #<n> from <owner>/swarm/<id>`."
  [subjects]
  (into {} (for [subject subjects
                 :let [[_ number id] (re-matches #"Merge pull request (#[0-9]+) from \S*?swarm/(\S+)" subject)]
                 :when number]
             [number id])))

(defn- repaired-task
  "The id of the task that a :fixes value names: itself, or the task of the
  pull request it names; nil when no known task has it."
  [fixes by-pull-request known]
  (known (get by-pull-request fixes fixes)))

(defn- finder-counts [repairs]
  (let [counted (frequencies (map #(or (:found-by %) "later-task") repairs))]
    (mapv #(get counted % 0) finders)))

(defn route-rows
  "One row per route, most tasks first, then by route: the route, its tasks,
  how many of them a later task repaired, and the repairs by finder. A last
  row, route unattributed, counts the repairs that name no known task. tasks
  hold :id, :route, :fixes and :found-by."
  [tasks by-pull-request]
  (let [known (set (map :id tasks))
        repairs (for [{:keys [fixes] :as task} tasks :when fixes]
                  (assoc task :repaired (repaired-task fixes by-pull-request known)))
        by-repaired (group-by :repaired repairs)
        rows (for [[route members] (group-by :route tasks)
                   :let [ids (map :id members)]]
               {:route route :tasks (count members)
                :repaired (count (filter by-repaired ids))
                :finders (finder-counts (mapcat by-repaired ids))})
        unattributed (by-repaired nil)]
    (cond-> (vec (sort-by (juxt (comp - :tasks) :route) rows))
      (seq unattributed) (conj {:route "unattributed" :tasks nil :repaired (count unattributed)
                                :finders (finder-counts unattributed)}))))

(defn check-rows
  "One row per check name, by name: how often it ran and how often it failed,
  over the check records among records."
  [records]
  (let [texts (map :text (filter #(= "check" (:record %)) records))
        failed (frequencies (mapcat #(checks/names "failed" %) texts))
        passed (frequencies (mapcat #(checks/names "passed" %) texts))]
    (vec (for [name (sort (distinct (concat (keys failed) (keys passed))))]
           {:name name :runs (+ (get failed name 0) (get passed name 0)) :failed (get failed name 0)}))))

(defn lines
  "The lines kevin stats prints: a header and a tab-separated line per route
  row, then a CHECK line per check row."
  [route-rows check-rows]
  (concat [(str/join "\t" (concat ["ROUTE" "TASKS" "REPAIRED"] finders))]
          (for [{:keys [route tasks repaired finders]} route-rows]
            (str/join "\t" (concat [route (or tasks "-") repaired] finders)))
          (for [{:keys [name runs failed]} check-rows]
            (str/join "\t" ["CHECK" name (str "runs=" runs) (str "failed=" failed)]))))
