(ns kevinjava.maven-launcher
  "Run the probe through a compatible Maven POSIX launcher."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kevincore.shell :as shell]))

(def ^:private java-exec #"(?m)^[ \t]*exec[ \t]+")

(def ^:private classworlds-arguments
  ["$MAVEN_OPTS \\"
   "-classpath \"${CLASSWORLDS_JAR}\" \\"
   "\"-Dclassworlds.conf=${MAVEN_HOME}/bin/m2.conf\" \\"
   "\"-Dmaven.home=${MAVEN_HOME}\" \\"
   "\"-Dmaven.multiModuleProjectDirectory=${MAVEN_PROJECTBASEDIR}\" \\"])

(def ^:private optional-java-arguments
  #{"$MAVEN_DEBUG_OPTS \\"
    "\"-Dlibrary.jansi.path=${MAVEN_HOME}/lib/jansi-native\" \\"})

(def ^:private classworlds-main
  #{"${CLASSWORLDS_LAUNCHER} \"$@\""
    "${CLASSWORLDS_LAUNCHER} ${MAVEN_ARGS} \"$@\""})

(defn- classworlds-call? [tail]
  (let [lines (mapv str/trim (str/split-lines (str/trimr tail)))]
    (and (re-matches #"\"\$JAVACMD\"[ \t]+\\" (or (first lines) ""))
         (classworlds-main (peek lines))
         (= classworlds-arguments (remove optional-java-arguments (rest (pop lines)))))))

(defn- shell-literal [value]
  (str "'" (str/replace value "'" "'\"'\"'") "'"))

(defn- instrument [launcher agent]
  (let [source (slurp (str launcher) :encoding "UTF-8")
        [_ interpreter] (re-find #"\A#![ \t]*(/bin/sh|/usr/bin/sh)[ \t]*\n" source)
        exec (re-matcher java-exec source)]
    (when (and interpreter
               (re-find #"(?m)^CLASSWORLDS_JAR=.+$" source)
               (re-find #"(?m)^CLASSWORLDS_LAUNCHER=org\.codehaus\.plexus\.classworlds\.launcher\.Launcher$" source)
               (.find exec))
      (let [start (.end exec)
            tail (subs source start)]
        (when (and (not (.find exec)) (classworlds-call? tail))
          (let [after-java (+ start (count "\"$JAVACMD\""))
                agent-option (shell-literal (str "-javaagent:" agent))]
            {:interpreter interpreter
             :source (str (subs source 0 after-java) " " agent-option (subs source after-java))}))))))

(defn capture-probe [scratch agent args]
  (let [launcher (fs/absolutize (fs/which "mvn"))
        staged (fs/path scratch "probe-mvn")]
    (if-let [{:keys [interpreter source]} (instrument launcher agent)]
      (do
        (spit (str staged) source :encoding "UTF-8")
        ;; Maven uses $0 to resolve symlinks and locate its distribution.
        ;; Pass only the quoted scratch path to sh, keeping $@ and the environment.
        (shell/capture interpreter
                       (into ["-c" (str ". " (shell-literal (str staged))) (str launcher)] args)
                       {:err :string}))
      (throw (ex-info (str "unsupported Maven launcher: " launcher
                           "; put a stock Maven POSIX launcher on PATH") {})))))
