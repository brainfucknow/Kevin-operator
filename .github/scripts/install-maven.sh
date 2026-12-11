#!/usr/bin/env bash
# Installs stock Maven from an archive cached in MAVEN_CACHE. Downloads the
# archive from Maven Central only when the cache lacks it, with a growing
# backoff, because Maven Central answers HTTP 429 when it rate-limits the
# runner. Checks the archive's sha512 on every run, cache hit or miss.
# Environment: MAVEN_VERSION, MAVEN_SHA512, MAVEN_CACHE, RUNNER_TEMP,
# GITHUB_PATH.
set -euo pipefail

archive="$MAVEN_CACHE/apache-maven-$MAVEN_VERSION-bin.tar.gz"
url="https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$MAVEN_VERSION/apache-maven-$MAVEN_VERSION-bin.tar.gz"

download() {
  local attempts=6 attempt delay
  for attempt in $(seq 1 "$attempts"); do
    if curl -fsSL -o "$archive.part" "$url"; then
      mv "$archive.part" "$archive"
      return 0
    fi
    if [ "$attempt" -lt "$attempts" ]; then
      delay=$((30 * 2 ** (attempt - 1)))
      echo "Maven download failed on attempt $attempt of $attempts (Maven Central may answer HTTP 429); retrying in ${delay}s" >&2
      sleep "$delay"
    fi
  done
  rm -f "$archive.part"
  echo "Maven download kept failing after $attempts attempts" >&2
  return 1
}

mkdir -p "$MAVEN_CACHE"
if [ -f "$archive" ]; then
  echo "using the cached Maven $MAVEN_VERSION archive"
else
  echo "Maven $MAVEN_VERSION archive not cached; downloading it from Maven Central"
  download
fi
echo "$MAVEN_SHA512  $archive" | sha512sum --check
tar -xzf "$archive" -C "$RUNNER_TEMP"
echo "$RUNNER_TEMP/apache-maven-$MAVEN_VERSION/bin" >> "$GITHUB_PATH"
