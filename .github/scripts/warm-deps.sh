#!/usr/bin/env bash
# Downloads every Maven and git dependency a CI job needs, so the dependency
# cache the job saves holds all of them. Arguments: the tools the job installs
# later with `kevin tool ensure`. Retries with a growing backoff, because
# Maven Central answers HTTP 429 when it rate-limits the runner.
set -euo pipefail

warm() {
  local config
  for config in kevin/tools/*/bb.edn test/acceptance/bb.edn; do
    bb --config "$config" -e nil || return 1
  done
  local tool
  for tool in "$@"; do
    kevin/bin/kevin tool ensure "$tool" || return 1
  done
  local clones
  clones="$(dirname "$(kevin/bin/kevin tool bin)")/tools"
  shopt -s nullglob
  for config in "$clones"/*/bb.edn; do
    bb --config "$config" -e nil || return 1
  done
}

attempts=6
for attempt in $(seq 1 "$attempts"); do
  if warm "$@"; then
    exit 0
  fi
  if [ "$attempt" -lt "$attempts" ]; then
    delay=$((30 * 2 ** (attempt - 1)))
    echo "dependency download failed on attempt $attempt of $attempts (Maven Central may answer HTTP 429); retrying in ${delay}s" >&2
    sleep "$delay"
  fi
done
echo "dependency download kept failing after $attempts attempts" >&2
exit 1
