(ns kevincs.metrics-spec
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kevincs.core-test :as support]
            [speclj.core :refer :all]))

(def wrappers
  "Each .NET wrapper's LANGUAGE value for the test helpers, and its name."
  [[nil "kevin-cs"] ["fsharp" "kevin-fs"] ["vbnet" "kevin-vb"]])

(defn- env-for [language env]
  (cond-> env language (assoc "LANGUAGE" language)))

(defn- metrics [language env & args]
  (apply #'support/kevincs (env-for language env) "metrics" args))

(defn- metrics-process [language env & args]
  (apply #'support/kevincs-process (env-for language env) "metrics" args))

(defn- log [] (str (fs/path support/*repo* "dotnet.log")))

(def pin-check
  [["tool" "list" "--local" "brainfucknow.dotnetmetrics" "--format" "json"]
   ["dotnet-metrics" "--help"]])

(defn- refused
  "Runs metrics with `env`; asserts exit 2 and that dotnet-metrics never ran; returns stderr's last line."
  [language env]
  (let [{:keys [status err]} (metrics language (assoc env "FAKE_DOTNET_LOG" (log)))]
    (should= 2 status)
    (should-not (some #(and (= "dotnet-metrics" (first %)) (not= ["dotnet-metrics" "--help"] %))
                      (#'support/dotnet-calls (log))))
    (#'support/last-line err)))

(describe "dotnet-metrics through kevin cs, fs and vb"
  (around [example] (#'support/seed-repo example))

  (it "checks the pin, then passes every argument on unchanged and in order"
    (doseq [[language _] wrappers]
      (let [args ["." "--no-git" "--format" "json" "--exclude" "**/a.fs" "--exclude" "**/b.vb"
                  "--baseline" "tmp/before.json" "--" "-h" "--min-tokens" "x"]
            {:keys [status]} (apply metrics language {"FAKE_DOTNET_LOG" (log)} args)]
        (should= 0 status)
        (should= (conj pin-check (into ["dotnet-metrics"] args)) (#'support/dotnet-calls (log))))))

  (it "runs dotnet-metrics with no argument when given none"
    (metrics nil {"FAKE_DOTNET_LOG" (log)})
    (should= (conj pin-check ["dotnet-metrics"]) (#'support/dotnet-calls (log))))

  (it "passes --help to dotnet-metrics instead of printing the wrapper usage"
    (doseq [help ["--help" "-h"]]
      (let [{:keys [status lines]} (metrics nil {"FAKE_DOTNET_LOG" (log)} help)]
        (should= 0 status)
        (should-not (some #(str/starts-with? % "usage: kevin-cs") lines))
        (should= (conj pin-check ["dotnet-metrics" help]) (#'support/dotnet-calls (log))))))

  (it "keeps the exit status of dotnet-metrics"
    (should= 0 (:status (metrics nil {"FAKE_METRICS_EXIT" "0"} ".")))
    (should= 1 (:status (metrics "fsharp" {"FAKE_METRICS_EXIT" "1"} "." "/nonexistent/x.json")))
    (should= 2 (:status (metrics "vbnet" {"FAKE_METRICS_EXIT" "2"} "." "--bogus"))))

  (it "prints only the stdout and stderr of dotnet-metrics, the same for every wrapper"
    (let [results (for [[language _] wrappers]
                    (metrics-process language {} "." "--no-git" "--format" "json"))]
      (doseq [{:keys [status lines err]} results]
        (should= 0 status)
        (should= ["report:." "report:--no-git" "report:--format" "report:json"] lines)
        (should= "metrics stderr\n" err))
      (should= 1 (count (set results)))))

  (it "echoes no command line before the report"
    (doseq [[language _] wrappers]
      (should= [""] (:lines (metrics language {} "." "--no-git")))))

  (it "writes no file of its own"
    (let [before (:out (#'support/git "status" "--short" "--untracked-files=all"))]
      (doseq [[language _] wrappers]
        (should= 0 (:status (metrics-process language {} "."))))
      (should= before (:out (#'support/git "status" "--short" "--untracked-files=all")))))

  (it "refuses a missing pin with the pin instructions and exit 2"
    (doseq [[language _] wrappers]
      (should= (str "kevin-cs: dotnet tool list --local brainfucknow.dotnetmetrics found no brainfucknow.dotnetmetrics"
                    " (exit 1); ask the operator to pin one in a committed tool manifest at the repository root (in "
                    (fs/real-path support/*repo*) ": dotnet new tool-manifest (when the root has none), then dotnet tool"
                    " install brainfucknow.dotnetmetrics --version <version>, then commit the manifest)")
               (refused language {"FAKE_LIST_EXIT" "1" "FAKE_LIST_JSON" "{\"version\":1,\"data\":[]}"}))))

  (it "refuses an uncommitted pin"
    (let [manifest (fs/path support/*repo* ".config" "dotnet-tools.json")]
      (fs/create-dirs (fs/parent manifest))
      (spit (str manifest) "{\"version\":1,\"isRoot\":true,\"tools\":{}}\n")
      (should= (str "kevin-cs: brainfucknow.dotnetmetrics is pinned in " (fs/real-path manifest)
                    ", which is not committed; ask the operator to commit or remove it")
               (refused nil {"FAKE_LIST_JSON" (str "{\"version\":1,\"data\":[{\"packageId\":\"brainfucknow.dotnetmetrics\","
                                                   "\"manifest\":\"" (fs/real-path manifest) "\"}]}")}))))

  (it "refuses a pin whose tool does not start and advises the wrapper's tools command"
    (doseq [[language wrapper] wrappers]
      (let [{:keys [status err]} (metrics language {"FAKE_METRICS_PROBE_EXIT" "1" "FAKE_DOTNET_LOG" (log)})]
        (should= 2 status)
        (should= pin-check (#'support/dotnet-calls (log)))
        (should= (str "kevin-cs: dotnet dotnet-metrics --help exited 1; run " wrapper
                      " tools to restore the pinned dotnet-metrics")
                 (#'support/last-line err))))))

(describe "the .NET wrapper usage"
  (around [example] (#'support/seed-repo example))

  (it "lists metrics for every language"
    (doseq [[language _] wrappers]
      (let [{:keys [status lines]} (apply #'support/kevincs (env-for language {}) ["help"])]
        (should= 0 status)
        (should (some #(str/starts-with? (str/triml %) "metrics [dotnet-metrics args]") lines))))))
