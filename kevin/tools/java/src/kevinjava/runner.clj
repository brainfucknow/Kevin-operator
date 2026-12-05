(ns kevinjava.runner
  "Maven preparation and dedicated JUnit Platform / JaCoCo processes."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kevincore.shell :as shell]
            [kevinjava.maven-bundle :as maven-bundle]
            [kevinjava.maven-model :as maven-model]
            [kevinjava.policy :as policy]))

(def coverage-xml "target/site/jacoco/jacoco.xml")
(def coverage-exec "target/jacoco.exec")
(def dependency-plugin "org.apache.maven.plugins:maven-dependency-plugin:3.8.1")
(def ^:private preparation-properties
  ["-Dmdep.includeScope=test" "-Dmdep.outputFile=target/kevin-java/classpath.txt"])
(def console-jar "junit-platform-console-standalone-1.10.2.jar")
(def agent-jar "org.jacoco.agent-0.8.12-runtime.jar")
(def jacoco-jar "org.jacoco.cli-0.8.12-nodeps.jar")

(defn cache []
  (or (System/getenv "KEVINJAVA_CACHE")
      (str (fs/absolutize (shell/in-dir ".kevin/java")))))

(defn- require-command [command]
  (when-not (shell/available? command)
    (throw (ex-info (str "no " (if (= "mvn" command) "Maven" command) " executable on PATH") {}))))

(defn- repository [] (str (fs/path (cache) "m2")))

(defn- maven-args [args]
  (into ["-B" "-q" (str "-Dmaven.repo.local=" (repository))
         "-DskipTests=true" "-DskipITs=true"] args))

