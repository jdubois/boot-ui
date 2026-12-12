#!/bin/sh

set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
REPOSITORY_ROOT=$(dirname "$SCRIPT_DIR")

case ${BOOTUI_MAVEN_REPO_LOCAL:-} in
    "") MAVEN_REPO_LOCAL=$REPOSITORY_ROOT/.m2 ;;
    /*) MAVEN_REPO_LOCAL=$BOOTUI_MAVEN_REPO_LOCAL ;;
    *) MAVEN_REPO_LOCAL=$PWD/$BOOTUI_MAVEN_REPO_LOCAL ;;
esac
case ${BOOTUI_MAVEN_REPO_TAIL:-} in
    "") MAVEN_REPO_TAIL=$HOME/.m2/bootui-tail ;;
    /*) MAVEN_REPO_TAIL=$BOOTUI_MAVEN_REPO_TAIL ;;
    *) MAVEN_REPO_TAIL=$PWD/$BOOTUI_MAVEN_REPO_TAIL ;;
esac
export BOOTUI_MAVEN_REPO_LOCAL="$MAVEN_REPO_LOCAL"
export BOOTUI_MAVEN_REPO_TAIL="$MAVEN_REPO_TAIL"

cd "$REPOSITORY_ROOT"

python3 .github/scripts/spring-sample.py prepare --profile oracle-sample
exec ./mvnw -B -ntp "-Dmaven.repo.local=$MAVEN_REPO_LOCAL" "-Dmaven.repo.local.tail=$MAVEN_REPO_TAIL" \
    -Dmaven.test.skip=true -pl bootui-spring-sample-app -Poracle-sample \
    spring-boot:run -Dspring-boot.run.profiles=docker-oracle "$@"
