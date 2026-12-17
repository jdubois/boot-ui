#!/usr/bin/env bash
# Never send settings.xml, local BootUI builds or failed downloads to BuildKit.
set -euo pipefail

seed="$(mktemp -d "$RUNNER_TEMP/maven-seed.XXXXXX")"
for dir in repository wrapper; do
  if [[ -d "$HOME/.m2/$dir" ]]; then
    rsync -rt --exclude='/com/julien-dubois/' --exclude='*-SNAPSHOT/' \
      --exclude='*.lastUpdated' --exclude='*.part' \
      "$HOME/.m2/$dir/" "$seed/$dir/"
  fi
done
# The Quarkus dev image builds as uid 1001, not the runner user.
chmod -R a+rX "$seed"
echo "MAVEN_SEED_DIR=$seed" >> "$GITHUB_ENV"
