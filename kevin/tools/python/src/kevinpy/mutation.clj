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

(defn source-paths
  "mutmut's source paths: the top-level directories of production source
  `files`, and the top-level files that hold a `selected` unit. Paths are from
  the Git root; `prefix` is the project directory's path from there."
  [prefix files selected]
  (let [split (fn [path] (str/split (subs path (count prefix)) #"/" 2))
        dirs (for [[top tail] (map split files) :when tail] top)
        tops (for [[top tail] (map (comp split :file) selected) :when (nil? tail)] top)]
    (vec (sort (set (concat dirs tops))))))

(defn select-results
  "The results whose mutant names start with one of `prefixes`, by name."
  [results prefixes]
  (into (sorted-map)
        (filter (fn [[name _]] (some #(str/starts-with? name %) prefixes)))
        results))

(defn tally [results prefixes]
  (into (sorted-map) (frequencies (vals (select-results results prefixes)))))

(def ^:private killed #{"killed" "caught by type check"})

(defn verdict
  "1 when any selected mutant is not killed."
  [counts]
  (if (some (fn [[status n]] (and (pos? n) (not (killed status)))) counts) 1 0))
