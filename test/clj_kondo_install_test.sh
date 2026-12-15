#!/usr/bin/env bash
# Behavioral tests for test/clj_kondo.sh: the clj-kondo install and the speclj
# JAR lookup. A fake curl serves stub release archives from a local directory
# and a fake bb prints a stub classpath; nothing uses the network.
set -euo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=test/clj_kondo.sh
. "$HERE/test/clj_kondo.sh"

failures=0
pass() { echo "ok   $1"; }
fail() { echo "FAIL $1" >&2; failures=$((failures + 1)); }
assert_eq() { if [ "$2" = "$3" ]; then pass "$1"; else fail "$1: expected '$3', got '$2'"; fi; }
assert_match() { if grep -Eq "$3" <<<"$2"; then pass "$1"; else fail "$1: '$2' does not match /$3/"; fi; }

scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
root="$scratch/root"
stubs="$scratch/stubs"
log="$scratch/curl.log"
mkdir -p "$root" "$stubs" "$scratch/fakebin"
: >"$log"

cat >"$scratch/fakebin/curl" <<EOF
#!/usr/bin/env bash
out=""; url=""
while [ \$# -gt 0 ]; do
  case "\$1" in
    -o) out="\$2"; shift 2 ;;
    -*) shift ;;
    *) url="\$1"; shift ;;
  esac
done
echo "\$url" >>'$log'
cp "$stubs/\$(basename "\$url")" "\$out"
EOF
chmod +x "$scratch/fakebin/curl"
PATH="$scratch/fakebin:$PATH"

# stub <version> <platform>: builds a release archive whose clj-kondo prints the version; prints its SHA-256.
stub() {
  local dir="$scratch/build-$1-$2"
  mkdir -p "$dir"
  printf '#!/bin/sh\necho "clj-kondo v%s"\n' "$1" >"$dir/clj-kondo"
  chmod +x "$dir/clj-kondo"
  (cd "$dir" && zip -q "$stubs/clj-kondo-$1-$2.zip" clj-kondo)
  clj_kondo_sha256 "$stubs/clj-kondo-$1-$2.zip"
}

# install <version> <platform> <sha256>: runs the install and sets status, out and err.
install() {
  status=0
  (clj_kondo_install "$root" "https://example.invalid/releases/download" "$@") \
    >"$scratch/out" 2>"$scratch/err" || status=$?
  out="$(cat "$scratch/out")"; err="$(cat "$scratch/err")"
}

downloads() { wc -l <"$log" | tr -d ' '; }

for pair in "Linux x86_64:linux-amd64" "Linux aarch64:linux-aarch64" "Darwin x86_64:macos-amd64" "Darwin arm64:macos-aarch64"; do
  assert_eq "${pair%%:*} maps to a release platform" "$(clj_kondo_platform ${pair%%:*})" "${pair#*:}"
done
status=0; err="$(clj_kondo_platform FreeBSD amd64 2>&1 >/dev/null)" || status=$?
assert_eq "an unsupported platform fails" "$status" "1"
assert_match "an unsupported platform is named" "$err" "unsupported platform: FreeBSD amd64"

good="$(stub 1.0.0 linux-amd64)"
wrong="0000000000000000000000000000000000000000000000000000000000000000"
install 1.0.0 linux-amd64 "$wrong"
assert_eq "a digest mismatch fails" "$status" "1"
assert_match "a mismatch names the expected digest" "$err" "expected $wrong"
assert_match "a mismatch names the actual digest" "$err" "actual $good"
assert_eq "a mismatch leaves no clj-kondo" "$(find "$root" -name clj-kondo -type f | wc -l | tr -d ' ')" "0"
assert_eq "a mismatch leaves no temporary files" "$(find "$root" -mindepth 2 | wc -l | tr -d ' ')" "0"

