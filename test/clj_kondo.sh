# Functions that install a pinned clj-kondo release binary and find the speclj
# JAR it analyzes. Sourced by test/lint.sh, which holds the pin, and by
# test/clj_kondo_install_test.sh.

# clj_kondo_platform <kernel> <machine>: prints the release platform for
# `uname -s` and `uname -m`, or fails and names the platform.
clj_kondo_platform() {
  case "$1 $2" in
    "Linux x86_64" | "Linux amd64") echo linux-amd64 ;;
    "Linux aarch64" | "Linux arm64") echo linux-aarch64 ;;
    "Darwin x86_64") echo macos-amd64 ;;
    "Darwin arm64" | "Darwin aarch64") echo macos-aarch64 ;;
    *)
      echo "clj-kondo: unsupported platform: $1 $2" >&2
      return 1
      ;;
  esac
}

# clj_kondo_sha256 <file>: prints the SHA-256 of the file.
clj_kondo_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  else
    shasum -a 256 "$1" | cut -d' ' -f1
  fi
}

# clj_kondo_install <root> <base-url> <version> <platform> <sha256>: prints the
# path of the clj-kondo binary under <root>/clj-kondo/<version>-<sha256>/.
# Downloads <base-url>/v<version>/clj-kondo-<version>-<platform>.zip only when
# that binary is absent, checks the digest before it unpacks, and renames the
# binary into place, so a concurrent run sees no binary or a whole one.
clj_kondo_install() {
  local root="$1" base="$2" version="$3" platform="$4" sha="$5"
  local dir="$root/clj-kondo/$version-$sha"
  if [ -x "$dir/clj-kondo" ]; then
    echo "$dir/clj-kondo"
    return 0
  fi
  mkdir -p "$root/clj-kondo"
  local tmp
  tmp="$(mktemp -d "$root/clj-kondo/.install.XXXXXX")"
  local archive="$tmp/clj-kondo.zip"
  local url="$base/v$version/clj-kondo-$version-$platform.zip"
  if ! curl -fsSL --retry 5 --retry-all-errors -o "$archive" "$url"; then
    rm -rf "$tmp"
    echo "clj-kondo: download failed: $url" >&2
    return 1
  fi
  local actual
  actual="$(clj_kondo_sha256 "$archive")"
  if [ "$actual" != "$sha" ]; then
    rm -rf "$tmp"
    echo "clj-kondo: SHA-256 mismatch for $url: expected $sha, actual $actual" >&2
    return 1
  fi
  if ! unzip -q "$archive" clj-kondo -d "$tmp"; then
    rm -rf "$tmp"
    echo "clj-kondo: cannot unpack $url" >&2
    return 1
  fi
  chmod +x "$tmp/clj-kondo"
  mkdir -p "$dir"
  mv -f "$tmp/clj-kondo" "$dir/clj-kondo"
  rm -rf "$tmp"
  echo "$dir/clj-kondo"
}

# clj_kondo_speclj_jar <bb-config>: prints the speclj JAR on the classpath of
# <bb-config>. Resolves only the config's own deps, as `bb --config <bb-config>
# -e nil` does, so a run of .github/scripts/warm-deps.sh leaves nothing to
# download. On a failed resolution Babashka's error output reaches stderr.
clj_kondo_speclj_jar() {
  local config="$1" classpath jar
  if ! classpath="$(bb --config "$config" -e \
    "(require 'babashka.classpath) (print (babashka.classpath/get-classpath))")"; then
    echo "lint: the classpath of $config could not be resolved" >&2
    return 1
  fi
  jar="$(tr ':' '\n' <<<"$classpath" | grep -E '/speclj-[^/]*\.jar$' | head -1)" || true
  if [ -z "$jar" ] || [ ! -f "$jar" ]; then
    echo "lint: the speclj JAR is not on the classpath of $config" >&2
    return 1
  fi
  echo "$jar"
}
