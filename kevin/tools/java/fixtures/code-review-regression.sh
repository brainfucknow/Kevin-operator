#!/usr/bin/env bash
# Run with Maven and Babashka on PATH. An optional seed is copied into scratch.
set -euo pipefail

root="$(cd "$(dirname "$0")/../../../.." && pwd)"
scratch="$(mktemp -d)"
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
}

project artifact '<packaging>pom</packaging><modules><module>missing</module></modules>'
printf '%s\n' -Dartifact=org.junit.jupiter:junit-jupiter:5.10.2 >> "$scratch/artifact/.mvn/maven.config"
check artifact 2 'a Maven reactor root is unsupported; run in one module'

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

test "$failures" -eq 0
