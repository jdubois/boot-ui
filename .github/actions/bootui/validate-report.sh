#!/usr/bin/env bash
set -euo pipefail

fail() {
  echo "::error::$*" >&2
  exit 1
}

report="${1:-}"
while [[ "$report" != / && "$report" == */ ]]; do
  report="${report%/}"
done
[[ -n "$report" && -d "$report" && ! -L "$report" ]] || fail "A valid report directory is unavailable."
entries=(bundle.json:16777216 summary.md:262144 junit.xml:262144)
expect_sarif=true
if [[ ! -e "$report/sarif.json" && ! -L "$report/sarif.json" && -n "${BOOTUI_CLI_JAR:-}" && -f "${BOOTUI_CLI_JAR:-}" ]]; then
  assess_help="$(java -jar "$BOOTUI_CLI_JAR" ci assess --help 2>&1 || true)"
  if [[ -n "$assess_help" ]] && ! grep -Fq 'sarif.json' <<<"$assess_help"; then
    expect_sarif=false
  fi
fi
if [[ "$expect_sarif" == true ]]; then
  entries+=(sarif.json:4194304)
fi
for entry in "${entries[@]}"; do
  name="${entry%:*}"
  limit="${entry#*:}"
  file="$report/$name"
  [[ -f "$file" && ! -L "$file" ]] || fail "The report is missing a regular $name file."
  bytes="$(wc -c < "$file")"
  (( bytes > 0 && bytes <= limit )) || fail "The $name report is empty or exceeds its upload bound."
done
