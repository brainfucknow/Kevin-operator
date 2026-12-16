(ns kevin.checks
  "The checks of kevin/checks.conf as plain values: which ones a set of changed
  paths calls for, the verdict and the record text of a run, and when a task
  is stuck on the same failures."
  (:require [clojure.string :as str]))

(def columns
  "<name> <glob>[,<glob>...] <command>")

(defn parse
  "The checks in conf-lines, the lines of checks.conf without blank and comment
  lines: each a :name, its :globs and the :command that is the rest of the
  line."
  [conf-lines]
  (vec (for [line conf-lines
             :let [[name globs command] (str/split line #"\s+" 3)]]
         {:name name :globs (if globs (str/split globs #",") []) :command (or command "")})))

(defn problems
  "Why the checks cannot run, check by check in file order."
  [checks]
  (vec (mapcat (fn [{:keys [name command]} earlier]
                 (cond-> []
                   (not (re-matches #"[A-Za-z0-9][A-Za-z0-9._-]*" (str name)))
                   (conj (str "checks.conf: check name '" name "' must be letters, digits, \".\", \"_\" and \"-\""))
                   (earlier name) (conj (str "checks.conf: check '" name "' listed twice"))
                   (str/blank? command) (conj (str "checks.conf: '" name "' needs " columns))))
               checks
               (reductions conj #{} (map :name checks)))))

(defn- glob-pattern
  "The regular expression of a glob: ** matches any text, * any text without a
  slash, ? one character that is not a slash."
  [glob]
  (re-pattern (apply str (for [token (re-seq #"\*\*|\*|\?|[^*?]+" glob)]
                           (case token
                             "**" ".*"
                             "*" "[^/]*"
                             "?" "[^/]"
                             (java.util.regex.Pattern/quote token))))))

(defn matches?
  "True when the glob matches the whole path."
  [glob path]
  (boolean (re-matches (glob-pattern glob) path)))

(defn applies?
  "True when one of the check's globs matches one of the paths."
  [{:keys [globs]} paths]
  (boolean (some (fn [glob] (some #(matches? glob %) paths)) globs)))

(defn verdict
  "pass when every result exited 0, else fail. No result passes: no check
  applied."
  [results]
  (if (every? #(zero? (:exit %)) results) "pass" "fail"))

(defn- line [label names]
  (when (seq names) (str label ": " (str/join " " names))))

(defn summary
  "The text of a check record: the passed, failed and skipped check names, one
  line each, a line left out when it has no name. results holds the :name and
  :exit of each check that ran; skipped the names of those that did not
  apply."
  [results skipped]
  (let [passed (map :name (filter #(zero? (:exit %)) results))
        failed (map :name (remove #(zero? (:exit %)) results))]
    (or (not-empty (str/join "\n" (keep identity [(line "passed" passed) (line "failed" failed)
                                                   (line "skipped" skipped)])))
        "no checks")))

(defn names
  "The check names on the label line of a check record's text."
  [label text]
  (if-let [[_ found] (re-find (re-pattern (str "(?m)^" label ": (.*)$")) (str text))]
    (str/split found #" ")
    []))

(def stuck-after
  "The failing runs in a row, with the same failed checks, that make a task stuck."
  3)

(defn stuck?
  "True when the newest stuck-after check records among records all failed on
  the same checks."
  [records]
  (let [newest (take-last stuck-after (filter #(= "check" (:record %)) records))]
    (and (= stuck-after (count newest))
         (every? #(= "fail" (:checks %)) newest)
         (apply = (map #(names "failed" (:text %)) newest)))))

(defn refusal
  "Why a stage whose role is checked cannot hand off, or nil: newest is the
  task's newest check record, and same-tree? tells whether its commit has the
  tree of the commit being handed off."
  [id newest same-tree?]
  (let [run (str "run: kevin check " id)]
    (cond (nil? newest) (str "this stage hands off only after its checks pass; " run)
          (not= "pass" (:checks newest)) (str "checks failed at " (:commit newest) "; fix the failures, then " run)
          (not same-tree?) (str "files changed since the checks passed at " (:commit newest) "; " run))))
