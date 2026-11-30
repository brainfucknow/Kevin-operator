(ns kevinpy.mutation
  "Which functions mutmut mutates, and the verdict on its outcomes."
  (:require [clojure.string :as str]
            [kevincore.changes :as changes]
            [kevinpy.layout :as layout]))

(def ^:private class-separator "ǁ")

(defn- mutant-key [{:keys [name classname]}]
  (if classname
    (str "x" class-separator classname class-separator name)
    (str "x_" name)))

(defn eligible
  "The units that changed lines touch, each with the mutant-name :prefix mutmut
  gives it. Files are relative to the Git root; `prefix` is the project
  directory's path from there."
  [units-by-file changed prefix]
  (vec (for [[file units] (sort units-by-file)
             unit units
             :when (changes/overlaps? file (:line unit) (:last-line unit) changed)]
         (assoc unit :file file
                :prefix (str (layout/module-name (subs file (count prefix))) "."
                             (mutant-key unit) "__mutmut_")))))

(defn parse-results
  "mutmut results --all true output: each mutant name with its outcome."
  [text]
  (into {}
        (keep #(when-let [[_ name status] (re-matches #"\s+(\S+): (.+)" %)] [name (str/trim status)]))
        (str/split-lines text)))

(defn tally [results prefixes]
  (frequencies (for [[name status] results
                     :when (some #(str/starts-with? name %) prefixes)]
                 status)))

(def ^:private killed #{"killed" "caught by type check"})

(defn verdict
  "1 when any selected mutant is not killed."
  [counts]
  (if (some (fn [[status n]] (and (pos? n) (not (killed status)))) counts) 1 0))
