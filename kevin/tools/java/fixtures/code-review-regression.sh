#!/usr/bin/env bash
# Run with Maven and Babashka on PATH. An optional seed is copied into scratch.
set -euo pipefail

root="$(cd "$(dirname "$0")/../../../.." && pwd)"
mkdir -p "$root/tmp"
scratch="$(mktemp -d "$root/tmp/maven-module-regression.XXXXXX")"
trap 'rm -rf "$scratch"' EXIT
export KEVINJAVA_CACHE="$scratch/cache with spaces"
mkdir -p "$KEVINJAVA_CACHE/m2"
if [ "$#" -gt 0 ]; then
  cp -R "$1/." "$KEVINJAVA_CACHE/m2/"
fi

project() {
  local name=$1 model=${2:-}
  mkdir -p "$scratch/$name/.mvn"
  cat > "$scratch/$name/pom.xml" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>kevin.fixture</groupId><artifactId>$name</artifactId><version>1</version>
  $model
</project>
POM
  printf '%s\n' -o > "$scratch/$name/.mvn/maven.config"
}

failures=0
check() {
  local name=$1 expected=$2 diagnostic=$3 code=0
  local output="$scratch/$name.log"
  (cd "$scratch/$name" && "$root/kevin/bin/kevin-java" test) > "$output" 2>&1 || code=$?
  if [ "$code" != "$expected" ] || ! grep -qE "$diagnostic" "$output"; then
    printf '%s: expected exit %s and %s, got exit %s\n' "$name" "$expected" "$diagnostic" "$code" >&2
    cat "$output" >&2
    failures=$((failures + 1))
  fi
  if [ "$expected" = 2 ] && grep -qE '^\$ .* (test-compile|execute --class-path)' "$output"; then
    printf '%s: preparation or JUnit ran after a reactor result\n' "$name" >&2
    failures=$((failures + 1))
  fi
}

reactor='<packaging>pom</packaging><modules><module>missing</module></modules>'
project artifact "$reactor"
printf '%s\n' -Dartifact=org.junit.jupiter:junit-jupiter:5.10.2 >> "$scratch/artifact/.mvn/maven.config"
check artifact 2 'a Maven reactor root is unsupported; run in one module'

# Nonrecursive module detection must classify the root before child selection.
for name in selected-child selected-missing-child; do
  project "$name" "${reactor//missing/child}"
  printf '%s\n' --projects=child >> "$scratch/$name/.mvn/maven.config"
done
mkdir "$scratch/selected-child/child"
cat > "$scratch/selected-child/child/pom.xml" <<'POM'
<project><modelVersion>4.0.0</modelVersion>
<groupId>kevin.fixture</groupId><artifactId>child</artifactId><version>1</version>
</project>
POM
check selected-child 2 'a Maven reactor root is unsupported; run in one module'
check selected-missing-child 2 'a Maven reactor root is unsupported; run in one module'

if mvn --version | grep -q 'Apache Maven 3\.9\.'; then
  project inherited-log '<packaging>pom</packaging><profiles><profile><id>reactor</id>
    <modules><module>missing</module></modules></profile></profiles>'
  printf '%s\n' --log-file=config.log >> "$scratch/inherited-log/.mvn/maven.config"
  printf '%s\n' 'existing caller log' > "$scratch/inherited-log/caller.log"
  printf '%s\n' 'existing config log' > "$scratch/inherited-log/config.log"
  MAVEN_ARGS='--offline --log-file=caller.log -Preactor' \
    check inherited-log 2 'a Maven reactor root is unsupported; run in one module'
  for log in caller config; do
    if [ "$(cat "$scratch/inherited-log/$log.log")" != "existing $log log" ]; then
      printf 'inherited-log: %s.log changed during the probe\n' "$log" >&2
      failures=$((failures + 1))
    fi
  done

  for layout in default custom; do
    split_cache="$scratch/split cache $layout"
    project "split-$layout" "$reactor"
    if [ "$layout" = default ]; then
      installed=installed
      printf '%s\n' -Daether.enhancedLocalRepository.split=true \
        >> "$scratch/split-$layout/.mvn/maven.config"
      KEVINJAVA_CACHE="$split_cache" \
        check "split-$layout" 2 'a Maven reactor root is unsupported; run in one module'
    else
      installed=local-builds/releases
      printf '%s\n' -Daether.enhancedLocalRepository.splitLocal=true \
        >> "$scratch/split-$layout/.mvn/maven.config"
      KEVINJAVA_CACHE="$split_cache" \
        MAVEN_ARGS='-Daether.enhancedLocalRepository.split=true -Daether.enhancedLocalRepository.localPrefix=local-builds' \
        check "split-$layout" 2 'a Maven reactor root is unsupported; run in one module'
    fi
    if [ ! -f "$split_cache/m2/$installed/org/codehaus/plexus/plexus-utils/4.0.1/plexus-utils-4.0.1.jar" ] ||
       [ -e "$split_cache/m2/org" ]; then
      printf 'split-%s: artifacts did not land under %s\n' "$layout" "$installed" >&2
      failures=$((failures + 1))
    fi
  done
