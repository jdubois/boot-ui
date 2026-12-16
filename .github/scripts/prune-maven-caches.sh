#!/usr/bin/env bash
# Deletes superseded Maven cache entries written by .github/actions/maven-cache: each writer saves a new entry per
# pom.xml change and per month, starting from its previous one, so only the newest entry of each operating system and
# flavor is ever restored. Keeping the older ones would refill the repository's 10 GB Actions cache and evict main's
# newest entries, sending every job back to Maven Central. Requires GH_TOKEN with `actions: write`.
set -euo pipefail

repository="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is not set}"

# Keys are maven-v2-<os>-<flavor>-<YYYYMM>-<hash>; newest first.
entries="$(gh cache list --repo "$repository" --key maven-v2- --sort created_at --order desc --limit 1000 \
  --json id,key,createdAt,sizeInBytes)"

# Only main produces managed outputs. Keep each workload and verified tool digest separate.
outputs="$(gh cache list --repo "$repository" --ref refs/heads/main --key bootui-cacheteria:managed2: \
  --sort created_at --order desc --limit 1000 --json id,key,createdAt,sizeInBytes)"

stale="$(jq -rs '
  (.[0] | map(. + {prefix: (.key | sub("-[0-9]{6}-[0-9a-f]+$"; ""))})) +
  (.[1] | map(select(.key | test("^bootui-cacheteria:managed2:(" +
      "Linux:X64:temurin-((17|21|25):(coverage|reactor)|17:quarkus-lts)|" +
      "(macOS:(ARM64|X64)|Windows:X64):temurin-17:reactor" +
      "):[0-9a-f]{64}:[0-9a-f]{40}$"))
      | . + {prefix: (.key | sub(":[0-9a-f]{40}$"; ""))}))
  | group_by(.prefix)
  | map(sort_by(.createdAt) | reverse | .[1:])
  | flatten
  | .[]
  | "\(.id)\t\(.key)\t\(.sizeInBytes)"' <<<"$entries $outputs")"

if [[ -z "$stale" ]]; then
  echo "No superseded Maven cache entry."
  exit 0
fi

freed=0
while IFS=$'\t' read -r id key size; do
  # Another prune may delete the same entry concurrently; that is not a failure.
  if gh cache delete "$id" --repo "$repository" > /dev/null; then
    echo "Deleted $key ($((size / 1048576)) MB)."
    freed=$((freed + size))
  else
    echo "::warning::Could not delete the superseded Maven cache entry $key."
  fi
done <<<"$stale"
echo "Freed $((freed / 1048576)) MB."
