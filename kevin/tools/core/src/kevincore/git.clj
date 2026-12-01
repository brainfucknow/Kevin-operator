(ns kevincore.git
  "The task's changed lines, read from git: the IO side of kevincore.changes."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [kevincore.changes :as changes]
            [kevincore.outcome :as outcome]
            [kevincore.shell :as shell]))

(defn git
  "Runs git with the given arguments and returns its stdout; throws on failure."
  [args & {:keys [dir env]}]
  (let [result (apply p/shell {:out :string :err :string :dir (or dir shell/*dir*)
                               :continue true :extra-env env}
                      "git" "-c" "core.quotePath=false" args)]
    (when-not (zero? (:exit result))
      (throw (ex-info (str "git " (str/join " " args) ": " (str/trim (:err result))) {})))
    (:out result)))

(defn succeeds?
  "Whether git exits 0 with the given arguments; its output is discarded."
  [args & {:keys [dir]}]
  (zero? (:exit (apply p/shell {:out :string :err :string :dir (or dir shell/*dir*) :continue true} "git" args))))

(defn repo-root [& {:keys [dir]}]
  (str/trim (git ["rev-parse" "--show-toplevel"] :dir dir)))

(defn ref-exists? [ref dir]
  (succeeds? ["rev-parse" "--verify" "--quiet" (str ref "^{commit}")] :dir dir))

(defn first-existing
  "The first of `refs` that is non-nil and satisfies `exists?`."
  [refs exists?]
  (some (fn [ref] (when (and ref (exists? ref)) ref)) refs))

(defn base-env
  "KEVIN_BASE, else the legacy SWARMFORGE_BASE, when either is not blank, as
  getenv (System/getenv by default) reads them."
  ([] (base-env #(System/getenv %)))
  ([getenv] (first (remove str/blank? (map getenv ["KEVIN_BASE" "SWARMFORGE_BASE"])))))

(defn default-base [dir]
  (or (first-existing [(base-env) "main" "master"] #(ref-exists? % dir))
      (throw (outcome/usage-error "no base branch found; pass --base <ref> or set KEVIN_BASE"))))

(defn base-ref
  "--base when given, else the default base."
  [opts]
  (or (:base opts) (default-base nil)))

(defn merge-base
  "The full SHA of the merge base between base and HEAD."
  [base & {:keys [dir]}]
  (str/trim (git ["merge-base" base "HEAD"] :dir dir)))

(defn- whole-file-lines [root file]
  (let [count (count (str/split (slurp (str (fs/file root file))) #"\n" -1))]
    (into (sorted-set) (range 1 (inc count)))))

(defn collect-changed-lines
  "Changed source lines for the task: everything since the merge base with
  `base`, committed or not, plus whole untracked files. `pathspecs` are git
  pathspecs naming the source files, such as *.cs. `include-untracked?` can
  restrict which untracked files are read. Paths are repo-relative."
  [{:keys [base dir pathspecs include-untracked?] :or {include-untracked? (constantly true)}}]
  (let [root (repo-root :dir dir)
        base-sha (merge-base base :dir dir)
        committed (changes/changed-lines-from-diff
                   (git (into ["diff" "-U0" "--no-color" "--no-ext-diff"
                               "--src-prefix=a/" "--dst-prefix=b/" "--inter-hunk-context=0"
                               base-sha "--"] pathspecs) :dir root))
        untracked (->> (str/split
                        (git (into ["ls-files" "-z" "--others" "--exclude-standard" "--full-name" "--"] pathspecs) :dir root)
                        #"\x00")
                       (remove str/blank?)
                       (filter include-untracked?))]
    (reduce (fn [changed file] (assoc changed file (whole-file-lines root file))) committed untracked)))

(defn changed-since-base
  "The command's changed-line scope: lines under `pathspecs` changed since
  the base, or nil with --all."
  [opts pathspecs]
  (when-not (:all opts)
    (collect-changed-lines {:base (base-ref opts) :pathspecs pathspecs})))