install 1.0.0 linux-amd64 "$good"
assert_eq "a matching digest installs" "$status:$err" "0:"
first="$out"
assert_match "the install path names the version" "$first" "^$root/clj-kondo/1\.0\.0-$good/clj-kondo$"
assert_eq "the installed binary runs" "$("$first")" "clj-kondo v1.0.0"
assert_eq "the archive came from the versioned release URL" "$(tail -1 "$log")" \
  "https://example.invalid/releases/download/v1.0.0/clj-kondo-1.0.0-linux-amd64.zip"

before="$(downloads)"
install 1.0.0 linux-amd64 "$good"
assert_eq "a second run prints the same binary" "$status:$out" "0:$first"
assert_eq "a second run downloads nothing" "$(downloads)" "$before"

second_sha="$(stub 2.0.0 linux-amd64)"
install 2.0.0 linux-amd64 "$second_sha"
assert_eq "a second pin installs" "$status" "0"
assert_eq "the second pin runs its own version" "$("$out")" "clj-kondo v2.0.0"
assert_eq "the first pin stays installed beside it" "$("$first")" "clj-kondo v1.0.0"

repinned="$(stub 1.0.1 linux-amd64)"
cp "$stubs/clj-kondo-1.0.1-linux-amd64.zip" "$stubs/clj-kondo-1.0.0-linux-amd64.zip"
before="$(downloads)"
install 1.0.0 linux-amd64 "$repinned"
assert_eq "a new digest for the same version downloads again" "$(downloads)" "$((before + 1))"
assert_match "a new digest for the same version installs at its own path" "$out" "1\.0\.0-$repinned/clj-kondo$"

# fake_bb <stdout> <stderr> <status>: puts a bb on PATH that logs its arguments,
# prints the given output and error output, and exits with the given status.
fake_bb() {
  printf '%s' "$1" >"$scratch/bb.out"
  printf '%s' "$2" >"$scratch/bb.err"
  cat >"$scratch/fakebin/bb" <<EOF
#!/usr/bin/env bash
echo "\$*" >'$scratch/bb.args'
cat '$scratch/bb.out'
cat '$scratch/bb.err' >&2
exit $3
EOF
  chmod +x "$scratch/fakebin/bb"
}

# speclj_jar <bb-config>: runs the speclj JAR lookup and sets status, out and err.
speclj_jar() {
  status=0
  (clj_kondo_speclj_jar "$1") >"$scratch/out" 2>"$scratch/err" || status=$?
  out="$(cat "$scratch/out")"; err="$(cat "$scratch/err")"
}

jar="$scratch/m2/speclj/speclj/3.12.2/speclj-3.12.2.jar"
mkdir -p "$(dirname "$jar")"
: >"$jar"
fake_bb "/src:$scratch/m2/org/clojure/clojure/1.12.5/clojure-1.12.5.jar:$jar:/other.jar" "" 0
speclj_jar some/bb.edn
assert_eq "a resolved classpath yields the speclj JAR" "$status:$out" "0:$jar"
assert_match "the lookup resolves the named bb.edn" "$(cat "$scratch/bb.args")" "^--config some/bb\.edn "

failed="Error building classpath. Could not transfer artifact speclj:speclj:jar:3.12.2 from/to clojars: status code: 429"
fake_bb "" "$failed" 1
speclj_jar some/bb.edn
assert_eq "a failed resolution fails" "$status" "1"
assert_match "a failed resolution shows Babashka's error output" "$err" "status code: 429"
assert_match "a failed resolution names the bb.edn" "$err" "some/bb\.edn"
assert_eq "a failed resolution prints no JAR" "$out" ""

fake_bb "/src:/other.jar" "" 0
speclj_jar some/bb.edn
assert_eq "a classpath without speclj fails" "$status:$out" "1:"
assert_match "a classpath without speclj says so" "$err" "speclj"

fake_bb "/src:$scratch/m2/speclj/speclj/9.9.9/speclj-9.9.9.jar" "" 0
speclj_jar some/bb.edn
assert_eq "a speclj JAR that is not on disk fails" "$status:$out" "1:"

echo
if [ "$failures" -eq 0 ]; then echo "all clj-kondo install tests passed"; else echo "$failures failure(s)" >&2; exit 1; fi