fi

# Maven must load the caller's extension and retain its exact profile-visible value.
maven_home="$(mvn --version | sed -n 's/^Maven home: //p')"
caller="$scratch/caller extension"
mkdir -p "$caller/classes/META-INF/plexus"
cat > "$caller/CallerExtension.java" <<'JAVA'
package fixture;

import org.apache.maven.AbstractMavenLifecycleParticipant;
import org.apache.maven.execution.MavenSession;

public final class CallerExtension extends AbstractMavenLifecycleParticipant {
    @Override
    public void afterSessionStart(MavenSession session) {
        String path = session.getUserProperties().getProperty("maven.ext.class.path");
        String config = session.getSystemProperties().getProperty("classworlds.conf");
        boolean callerPath = "./caller.jar".equals(path)
                || (path != null && path.endsWith("/caller extension/caller.jar"));
        if (callerPath && config != null && config.endsWith("/bin/m2.conf")) {
            session.getUserProperties().setProperty("fixture.extension.enabled", "true");
        }
    }
}
JAVA
cat > "$caller/classes/META-INF/plexus/components.xml" <<'XML'
<component-set><components><component>
  <role>org.apache.maven.AbstractMavenLifecycleParticipant</role>
  <role-hint>fixture-caller</role-hint>
  <implementation>fixture.CallerExtension</implementation>
</component></components></component-set>
XML
javac -cp "$maven_home/lib/*" -d "$caller/classes" "$caller/CallerExtension.java"
jar cf "$caller/caller.jar" -C "$caller/classes" .
project caller-extension '<packaging>pom</packaging><profiles><profile><id>caller-extension</id>
  <activation><property><name>fixture.extension.enabled</name></property></activation>
  <modules><module>missing</module></modules></profile></profiles>'
project exposed-extension-path '<packaging>pom</packaging><profiles><profile><id>unspecified-extension</id>
  <activation><property><name>!maven.ext.class.path</name></property></activation>
  <modules><module>missing</module></modules></profile></profiles>'
maven_config="$scratch/caller-extension/.mvn/maven.config"
if mvn --version | grep -q 'Apache Maven 3\.9\.'; then
  printf '%s\n' "-Dmaven.ext.class.path=$caller/caller.jar" >> "$maven_config"
else
  # Maven 3.6.3 tokenizes Maven config on whitespace. Use a relative path
  # without spaces there, while exercising the same caller extension.
  cp "$caller/caller.jar" "$scratch/caller-extension/caller.jar"
  printf '%s\n' -Dmaven.ext.class.path=./caller.jar >> "$maven_config"
fi
check caller-extension 2 'a Maven reactor root is unsupported; run in one module'
check exposed-extension-path 2 'a Maven reactor root is unsupported; run in one module'

# Maven exposes the Java launcher's environment as model properties.
project absent-probe-env '<packaging>pom</packaging><profiles><profile><id>env-absent</id>
  <activation><property><name>!env.JDK_JAVA_OPTIONS</name></property></activation>
  <modules><module>missing</module></modules></profile></profiles>'
(
  unset JDK_JAVA_OPTIONS
  check absent-probe-env 2 'a Maven reactor root is unsupported; run in one module'
  test "$failures" -eq 0
) || failures=$((failures + 1))

project inherited-probe-env '<packaging>pom</packaging><profiles><profile><id>env-inherited</id>
  <activation><property><name>env.JDK_JAVA_OPTIONS</name><value>-Dfixture.original=true</value></property></activation>
  <modules><module>missing</module></modules></profile></profiles>'
JDK_JAVA_OPTIONS=-Dfixture.original=true \
  check inherited-probe-env 2 'a Maven reactor root is unsupported; run in one module'

