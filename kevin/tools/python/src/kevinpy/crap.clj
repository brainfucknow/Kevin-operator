(ns kevinpy.crap
  "CRAP for Python functions: radon complexity with coverage.py line coverage."
  (:require [kevincore.crap :as crap]))

(defn- own-lines [{:keys [line last-line nested]}]
  (reduce (fn [lines [start end]] (apply disj lines (range start (inc end))))
          (set (range line (inc last-line)))
          nested))

(defn line-coverage
  "Executed over measured lines among the unit's own lines: 1 with none
  measured, 0 when the file has no coverage data."
  [data unit]
  (if (nil? data)
    0.0
    (let [lines (own-lines unit)
          executed (count (filter (:executed data) lines))
          measured (+ executed (count (filter (:missing data) lines)))]
      (if (zero? measured) 1.0 (double (/ executed measured))))))

(defn score
  "Scored units for kevincore.crap, from radon functions and coverage data by file."
  [functions-by-file data-by-file]
  (for [[file units] functions-by-file
        unit units
        :let [coverage (line-coverage (get data-by-file file) unit)]]
    (assoc unit :file file :coverage coverage
           :crap (crap/crap-score (:complexity unit) coverage))))

(defn review [units]
  (crap/review crap/crap-limit (crap/sort-worst-first units) crap/format-row "function" false))
