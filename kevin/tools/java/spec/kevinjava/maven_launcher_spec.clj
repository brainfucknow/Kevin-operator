(ns kevinjava.maven-launcher-spec
  (:require [clojure.string :as str]
            [kevinjava.maven-launcher :as launcher]
            [speclj.core :refer :all]))

(defn- source [interpreter extra-exec java-argument main-argument]
  (str/join "\n"
            [(str "#!" interpreter)
             "CLASSWORLDS_JAR=maven/boot/plexus-classworlds.jar"
             "CLASSWORLDS_LAUNCHER=org.codehaus.plexus.classworlds.launcher.Launcher"
             extra-exec
             "exec \"$JAVACMD\" \\"
             "  $MAVEN_OPTS \\"
             "  -classpath \"${CLASSWORLDS_JAR}\" \\"
             java-argument
             "  \"-Dclassworlds.conf=${MAVEN_HOME}/bin/m2.conf\" \\"
             "  \"-Dmaven.home=${MAVEN_HOME}\" \\"
             "  \"-Dmaven.multiModuleProjectDirectory=${MAVEN_PROJECTBASEDIR}\" \\"
             main-argument]))

(describe "Maven probe launcher instrumentation"
  (it "adds a quoted agent option and preserves the launcher's Maven arguments"
    (let [original (source "/usr/bin/sh" "" "  $MAVEN_DEBUG_OPTS \\"
                           "  ${CLASSWORLDS_LAUNCHER} ${MAVEN_ARGS} \"$@\"")
          agent "/scratch/caller's cache/agent.jar"]
      (should= {:interpreter "/usr/bin/sh"
                :source (str/replace original "exec \"$JAVACMD\""
                                     "exec \"$JAVACMD\" '-javaagent:/scratch/caller'\"'\"'s cache/agent.jar'")}
               (#'launcher/instrument original agent))))
  (it "rejects a second launch, a different interpreter or an unfamiliar Java argument"
    (let [main "  ${CLASSWORLDS_LAUNCHER} \"$@\""]
      (doseq [original [(source "/bin/sh" "exec other" "  $MAVEN_DEBUG_OPTS \\" main)
                        (source "/bin/bash" "" "  $MAVEN_DEBUG_OPTS \\" main)
                        (source "/bin/sh" "" "  -Dunrecognized=true \\" main)]]
        (should-be-nil (#'launcher/instrument original "agent.jar"))))))
