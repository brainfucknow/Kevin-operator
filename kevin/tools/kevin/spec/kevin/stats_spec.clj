(ns kevin.stats-spec
  (:require [speclj.core :refer [describe it should=]]
            [kevin.stats :as stats]))

(def ^:private tasks
  [{:id "a-1" :route "coder,qa"}
   {:id "b-2" :route "coder,qa"}
   {:id "c-3" :route "build,diff-review"}
   {:id "d-4" :route "coder,qa" :fixes "a-1" :found-by "ci"}
   {:id "e-5" :route "coder,qa" :fixes "#7" :found-by "pr-review"}
   {:id "f-6" :route "build,diff-review" :fixes "a-1"}
   {:id "g-7" :route "build,diff-review" :fixes "#99" :found-by "operator"}])

(describe "pull-requests"
  (it "maps a pull request number to the task of its merged branch"
    (should= {"#7" "c-3" "#12" "x-9"}
             (stats/pull-requests ["Merge pull request #7 from owner/swarm/c-3"
                                   "Merge pull request #12 from swarm/x-9"
                                   "Merge pull request #8 from owner/feature"
                                   "Merge branch 'main'"]))))

(describe "route-rows"
  (it "counts per route the tasks, the repaired ones and the repairs by finder"
    (should= [{:route "coder,qa" :tasks 4 :repaired 1 :finders [0 1 0 1]}
              {:route "build,diff-review" :tasks 3 :repaired 1 :finders [1 0 0 0]}
              {:route "unattributed" :tasks nil :repaired 1 :finders [0 0 1 0]}]
             (stats/route-rows tasks {"#7" "c-3"})))

  (it "has no unattributed row when every repair names a known task"
    (should= [{:route "coder,qa" :tasks 2 :repaired 1 :finders [0 0 0 1]}]
             (stats/route-rows [{:id "a-1" :route "coder,qa"} {:id "b-2" :route "coder,qa" :fixes "a-1"}] {}))))

(describe "check-rows"
  (it "counts runs and failures per check name over the check records"
    (should= [{:name "lint" :runs 2 :failed 1} {:name "unit" :runs 1 :failed 0}]
             (stats/check-rows [{:record "check" :text "passed: unit\nfailed: lint\nskipped: docs"}
                                {:record "handoff" :text "passed: nothing"}
                                {:record "check" :text "passed: lint"}]))))

(describe "lines"
  (it "prints a header, a tab-separated line per route and a CHECK line per check"
    (should= ["ROUTE\tTASKS\tREPAIRED\tpr-review\tci\toperator\tlater-task"
              "coder,qa\t4\t1\t0\t1\t0\t1"
              "unattributed\t-\t1\t0\t0\t1\t0"
              "CHECK\tlint\truns=2\tfailed=1"]
             (stats/lines [{:route "coder,qa" :tasks 4 :repaired 1 :finders [0 1 0 1]}
                           {:route "unattributed" :tasks nil :repaired 1 :finders [0 0 1 0]}]
                          [{:name "lint" :runs 2 :failed 1}]))))
