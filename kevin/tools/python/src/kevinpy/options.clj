(ns kevinpy.options
  (:require [clojure.string :as str]
            [kevincore.outcome :as outcome]))

(def usage "usage: kevin py <tools|test|property|coverage|crap|dry|mutate> [options]

Project options: --project PATH (a uv project in the Git worktree)
uv options:      --locked (default --frozen), --group NAME, --extra NAME (repeatable)
                 test, coverage, crap and mutate also accept -- PYTEST_ARGS
Change scope:    --base REF (coverage, crap, dry, mutate)
                 --all (crap, dry), --list (mutate)")

(def ^:private values
  {"--project" :project "--group" :groups "--extra" :extras "--base" :base})

(def ^:private flags
  {"--locked" :locked "--all" :all "--list" :list})

(def ^:private uv-options #{:project :locked :groups :extras})

(def ^:private allowed
  {"tools" #{} "test" uv-options "property" uv-options
   "coverage" (conj uv-options :base) "crap" (conj uv-options :base :all)
   "dry" #{:project :base :all} "mutate" (conj uv-options :base :list)})

(def ^:private pytest-commands #{"test" "coverage" "crap" "mutate"})

(defn- add-option [opts key value]
  (if (#{:groups :extras} key)
    (update opts key (fnil conj []) value)
    (assoc opts key (or value true))))

(defn- option-value [flag inline remaining]
  (let [value (or inline (first remaining))]
    (when (or (str/blank? value) (str/starts-with? value "-"))
      (throw (outcome/usage-error (str flag " requires a value"))))
    value))

(defn- parse-options [command args]
  (loop [opts {}, [arg & remaining] args]
    (if-not arg
      opts
      (let [[flag inline] (str/split arg #"=" 2)
            key (or (values flag) (flags flag))]
        (when-not (contains? (allowed command) key)
          (throw (outcome/usage-error (str command " does not accept " arg))))
        (if (values flag)
          (recur (add-option opts key (option-value flag inline remaining))
                 (if inline remaining (rest remaining)))
          (do
            (when inline (throw (outcome/usage-error (str flag " takes no value"))))
            (recur (add-option opts key nil) remaining)))))))

(defn parse [command args]
  (let [[before separator] (split-with #(not= "--" %) args)
        opts (parse-options command before)]
    (when (and (seq separator) (not (pytest-commands command)))
      (throw (outcome/usage-error (str command " does not accept pytest arguments"))))
    (assoc opts :pytest (vec (rest separator)))))
