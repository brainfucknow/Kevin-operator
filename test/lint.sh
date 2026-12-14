#!/usr/bin/env bash
# Lints Kevin's own Clojure and Babashka sources with clj-kondo: every file git
# does not ignore that ends in .clj, .cljc, .bb or .edn or starts with a bb
# shebang. Installs the pinned clj-kondo release binary under the main
# checkout's .kevin/ and analyzes the speclj JAR into the clj-kondo cache first.
# Exits 0 when clj-kondo reports no error and no warning.
set -euo pipefail

CLJ_KONDO_VERSION=2026.12.07
clj_kondo_pinned_sha256() {
  case "$1" in
    linux-amd64) echo 017d945ab796fc47b72a155d3dd4d5d5377f898d2582a77c356d2a229239138f ;;
    linux-aarch64) echo a7f3b2572906740bc6522d7b9fb3ec39880c7d1ecf2497611d2fec3c7d0384dd ;;
    macos-amd64) echo a41f41b643cde453c683da6700353b04a517e298e126d48cd1c205149ff6db41 ;;
    macos-aarch64) echo 96f87a5a4f335a5b4b6127a7849292ad6499dcd149854682c76a770f67b9d2c8 ;;
  esac
}

here="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=test/clj_kondo.sh
. "$here/clj_kondo.sh"

cd "$(git rev-parse --show-toplevel)"
main="$(dirname "$(git rev-parse --path-format=absolute --git-common-dir)")"

platform="$(clj_kondo_platform "$(uname -s)" "$(uname -m)")"
clj_kondo="$(clj_kondo_install "$main/.kevin" \
  https://github.com/clj-kondo/clj-kondo/releases/download \
  "$CLJ_KONDO_VERSION" "$platform" "$(clj_kondo_pinned_sha256 "$platform")")"

speclj="$(bb --config kevin/tools/kevin/bb.edn print-deps --format classpath 2>/dev/null |
  tr ':' '\n' | grep -E '/speclj-[^/]*\.jar$' | head -1)" || true
if [ -z "$speclj" ] || [ ! -f "$speclj" ]; then
  echo "lint: the speclj JAR could not be resolved from kevin/tools/kevin/bb.edn" >&2
  exit 1
fi
if ! analysis="$("$clj_kondo" --lint "$speclj" --dependencies --parallel 2>&1)"; then
  echo "$analysis" >&2
  echo "lint: clj-kondo could not analyze $speclj" >&2
  exit 1
fi

# clj-kondo reads every file without an ns form as the one namespace user, so
# scripts linted together report each other's requires. Each script runs in its
# own process; lint each one in its own call.
namespaced=()
scripts=()
add_code() {
  if grep -Eq '^\(ns([[:space:]]|$)' "$1"; then namespaced+=("$1"); else scripts+=("$1"); fi
}
while IFS= read -r -d '' file; do
  [ -f "$file" ] || continue
  case "$file" in
    *.edn) namespaced+=("$file") ;;
    *.clj | *.cljc | *.bb) add_code "$file" ;;
    *) if head -n1 "$file" | grep -Eq '^#!.*[/ ]bb( |$)'; then add_code "$file"; fi ;;
  esac
done < <(git ls-files -z --cached --others --exclude-standard)

worst=0
lint() {
  local status=0
  "$clj_kondo" --parallel --lint "$@" || status=$?
  if [ "$status" -gt "$worst" ]; then worst="$status"; fi
}
lint "${namespaced[@]}"
for script in ${scripts[@]+"${scripts[@]}"}; do lint "$script"; done
exit "$worst"
