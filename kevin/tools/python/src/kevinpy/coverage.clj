(ns kevinpy.coverage
  "coverage.py JSON reports: production files only, keyed from the Git root."
  (:require [kevincore.changes :as changes]
            [kevincore.outcome :as outcome]))

(defn- root-path
  "A report key, relative to the project directory `prefix` or absolute, as a
  path from the Git root. `root` is the Git root's absolute path, when known."
  ([key prefix] (root-path key prefix nil))
  ([key prefix root]
   (if (re-find #"^(/|[A-Za-z]:[\\/])" key)
     (changes/relative-path key root)
     (str prefix (changes/relative-path key nil)))))

(defn select-report
  "The report with only the files in `production`, without the totals that
  covered the other files."
  ([report prefix production] (select-report report prefix production nil))
  ([report prefix production root]
   (-> report
       (dissoc "totals")
       (update "files" #(into {} (filter (fn [[key _]] (production (root-path key prefix root)))) %)))))

(defn line-data
  "Executed and missing lines for each file of the report."
  ([report prefix] (line-data report prefix nil))
  ([report prefix root]
   (into {}
         (map (fn [[key {:strs [executed_lines missing_lines]}]]
                (when-not (and (sequential? executed_lines) (sequential? missing_lines))
                  (throw (outcome/usage-error (str "coverage.py JSON lacks line lists for " key))))
                [(root-path key prefix root) {:executed (set executed_lines) :missing (set missing_lines)}]))
         (get report "files"))))

(defn changed-coverage
  "[executed measured] among the changed lines that have coverage data."
  [data changed]
  (let [measured (for [[file lines] changed
                       :let [{:keys [executed missing]} (get data file)]
                       line lines
                       :when (or (contains? executed line) (contains? missing line))]
                   (contains? executed line))]
    [(count (filter true? measured)) (count measured)]))
