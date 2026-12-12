(ns kevin.options-property
  (:require [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [speclj.core :refer [describe it should]]
            [kevin.options :as options]
            [kevin.property-support :refer [passes? word]]))

(def ^:private flag-values
  "Pairs of a flag, --many or --last, and its value."
  (gen/vector (gen/tuple (gen/elements ["--many" "--last"]) word) 0 8))

(describe "parse"
  (it "collects a many flag's values in order and keeps another flag's last value"
    (should (passes? (prop/for-all [pairs flag-values]
                       (let [opts (options/parse "t" (mapcat identity pairs) {"--many" :many "--last" :last}
                                                 {} #{} #{"--many"})
                             values-of (fn [flag] (seq (map second (filter #(= flag (first %)) pairs))))]
                         (and (= (values-of "--many") (seq (:many opts)))
                              (= (last (values-of "--last")) (:last opts)))))))))