(defn- maven-output [text]
  (-> (or text "") (str/replace #"\u001b\[[0-9;]*m" "") str/trim))

(defn- shell-literal [value]
  (str "'" (str/replace value "'" "'\"'\"'") "'"))

(defn- stage-java-home! [scratch agent original-home]
  (let [bin (fs/create-dirs (fs/path scratch "bin"))
        shim (fs/path bin "java")]
    ;; Maven uses the temporary JAVA_HOME to find the shim. The real JVM
    ;; inherits the caller's JAVA_HOME and JVM options before Maven reads them.
    (spit (str shim)
          (str "#!/bin/sh\n"
               (if (some? original-home)
                 (str "export JAVA_HOME=" (shell-literal original-home) "\n")
                 "unset JAVA_HOME\n")
               "java=java\n"
               "if [ -n \"$JAVA_HOME\" ]; then java=\"$JAVA_HOME/bin/java\"; fi\n"
               "exec \"$java\" " (shell-literal (str "-javaagent:" agent)) " \"$@\"\n"))
    (fs/set-posix-file-permissions shim "rwx------")
    (str scratch)))

(defn- probe-modules []
  (try
    (fs/with-temp-dir [scratch {:prefix "kevin-maven-"}]
      (let [log (str (fs/path scratch "probe.log"))
            agent (maven-bundle/stage! scratch)
            args (maven-args (into ["-N" "-l" log maven-bundle/goal] preparation-properties))
            caller-env (into {} (System/getenv))
            java-home (stage-java-home! scratch agent (get caller-env "JAVA_HOME"))
            env (assoc caller-env "JAVA_HOME" java-home)
            result (shell/capture "mvn" args {:err :string :env env})]
        (assoc result :log (when (fs/exists? log) (slurp log)))))
    (catch Exception e
      (throw (ex-info (str "Maven module check failed: " (ex-message e)) {} e)))))

(defn- maven-errors [output]
  (re-seq #"(?im)^(?:[^\[\r\n]*\h)?(?:\[(?!(?:TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\])[^\]\r\n]+\]\h+)?\[(?:ERROR|FATAL)\].*|^(?:error|fatal):.*"
          (maven-output output)))

(defn- check-modules []
  (let [{:keys [exit out err log]} (probe-modules)
        output (str/join "\n" [log out])
        modules (when (zero? exit) (maven-model/effective-modules output))]
    (when (nil? modules)
      (let [reason (if (zero? exit) "unusable Maven output" (str "Maven exit " exit))
            details (distinct (mapcat maven-errors [log out err]))]
        (throw (ex-info (str "Maven module check failed (" reason "): "
                             (cond
                               (seq details) (str/join "\n" details)
                               (and (not (zero? exit)) (not (str/blank? err))) (maven-output err)
                               (str/blank? (str output err)) "empty output"
                               :else "missing or invalid module list")) {}))))
    (when (seq modules)
      (throw (ex-info "a Maven reactor root is unsupported; run in one module" {})))))

(defn- validate-java []
  (let [{:keys [exit out]} (shell/capture "java" ["-version"])]
    ;; java -version writes stderr on common JDKs; use --version for stdout.
    (when-not (and (zero? exit) (policy/supported-java? out))
      (let [{:keys [exit out]} (shell/capture "java" ["--version"])]
        (when-not (and (zero? exit) (policy/supported-java? out))
          (throw (ex-info "Java older than 17 or unrecognized Java version" {})))))))

(defn validate-project []
  (when-not (shell/exists? "pom.xml")
    (throw (ex-info "no pom.xml in the current directory" {})))
  (doseq [command ["java" "mvn"]] (require-command command))
  (validate-java)
  (check-modules))

(defn maven [args]
  (shell/run "mvn" (maven-args args)))

(defn- jar-path [jar] (str (fs/path (cache) "lib" jar)))

(defn install-runtime []
  (doseq [[artifact filename] [["org.junit.platform:junit-platform-console-standalone:1.10.2" console-jar]
                               ["org.jacoco:org.jacoco.agent:0.8.12:jar:runtime" agent-jar]
                               ["org.jacoco:org.jacoco.cli:0.8.12:jar:nodeps" jacoco-jar]]]
    (when-not (fs/exists? (jar-path filename))
      (when-not (zero? (maven [(str dependency-plugin ":copy") (str "-Dartifact=" artifact)
                              (str "-DoutputDirectory=" (cache) "/lib")]))
        (throw (ex-info (str "cannot install " artifact) {}))))))

(defn prepare []
  (maven (into ["test-compile" (str dependency-plugin ":build-classpath")]
               preparation-properties)))

(defn classpath []
  (str/join fs/path-separator
            (remove str/blank? ["target/classes" "target/test-classes"
                                (str/trim (slurp (shell/in-dir "target/kevin-java/classpath.txt")))])))

(defn- junit [command agent?]
  (let [args (concat (when agent? [(str "-javaagent:" (jar-path agent-jar) "=destfile=" coverage-exec ",append=false")])
                     ["-jar" (jar-path console-jar) "execute" "--class-path" (classpath)
                      "--scan-class-path=target/test-classes" "--fail-if-no-tests" "--disable-banner" "--details=summary"]
                     (policy/tag-args command))]
    (if (zero? (shell/run "java" (vec args))) 0 1)))

(defn tests [command]
  (validate-project)
  (if (zero? (prepare))
    (do (install-runtime) (junit command false))
    1))

(defn cover-project
  "Collects coverage after the caller validates the project."
  []
  (doseq [path [coverage-xml coverage-exec]] (fs/delete-if-exists (shell/in-dir path)))
  (if-not (zero? (prepare))
    1
    (do
      (install-runtime)
      (if-not (zero? (junit "coverage" true))
        1
        (do
          (fs/create-dirs (fs/parent (shell/in-dir coverage-xml)))
          (when-not (zero? (shell/run "java" ["-jar" (jar-path jacoco-jar) "report" coverage-exec
                                              "--classfiles" "target/classes" "--sourcefiles" "src/main/java"
                                              "--xml" coverage-xml]))
            (throw (ex-info "JaCoCo report generation failed" {})))
          (when-not (shell/exists? coverage-xml)
            (throw (ex-info "missing new coverage report after dedicated runner" {})))
          (println (str "coverage written to " coverage-xml))
          0)))))

(defn coverage []
  (validate-project)
  (cover-project))
