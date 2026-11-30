(ns kevinpy.policy-property-spec
  (:require [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [kevinpy.coverage :as coverage]
            [kevinpy.crap :as crap]
            [kevinpy.pytest :as pytest]
            [speclj.core :refer [describe it should=]]))

(def ^:private plain-arg
  (gen/fmap #(str "-k" %) gen/string-alphanumeric))

(def ^:private marker-arg
  (gen/one-of [(gen/fmap #(vector "-m" %) gen/string-alphanumeric)
               (gen/fmap #(vector (str "-m" %)) (gen/not-empty gen/string-alphanumeric))]))

(defn- passes? [property]
  (select-keys (tc/quick-check 200 property) [:pass? :shrunk]))

(describe "Python wrapper properties"
  (it "keeps every other argument and ends with one marker expression that leaves out property cases"
    (should= {:pass? true}
             (passes?
              (prop/for-all [parts (gen/vector (gen/one-of [(gen/fmap vector plain-arg) marker-arg]))]
                (let [args (vec (apply concat parts))
                      result (pytest/ordinary-args args)
                      expression (last result)]
                  (and (= (filterv #(re-matches #"-k.*" %) args) (vec (drop-last 2 result)))
                       (= "-m" (last (butlast result)))
                       (re-matches #"not property( and \(.*\))?" expression)))))))

  (it "counts each changed line with data once, and never more executed than measured"
    (should= {:pass? true}
             (passes?
              (prop/for-all [executed (gen/set (gen/choose 1 30))
                             missing (gen/set (gen/choose 1 30))
                             changed (gen/set (gen/choose 1 40))]
                (let [missing (apply disj missing executed)
                      [hits total] (coverage/changed-coverage {"a.py" {:executed executed :missing missing}}
                                                              {"a.py" changed})]
                  (and (= hits (count (filter executed changed)))
                       (= total (count (filter #(or (executed %) (missing %)) changed)))))))))

  (it "keeps line coverage between zero and one"
    (should= {:pass? true}
             (passes?
              (prop/for-all [executed (gen/set (gen/choose 1 30))
                             missing (gen/set (gen/choose 1 30))
                             start (gen/choose 1 20)
                             length (gen/choose 0 15)]
                (let [unit {:line start :last-line (+ start length) :nested []}
                      value (crap/line-coverage {:executed executed :missing (apply disj missing executed)} unit)]
                  (<= 0.0 value 1.0)))))))
