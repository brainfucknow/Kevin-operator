(ns kevinpy.policy-property-spec
  (:require [clojure.string]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [kevinpy.coverage :as coverage]
            [kevinpy.crap :as crap]
            [kevinpy.mutation :as mutation]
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
                  (<= 0.0 value 1.0))))))

  (it "gives mutmut each top-level directory of the source once, in order, and no nested path"
    (should= {:pass? true}
             (passes?
              (prop/for-all [paths (gen/vector (gen/vector (gen/elements ["a" "b" "c" "d.py"]) 1 3))
                             prefix (gen/elements ["" "p/"])]
                (let [files (map #(str prefix (clojure.string/join "/" %)) paths)
                      result (mutation/source-paths prefix files [])
                      dirs (set (for [path paths :when (next path)] (first path)))]
                  (and (= result (sort (distinct result)))
                       (= dirs (set result))))))))

  (it "tallies exactly the selected results"
    (should= {:pass? true}
             (passes?
              (prop/for-all [results (gen/map (gen/elements ["m.x_f__mutmut_1" "m.x_f__mutmut_2" "m.x_g__mutmut_1"
                                                             "m.x_ff__mutmut_1" "n.x_f__mutmut_1"])
                                              (gen/elements ["killed" "survived" "no tests"]))
                             prefixes (gen/vector (gen/elements ["m.x_f__mutmut_" "m.x_g__mutmut_" "n.x_"]))]
                (let [selected (mutation/select-results results prefixes)]
                  (and (every? (fn [name] (some #(clojure.string/starts-with? name %) prefixes)) (keys selected))
                       (= (count selected) (reduce + 0 (vals (mutation/tally results prefixes))))
                       (every? (fn [[name status]] (= status (get results name))) selected))))))))
