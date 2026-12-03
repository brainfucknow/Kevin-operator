(ns kevinpy.artifacts
  "Report and scratch directories under the worktree's tmp/, and reading reports."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [kevincore.outcome :as outcome]))

(defn- ensure-dir [path]
  (when (fs/sym-link? path)
    (throw (outcome/usage-error (str "report or scratch path is a symbolic link: " path))))
  (fs/create-dirs path)
  path)

(defn scratch-dir
  "tmp/python/<name>, kept between runs."
  [{:keys [root]} name]
  (doseq [path [(fs/path root "tmp") (fs/path root "tmp" "python")]] (ensure-dir path))
  (str (ensure-dir (fs/path root "tmp" "python" name))))

(defn run-dir
  "A fresh tmp/<name>/run-* directory."
  [{:keys [root]} name]
  (doseq [path [(fs/path root "tmp") (fs/path root "tmp" name)]] (ensure-dir path))
  (fs/create-temp-dir {:dir (fs/path root "tmp" name) :prefix "run-"}))

(defn json-report [tool path]
  (try
    (json/parse-string (slurp (str path)))
    (catch Exception e
      (throw (outcome/usage-error (str tool " report " path ": " (ex-message e)))))))

(defn parse-json [tool text]
  (try
    (json/parse-string text)
    (catch Exception e
      (throw (outcome/usage-error (str tool " returned invalid JSON: " (ex-message e)))))))
