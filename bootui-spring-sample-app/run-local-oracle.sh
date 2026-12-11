#!/bin/sh

set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
REPOSITORY_ROOT=$(dirname "$SCRIPT_DIR")

export MAVEN_OPTS="${MAVEN_OPTS:+$MAVEN_OPTS }-Dmaven.repo.local=.m2"

cd "$REPOSITORY_ROOT"

python3 .github/scripts/spring-sample.py prepare --profile oracle-sample
exec ./mvnw -B -ntp -Dmaven.test.skip=true -pl bootui-spring-sample-app -Poracle-sample \
    spring-boot:run -Dspring-boot.run.profiles=docker-oracle "$@"
