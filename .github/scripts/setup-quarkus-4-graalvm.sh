#!/usr/bin/env bash
# Install the exact compiler that accepts Quarkus 4's native requirements, on the real target host.
set -euo pipefail

target="${1:?Usage: setup-quarkus-4-graalvm.sh <target> <output-directory>}"
output="${2:?An output directory is required}"
case "$target" in
  linux-x86_64)
    host="Linux/x86_64"; platform=linux-amd64
    sha256=309f959bdc34f8e808e782079d84eb9f7dc16fb2115b2775f65143715a357bcf ;;
  linux-arm64)
    host="Linux/aarch64"; platform=linux-aarch64
    sha256=038ac5284a40b09eb7449018932279cb322c55023ed4de8f44283cbdc73cb89c ;;
  macos-arm64)
    host="Darwin/arm64"; platform=macos-aarch64
    sha256=c6f227e5c08f9726abb6b2e6856e2105139bb3fb002582e70f49e18a67255213 ;;
  *) echo "::error::Unsupported Quarkus 4 native target: $target" >&2; exit 2 ;;
esac
if [[ "$(uname -s)/$(uname -m)" != "$host" ]]; then
  echo "::error::Native target $target requires an actual $host runner; emulation does not count." >&2
  exit 1
fi
mkdir -p "$output"
output="$(cd "$output" && pwd)"
archive="$output/compiler.tar.gz"
asset="mandrel-java25-${platform}-25.0.5.1-Final.tar.gz"
curl --fail --location --connect-timeout 30 --max-time 1200 --retry 5 --retry-delay 10 \
  "https://github.com/graalvm/mandrel/releases/download/mandrel-25.0.5.1-Final/$asset" -o "$archive"
if command -v sha256sum >/dev/null 2>&1; then
  actual="$(sha256sum "$archive" | cut -d ' ' -f 1)"
else
  actual="$(shasum -a 256 "$archive" | cut -d ' ' -f 1)"
fi
if [[ "$actual" != "$sha256" ]]; then
  echo "::error::Pinned GraalVM archive checksum mismatch for $target." >&2
  exit 1
fi
tar -xzf "$archive" -C "$output" --strip-components=1
rm "$archive"
home="$output"
if [[ "$target" == macos-arm64 ]]; then home="$output/Contents/Home"; fi
test -x "$home/bin/java"
test -x "$home/bin/native-image"
"$home/bin/java" -version
"$home/bin/native-image" --version
if [[ -n "${GITHUB_ENV:-}" ]]; then
  printf 'JAVA_HOME=%s\nGRAALVM_HOME=%s\n' "$home" "$home" >> "$GITHUB_ENV"
  printf '%s/bin\n' "$home" >> "$GITHUB_PATH"
fi
