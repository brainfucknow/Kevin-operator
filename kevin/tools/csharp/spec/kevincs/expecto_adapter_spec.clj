(ns kevincs.expecto-adapter-spec
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kevincs.adapter :as adapter]
            [kevincs.core-test :as support]
            [speclj.core :refer :all]))

(defn- listing [name]
  (str (fs/path support/fixtures "dotnet-list" name)))

(defn- resolving
  "A captured single-framework listing, rewritten to resolve `version`, written under the scratch repository."
  [version]
  (let [file (str (fs/path support/*repo* (str "list-" version ".json")))]
    (spit file (str/replace (slurp (listing "floating-0.15.json"))
                            "\"resolvedVersion\": \"0.15.6\"" (str "\"resolvedVersion\": \"" version "\"")))
    file))

(defn- fs-run [env & args]
  (apply #'support/kevincs (assoc env "LANGUAGE" "fsharp") args))

(defn- dotnet-runs [result]
  (filterv #(or (str/starts-with? % "$ dotnet test") (str/includes? % " collect ")) (:lines result)))

(defn- list-calls [log]
  (filterv #(= "list" (first %)) (#'support/dotnet-calls log)))

(def coverage-report (str (fs/path support/fixtures "coverage" "coverage.cobertura.xml")))

(describe "YoloDev.Expecto.TestSdk version order"
  (it "refuses below 0.14.2 and exactly 1.0.0, and trusts every other version"
    (doseq [[version supported?] [["0.9.2" false] ["0.13.3" false] ["0.14.0" false] ["0.14.1" false]
                                  ["0.14.2" true] ["0.15.3" true] ["0.16.1" true]
                                  ["0.14.2-rc1" false] ["0.14.2.0" true]
                                  ["1.0.0" false] ["1.0.0.0" false] ["1.0.0-beta1" true]
                                  ["1.0.1" true] ["2.0.0" true]
                                  ["1.0.0+abc" false] ["0.14.2+abc" true] ["0.14.10" true] ["0.9.20" false]]]
      (should= [version supported?] [version (adapter/supported? version)]))))

(describe "Reading the resolved adapter version"
  (it "reads each framework's resolved version from captured dotnet list output"
    (should= [["net10.0" "0.15.6"]]
             (adapter/adapter-versions (slurp (listing "floating-0.15.json"))))
    (should= [["net10.0" "0.16.1"] ["net8.0" "1.0.0"]]
             (adapter/adapter-versions (slurp (listing "net8-1.0.0-net10-0.16.1.json")))))

  (it "names each unsupported framework and nothing for a supported one"
    (should= [] (adapter/findings "T/T.fsproj" {:exit 0 :out (slurp (listing "floating-0.15.json"))}))
    (let [[finding & more] (adapter/findings "T/T.fsproj" {:exit 0 :out (slurp (listing "net8-1.0.0-net10-0.16.1.json"))})]
      (should-be-nil more)
      (should-contain "T/T.fsproj" finding)
      (should-contain "net8.0" finding)
      (should-contain "1.0.0" finding)
      (should-not-contain "0.16.1" finding)
      (should-contain "0.14.2 or later, except 1.0.0" finding)))

  (it "reports dotnet's failure text when the toolchain cannot say"
    (let [[finding] (adapter/findings "T/T.fsproj" {:exit 1 :out (slurp (listing "restore-failed.json"))})]
      (should-contain "T/T.fsproj" finding)
      (should-contain "Restore failed. Run `dotnet restore` for more details on the issue." finding))
    (should-contain "not json" (first (adapter/findings "T/T.fsproj" {:exit 0 :out "not json"})))
    (should-contain "exited 3" (first (adapter/findings "T/T.fsproj" {:exit 3 :out ""}))))

  (it "finds nothing to refuse in a framework that reports no adapter"
    (should= [] (adapter/findings "T/T.fsproj"
                                  {:exit 0 :out "{\"version\":1,\"projects\":[{\"path\":\"T\",\"frameworks\":[{\"framework\":\"net10.0\"}]}]}"}))))

(describe "kevin-fs and unsupported Expecto adapters"
  (around [example] (#'support/seed-repo example))

  (it "refuses test, property and coverage before dotnet runs a test"
    (#'support/in-tree {"tests/A/A.fsproj" (#'support/declared "Laws") "tests/U/U.fsproj" support/xunit-fsproj}
      #(let [env {"FAKE_PACKAGES" (str "tests/A/A.fsproj=" (resolving "1.0.0")) "FAKE_COVERAGE" coverage-report}]
         (doseq [command ["test" "property" "coverage"]]
           (let [result (fs-run env command)]
             (should= [command 2] [command (:status result)])
             (should= [] (dotnet-runs result))
             (should-contain "tests/A/A.fsproj" (:err result))
             (should-contain "net10.0 resolves YoloDev.Expecto.TestSdk 1.0.0" (:err result))
             (should-contain "0.14.2 or later, except 1.0.0" (:err result))
             (should-not-contain "tests/U/U.fsproj" (:err result)))))))

  (it "reports every refused project of one run"
    (#'support/in-tree {"a/A.fsproj" (#'support/declared "P") "b/B.fsproj" (#'support/declared "Q")}
      #(let [result (fs-run {"FAKE_PACKAGES" (str "a/A.fsproj=" (resolving "1.0.0") ",b/B.fsproj=" (resolving "0.13.3"))} "test")]
         (should= 2 (:status result))
         (should-contain "a/A.fsproj: net10.0 resolves YoloDev.Expecto.TestSdk 1.0.0" (:err result))
         (should-contain "b/B.fsproj: net10.0 resolves YoloDev.Expecto.TestSdk 0.13.3" (:err result)))))

  (it "names the framework that resolves an unsupported version"
    (#'support/in-tree {"a/A.fsproj" (#'support/declared "P")}
      #(let [result (fs-run {"FAKE_PACKAGES" (str "a/A.fsproj=" (listing "net8-1.0.0-net10-0.16.1.json"))} "test")]
         (should= 2 (:status result))
         (should-contain "a/A.fsproj: net8.0 resolves YoloDev.Expecto.TestSdk 1.0.0" (:err result))
         (should-not-contain "0.16.1" (:err result)))))

  (it "refuses a restored project whose version dotnet cannot report, together with unsupported ones"
    (#'support/in-tree {"a/A.fsproj" (#'support/declared "P") "b/B.fsproj" (#'support/declared "Q")}
      #(doseq [command ["test" "coverage"]]
         (let [result (fs-run {"FAKE_LIST_FAILS" "a/A.fsproj" "FAKE_COVERAGE" coverage-report
                               "FAKE_PACKAGES" (str "b/B.fsproj=" (resolving "0.14.1"))} command)]
           (should= [command 2] [command (:status result)])
           (should= [] (dotnet-runs result))
           (should-contain "a/A.fsproj: dotnet cannot report its YoloDev.Expecto.TestSdk version: Restore failed." (:err result))
           (should-contain "b/B.fsproj: net10.0 resolves YoloDev.Expecto.TestSdk 0.14.1" (:err result))))))

  (it "looks up each Expecto project's version and runs a supported one with its filter"
    (#'support/in-tree {"a/A.fsproj" (#'support/declared "Laws") "b/B.fsproj" support/xunit-fsproj}
      #(let [log (str (fs/path support/*repo* "tmp-dotnet.log"))
             result (fs-run {"FAKE_DOTNET_LOG" log "FAKE_PACKAGES" (str "a/A.fsproj=" (resolving "0.16.1"))} "property")]
         (should= 0 (:status result))
         (should= [["list" "a/A.fsproj" "package" "--format" "json"]] (list-calls log))
         (should= ["$ dotnet test a/A.fsproj --filter FullyQualifiedName~Laws."
                   "$ dotnet test b/B.fsproj --filter Category=Property"]
                  (dotnet-runs result)))))

  (it "checks the declarations first and looks up no version when one is missing"
    (#'support/in-tree {"a/A.fsproj" (#'support/expecto-fsproj "") "b/B.fsproj" (#'support/declared "Q")}
      #(let [log (str (fs/path support/*repo* "tmp-dotnet.log"))
             result (fs-run {"FAKE_DOTNET_LOG" log "FAKE_PACKAGES" (str "b/B.fsproj=" (resolving "1.0.0"))} "test")]
         (should= 2 (:status result))
         (should-contain "KevinPropertyTestList" (:err result))
         (should-not-contain "1.0.0" (:err result))
         (should= [] (list-calls log)))))

  (it "leaves a solution filter target and other languages without a lookup"
    (#'support/in-tree {"a/A.fsproj" (#'support/declared "P")
                        "Tests.slnf" "{\"solution\":{\"path\":\"A.sln\",\"projects\":[\"a/A.fsproj\"]}}"}
      #(let [log (str (fs/path support/*repo* "tmp-dotnet.log"))
             env {"FAKE_DOTNET_LOG" log "FAKE_PACKAGES" (str "a/A.fsproj=" (resolving "1.0.0"))}]
         (let [result (fs-run env "test" "Tests.slnf")]
           (should= 0 (:status result))
           (should= ["$ dotnet test --filter Category!=Property Tests.slnf"] (:lines result))
           (should= [] (list-calls log)))
         (doseq [language [nil "vbnet"]]
           (let [result (#'support/kevincs (cond-> env language (assoc "LANGUAGE" language)) "test")]
             (should= 0 (:status result))
             (should= [] (list-calls log))))))))