project overridden-probe-env '<packaging>pom</packaging><profiles><profile><id>env-overridden</id>
  <activation><property><name>env.JDK_JAVA_OPTIONS</name><value>maven-override</value></property></activation>
  <modules><module>missing</module></modules></profile></profiles>'
printf '%s\n' -Denv.JDK_JAVA_OPTIONS=maven-override >> "$scratch/overridden-probe-env/.mvn/maven.config"
JDK_JAVA_OPTIONS=-Dfixture.original=true \
  check overridden-probe-env 2 'a Maven reactor root is unsupported; run in one module'

# Maven 3.9 interpolates CLI properties before loading core extensions.
if mvn --version | grep -q 'Apache Maven 3\.9\.'; then
  project interpolated-reactor '<packaging>pom</packaging><profiles><profile><id>reactor</id>
    <activation><property><name>fixture.jvm.options</name><value>-Dfixture.original=true</value></property></activation>
    <modules><module>missing</module></modules></profile></profiles>'
  project interpolated-single '<profiles><profile><id>reactor</id>
    <activation><property><name>fixture.jvm.options</name><value>!-Dfixture.original=true</value></property></activation>
    <modules><module>missing</module></modules></profile></profiles>'
  for name in interpolated-reactor interpolated-single; do
    printf '%s\n' '-Dfixture.jvm.options=${env.JDK_JAVA_OPTIONS}' >> "$scratch/$name/.mvn/maven.config"
  done
  JDK_JAVA_OPTIONS=-Dfixture.original=true \
    check interpolated-reactor 2 'a Maven reactor root is unsupported; run in one module'
  # There are no tests. The legitimate single-module run must reach preparation.
  JDK_JAVA_OPTIONS=-Dfixture.original=true check interpolated-single 1 '^\$ .* test-compile '
fi

# The shim must use the caller's JDK and restore the original JAVA_HOME.
caller_java="$(command -v java)"
caller_home="$scratch/Caller's JDK"
mkdir -p "$caller_home/bin"
cat > "$caller_home/bin/java" <<'SH'
#!/bin/sh
[ "$JAVA_HOME" = "$FIXTURE_JAVA_HOME" ] || exit 1
exec "$FIXTURE_JAVA" -Dfixture.java.home=true "$@"
SH
chmod +x "$caller_home/bin/java"
project set-java-home '<packaging>pom</packaging><profiles><profile><id>java-from-home</id>
  <activation><property><name>fixture.java.home</name></property></activation>
  <modules><module>missing</module></modules></profile></profiles>'
FIXTURE_JAVA="$caller_java" FIXTURE_JAVA_HOME="$caller_home" JAVA_HOME="$caller_home" \
  check set-java-home 2 'a Maven reactor root is unsupported; run in one module'

project unset-java-home '<packaging>pom</packaging><profiles><profile><id>java-from-path</id>
  <activation><property><name>!env.JAVA_HOME</name></property></activation>
  <modules><module>missing</module></modules></profile></profiles>'
(
  unset JAVA_HOME
  check unset-java-home 2 'a Maven reactor root is unsupported; run in one module'
  test "$failures" -eq 0
) || failures=$((failures + 1))

# Maven startup files can select Java even when the caller has no JAVA_HOME.
mkdir -p "$scratch/mavenrc-home"
printf '%s\n' 'export JAVA_HOME="$FIXTURE_RC_JAVA_HOME"' > "$scratch/mavenrc-home/.mavenrc"
export FIXTURE_RC_JAVA_HOME
FIXTURE_RC_JAVA_HOME="$(java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.home = //p')"
project mavenrc-cold "$reactor"
(
  unset JAVA_HOME MAVEN_SKIP_RC
  failed_before=$failures
  HOME="$scratch/mavenrc-home" KEVINJAVA_CACHE="$scratch/mavenrc-cold-cache" \
    check mavenrc-cold 2 'a Maven reactor root is unsupported; run in one module'
  test "$failures" -eq "$failed_before"
) || failures=$((failures + 1))

