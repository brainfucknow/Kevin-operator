(ns kevinjava.validation-spec
  (:require [babashka.fs :as fs]
            [speclj.core :refer :all]
            [kevincore.shell :as shell]
            [kevinjava.runner :as runner]))

(defn- capture-with
  ([maven-result] (capture-with maven-result "openjdk 21.0.1"))
  ([maven-result java-version]
   (fn [command & _]
     (if (= "mvn" command)
       maven-result
       {:exit 0 :out java-version}))))

(describe "Java project validation"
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
              capture (capture-with {:exit 0 :out "\n<modules/>\n"})]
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
              (should (every? probe ["-N" "-Dexpression=project.modules" "-DforceStdout"]))
              (should (prepare "test-compile"))
              (should (every? probe shared-properties))
              (should (every? prepare shared-properties))))))))
  (it "refuses effective modules even when the local POM has no modules"
    (binding [shell/*dir* @project]
      (shell/write-file "pom.xml" "<project/>")
      (with-redefs [shell/available? (constantly true)
                    shell/capture (capture-with {:exit 0 :out "<strings>\n  <string>child</string>\n  <string>other</string>\n</strings>"})
                    shell/run (fn [& _] (throw (ex-info "unexpected preparation or runner" {})))]
        (should-throw Exception "a Maven reactor root is unsupported; run in one module"
                      (runner/tests "test")))))
  (it "fails closed with the available cause when Maven cannot supply a list"
    (binding [shell/*dir* @project]
      (shell/write-file "pom.xml" "<project/>")
      (doseq [[response cause] [[{:exit 1 :out "<modules/>\n[ERROR] Non-readable POM"} "Non-readable POM"]
                                [{:exit 1 :out "<modules/>" :err "Maven could not start"} "Maven could not start"]
                                [{:exit 0 :out "<modules/>trailing text"} "trailing text"]
                                [{:exit 0 :out "<strings><unexpected/></strings>"} "<unexpected/>"]
                                [{:exit 0 :out ""} "empty output"]]]
        (with-redefs [shell/available? (constantly true)
                      shell/capture (capture-with response)
                      shell/run (fn [& _] (throw (ex-info "unexpected preparation or runner" {})))]
          (should-throw Exception (re-pattern (str "(?s)Maven module check failed.*"
                                                    (java.util.regex.Pattern/quote cause)))
                        (runner/tests "test"))))))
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
                    shell/capture (capture-with {:exit 0 :out "<modules/>"} "openjdk version \"17.0.1\"")]
        (should-not-throw (runner/validate-project)))
      (with-redefs [shell/available? (constantly true)
                    shell/capture (fn [command args & _]
                                    {:exit 0 :out (cond
                                                    (= "mvn" command) "<modules/>"
                                                    (= ["--version"] args) "openjdk 21.0.1"
                                                    :else "")})]
        (should-not-throw (runner/validate-project))))))
