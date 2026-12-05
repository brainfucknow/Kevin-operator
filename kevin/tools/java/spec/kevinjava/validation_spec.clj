(ns kevinjava.validation-spec
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [speclj.core :refer :all]
            [kevincore.shell :as shell]
            [kevinjava.maven-bundle :as maven-bundle]
            [kevinjava.maven-launcher :as maven-launcher]
            [kevinjava.runner :as runner]))

(defn- log-argument [args]
  (second (drop-while #(not= "-l" %) args)))

(defn- capture-with
  ([maven-result] (capture-with maven-result "openjdk 21.0.1"))
  ([{:keys [log] :as maven-result} java-version]
   (fn [command args & _]
     (if (= "mvn" command)
       (do
         (when log (spit (log-argument args) log))
         (dissoc maven-result :log))
       {:exit 0 :out java-version}))))

(defn- model-result [frame]
  {:exit 0 :log (str "15 [main] [INFO] Building\nkevin-maven-modules-v1=" frame "\n")})

(def ^:private single-module (model-result "0"))

(describe "Java project validation"
  (around [example]
    (with-redefs [maven-bundle/stage! (constantly "probe-agent.jar")
                  maven-launcher/capture-probe (fn [_ _ args] (shell/capture "mvn" args {:err :string}))]
      (example)))
  (with project (str (fs/create-temp-dir {:dir (fs/create-dirs "tmp") :prefix "validation-spec"})))
  (after (fs/delete-tree @project))
  (it "rejects a missing POM before launching processes"
    (binding [shell/*dir* @project]
      (should-throw Exception "no pom.xml in the current directory" (runner/validate-project))))
  (it "prepares single modules when Maven reports no effective modules"
    (binding [shell/*dir* @project]
      (doseq [pom ["<project><!-- <modules><module>child</module></modules> --></project>"
                   "<project><profiles><profile><id>reactor</id><modules><module>child</module></modules></profile></profiles></project>"]]
        (shell/write-file "pom.xml" pom)
        (let [events (atom [])
              capture (capture-with single-module)]
          (with-redefs [shell/available? (constantly true)
                        runner/cache (constantly "/cache")
                        runner/install-runtime (constantly nil)
                        runner/classpath (constantly "classes")
                        shell/capture (fn [command args & options]
                                        (when (= "mvn" command)
                                          (swap! events conj [:probe args]))
                                        (apply capture command args options))
                        shell/run (fn [command args]
                                    (swap! events conj [command args])
                                    0)]
            (should= 0 (runner/tests "test"))
            (should= [:probe "mvn" "java"] (mapv first @events))
            (let [[probe prepare] (map (comp set second) @events)
                  shared-properties ["-Dmaven.repo.local=/cache/m2" "-DskipTests=true" "-DskipITs=true"
                                     "-Dmdep.includeScope=test"
                                     "-Dmdep.outputFile=target/kevin-java/classpath.txt"]]
              (should (every? probe ["-N" maven-bundle/goal]))
              (should-not (some prepare ["-l" "-X"]))
              (should (prepare "test-compile"))
              (should (every? probe shared-properties))
              (should (every? prepare shared-properties))))))))
  (it "refuses effective modules even when the local POM has no modules"
    (binding [shell/*dir* @project]
      (shell/write-file "pom.xml" "<project/>")
      (let [model (model-result "2:Y2hpbGQ=:b3RoZXI=")]
        (with-redefs [shell/available? (constantly true)
                      shell/capture (capture-with model)
                      shell/run (fn [& _] (throw (ex-info "unexpected preparation or runner" {})))]
          (should-throw Exception "a Maven reactor root is unsupported; run in one module"
                        (runner/tests "test"))))))
  (it "refuses a reactor activated by the absence of a probe-only property"
    (binding [shell/*dir* @project]
      (shell/write-file "pom.xml"
                        (str "<project><profiles><profile><id>reactor</id>"
                             "<activation><property><name>!expression</name></property></activation>"
                             "<modules><module>child</module></modules></profile></profiles></project>"))
      (let [build-properties #{"-Dmaven.repo.local=/cache/m2" "-DskipTests=true" "-DskipITs=true"
                               "-Dmdep.includeScope=test" "-Dmdep.outputFile=target/kevin-java/classpath.txt"}]
        (with-redefs [runner/cache (constantly "/cache")
                      shell/available? (constantly true)
                      shell/capture
                      (fn [command args & _]
                        (let [properties (set (filter #(str/starts-with? % "-D") args))
                              modules (if (= build-properties properties) "1:Y2hpbGQ=" "0")]
                          ((capture-with (model-result modules)) command args)))
                      shell/run (fn [& _] (throw (ex-info "unexpected preparation or runner" {})))]
          (should-throw Exception "a Maven reactor root is unsupported; run in one module"
                        (runner/tests "test"))))))
  (it "validates a quiet single module without using the configured build log"
    (binding [shell/*dir* @project]
      (shell/write-file "pom.xml" "<project/>")
      (shell/write-file ".mvn/maven.config" "--log-file=maven-build.log\n--quiet\n")
      (shell/write-file "maven-build.log" "previous build")
      (let [probe-log (atom nil)]
        (with-redefs [shell/available? (constantly true)
                      shell/capture
                      (fn [command args & _]
                        (if (= "mvn" command)
                          (do
                            (reset! probe-log (log-argument args))
                            (when @probe-log
                              (spit @probe-log (:log single-module)))
                            {:exit 0 :out ""})
                          {:exit 0 :out "openjdk 21.0.1"}))]
          (should-not-throw (runner/validate-project))
          (should= "previous build" (slurp (shell/in-dir "maven-build.log")))
          (should-not (fs/exists? (fs/parent @probe-log)))))))
  (it "fails closed with the available cause when Maven cannot supply a list"
    (binding [shell/*dir* @project]
      (shell/write-file "pom.xml" "<project/>")
      (doseq [[response cause] [[{:exit 1 :log "[ERROR] Non-readable POM"} "Non-readable POM"]
                                [{:exit 0 :log "[ERROR] Non-readable POM"} "Non-readable POM"]
                                [{:exit 1 :err "Error: Maven could not start"} "Maven could not start"]
                                [{:exit 1 :log "15 [main] [ERROR] Non-readable POM"} "Non-readable POM"]
                                [{:exit 1 :err "The JAVA_HOME environment variable is not defined correctly"}
                                 "JAVA_HOME environment variable is not defined correctly"]
                                [(assoc single-module :exit 1) "Maven exit 1"]
                                [{:exit 0 :err "kevin-maven-modules-v1=0"} "missing or invalid module list"]
                                [(model-result "1") "missing or invalid module list"]
                                [(model-result "0:\nresult") "missing or invalid module list"]
                                [{:exit 0 :out ""} "empty output"]]]
        (with-redefs [shell/available? (constantly true)
                      shell/capture (capture-with response)
                      shell/run (fn [& _] (throw (ex-info "unexpected preparation or runner" {})))]
          (should-throw Exception (re-pattern (str "(?s)Maven module check failed.*"
                                                    (java.util.regex.Pattern/quote cause)))
                        (runner/tests "test"))))))
  (it "keeps debug output private and removes the probe log on Maven failure"
    (binding [shell/*dir* @project]
      (shell/write-file "pom.xml" "<project/>")
      (let [probe-log (atom nil)]
        (with-redefs [shell/available? (constantly true)
                      shell/capture
                      (fn [command args & _]
                        (if (= "mvn" command)
                          (do
                            (reset! probe-log (log-argument args))
                            (spit @probe-log "[DEBUG] environment=private\n[ERROR] Non-readable POM\n")
                            {:exit 1 :err "Picked up JAVA_TOOL_OPTIONS: -Dprivate=value"})
                          {:exit 0 :out "openjdk 21.0.1"}))]
          (should-throw Exception #"Maven module check failed \(Maven exit 1\): \[ERROR\] Non-readable POM$"
                        (runner/validate-project))
          (should-not (fs/exists? (fs/parent @probe-log)))))))
  (it "names missing prerequisites and rejects old Java runtimes"
    (binding [shell/*dir* @project]
      (shell/write-file "pom.xml" "<project/>")
      (with-redefs [shell/available? #(not= "mvn" %)]
        (should-throw Exception "no Maven executable on PATH" (runner/validate-project)))
      (with-redefs [shell/available? (constantly false)]
        (should-throw Exception "no java executable on PATH" (runner/validate-project)))
      (with-redefs [shell/available? (constantly true)
                    shell/capture (constantly {:exit 0 :out "java version \"1.8.0\""})]
        (should-throw Exception "Java older than 17 or unrecognized Java version"
                      (runner/validate-project)))))
  (it "accepts supported version output and its stdout fallback"
    (binding [shell/*dir* @project]
      (shell/write-file "pom.xml" "<project/>")
      (with-redefs [shell/available? (constantly true)
                    shell/capture (capture-with single-module "openjdk version \"17.0.1\"")]
        (should-not-throw (runner/validate-project)))
      (with-redefs [shell/available? (constantly true)
                    shell/capture (fn [command args & options]
                                    (case command
                                      "mvn" (apply (capture-with single-module) command args options)
                                      "java" {:exit 0 :out (if (= ["--version"] args) "openjdk 21.0.1" "")}))]
        (should-not-throw (runner/validate-project))))))