if mvn --version | grep -q 'Apache Maven 3\.9\.'; then
  project mavenrc-warm "$reactor"
  printf '%s\n' 'existing caller log' > "$scratch/mavenrc-warm/caller.log"
  (
    unset JAVA_HOME MAVEN_SKIP_RC
    failed_before=$failures
    HOME="$scratch/mavenrc-home" MAVEN_ARGS='--offline --log-file=caller.log' \
      check mavenrc-warm 2 'a Maven reactor root is unsupported; run in one module'
    test "$failures" -eq "$failed_before"
  ) || failures=$((failures + 1))
  if [ "$(cat "$scratch/mavenrc-warm/caller.log")" != 'existing caller log' ]; then
    echo 'mavenrc-warm: caller.log changed during the probe' >&2
    failures=$((failures + 1))
  fi
fi

# Reject unrecognized launchers before running any of their code.
project unknown-launcher "$reactor"
mkdir "$scratch/unknown-bin"
cat > "$scratch/unknown-bin/mvn" <<'SH'
#!/bin/sh
echo unexpected > caller.log
exit 1
SH
chmod +x "$scratch/unknown-bin/mvn"
printf '%s\n' 'existing caller log' > "$scratch/unknown-launcher/caller.log"
PATH="$scratch/unknown-bin:$PATH" check unknown-launcher 2 'unsupported Maven launcher'
test "$(cat "$scratch/unknown-launcher/caller.log")" = 'existing caller log'

project output
printf '%s\n' -Doutput=target/application-report.xml >> "$scratch/output/.mvn/maven.config"
# There are no tests. The wrapper must reach preparation without writing a report.
check output 1 '^\$ .* test-compile '
if [ -e "$scratch/output/target/application-report.xml" ]; then
  echo 'output: probe wrote the application report' >&2
  failures=$((failures + 1))
fi

project logger
printf '%s\n' -Dorg.slf4j.simpleLogger.showDateTime=true -Dorg.slf4j.simpleLogger.showThreadName=true \
  > "$scratch/logger/.mvn/jvm.config"
check logger 1 '^\$ .* test-compile '

# The same verified dependency may already be tracked under a former mirror.
tracking="$KEVINJAVA_CACHE/m2/org/codehaus/plexus/plexus-utils/4.0.1/_remote.repositories"
mkdir -p "$(dirname "$tracking")"
printf '%s\n' '# original repository entries' 'plexus-utils-4.0.1.jar>old-mirror=' \
  'plexus-utils-4.0.1.pom>old-mirror=' > "$tracking"
project mirror '<packaging>pom</packaging><profiles><profile><id>settings-reactor</id>
    <modules><module>missing</module></modules></profile></profiles>'
cat > "$scratch/mirror/settings.xml" <<'XML'
<settings>
  <mirrors><mirror><id>current-mirror</id><mirrorOf>*</mirrorOf>
    <url>file:///unavailable-maven-mirror</url></mirror></mirrors>
  <activeProfiles><activeProfile>settings-reactor</activeProfile></activeProfiles>
</settings>
XML
printf '%s\n' --settings=settings.xml >> "$scratch/mirror/.mvn/maven.config"
check mirror 2 'a Maven reactor root is unsupported; run in one module'
for entry in 'plexus-utils-4.0.1.jar' 'plexus-utils-4.0.1.pom'; do
  for repository in old-mirror ''; do
    if ! grep -Fxq "$entry>$repository=" "$tracking"; then
      printf 'missing repository registration %s>%s=\n' "$entry" "$repository" >&2
      failures=$((failures + 1))
    fi
  done
done

# Separate projects can seed one empty repository at the same time.
export KEVINJAVA_CACHE="$scratch/concurrent cache"
project concurrent-a "$reactor"
project concurrent-b "$reactor"
(check concurrent-a 2 'a Maven reactor root is unsupported'; test "$failures" -eq 0) &
first=$!
(check concurrent-b 2 'a Maven reactor root is unsupported'; test "$failures" -eq 0) &
second=$!
wait "$first"
wait "$second"
# A later invocation restores a missing file in a partially populated cache.
artifact_jar="$KEVINJAVA_CACHE/m2/io/github/brainfucknow/kevin-maven-modules/1.0.0/kevin-maven-modules-1.0.0.jar"
rm "$artifact_jar"
check concurrent-a 2 'a Maven reactor root is unsupported'
test -f "$artifact_jar"
printf '%s\n' 'existing artifact' > "$artifact_jar"
check concurrent-a 2 'Maven cache artifact differs from the release bundle'
test "$(cat "$artifact_jar")" = 'existing artifact'
rm "$artifact_jar"
check concurrent-a 2 'a Maven reactor root is unsupported'

test "$failures" -eq 0
