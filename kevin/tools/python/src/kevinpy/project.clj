(ns kevinpy.project
  "The uv project in the Git worktree, its production source and changed lines."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kevincore.git :as git]
            [kevincore.outcome :as outcome]
            [kevincore.shell :as shell]
            [kevinpy.layout :as layout]))

(defn- canonical [path]
  (str (fs/canonicalize path)))

(defn- repo-root [cwd]
  (canonical (try (git/repo-root :dir cwd)
                  (catch Exception e
                    (throw (outcome/usage-error (str "not in a Git worktree: " (ex-message e))))))))

(defn- project-dir [cwd root requested]
  (let [path (fs/path cwd requested)
        dir (if (fs/exists? path) (canonical path) (str path))]
    (when-not (and (fs/directory? dir) (fs/starts-with? dir root))
      (throw (outcome/usage-error (str "the project must be a directory in the Git worktree " root ": " requested))))
    (when-not (fs/regular-file? (fs/path dir "pyproject.toml"))
      (throw (outcome/usage-error (str "pyproject.toml is missing in " dir))))
    dir))

(defn load-project
  "The options with :root (the Git worktree), :dir (the project directory) and
  :prefix (that directory's path from the root, \"\" or ending in /)."
  [opts]
  (let [cwd (canonical (or shell/*dir* "."))
        root (repo-root cwd)
        dir (project-dir cwd root (or (:project opts) cwd))
        relative (str/replace (str (fs/relativize root dir)) fs/file-separator "/")]
    (assoc opts :root root :dir dir :prefix (if (str/blank? relative) "" (str relative "/")))))

(defn project-files
  "Tracked and untracked, non-ignored files under the project directory that
  exist, as paths from the Git root."
  [{:keys [root dir]}]
  (->> (str/split (git/git ["ls-files" "-z" "--full-name" "--cached" "--others" "--exclude-standard"] :dir dir)
                  #"\u0000")
       (remove str/blank?)
       distinct
       (filter #(fs/regular-file? (fs/path root %) {:nofollow-links true}))))

(defn source-files
  "Production source: project files that are not tests, outside tmp/."
  [{:keys [prefix] :as project}]
  (into (sorted-set)
        (filter #(and (not (str/starts-with? % "tmp/"))
                      (layout/production-file? (subs % (count prefix)))))
        (project-files project)))

(defn changed-lines
  "Changed lines of `files` since the merge base, or nil with --all."
  [{:keys [all dir] :as project} files]
  (when-not all
    (select-keys (git/collect-changed-lines {:base (git/base-ref project) :dir dir :pathspecs ["*.py"]})
                 files)))
