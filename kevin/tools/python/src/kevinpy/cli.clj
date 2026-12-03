(ns kevinpy.cli
  (:require [kevincore.outcome :as outcome]
            [kevincore.shell :as shell]
            [kevinpy.analysis :as analysis]
            [kevinpy.dry :as dry]
            [kevinpy.mutate :as mutate]
            [kevinpy.options :as options]
            [kevinpy.project :as project]
            [kevinpy.testing :as testing]
            [kevinpy.tools :as tools]))

(def ^:private commands
  {"test" #(testing/test-run "test" %)
   "property" #(testing/test-run "property" %)
   "coverage" analysis/coverage
   "crap" analysis/crap
   "dry" dry/dry
   "mutate" mutate/mutate})

(def ^:private help-args #{"help" "--help" "-h"})

(defn main [[command & args]]
  (cond
    (or (nil? command) (help-args command) (help-args (first args)))
    (do (println options/usage) 0)

    (= "tools" command)
    (do (options/parse command args) (tools/show))

    (contains? commands command)
    (let [opts (options/parse command args)]
      (when-not (= "dry" command) (tools/require-tools command ["uv"]))
      ((commands command) (project/load-project opts)))

    :else (throw (outcome/usage-error (str "unknown command '" command "'\n" options/usage)))))

(defn -main [& args]
  (shell/run-main "kevin py" main args))
