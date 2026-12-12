#!/bin/sh

set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
REPOSITORY_ROOT=$(dirname "$SCRIPT_DIR")

AGENT_JAR=
if [ -n "${BOOTUI_AGENT_JAR:-}" ]; then
    if [ ! -f "$BOOTUI_AGENT_JAR" ]; then
        echo "BOOTUI_AGENT_JAR names no file: $BOOTUI_AGENT_JAR" >&2
        exit 1
    fi
    AGENT_JAR=$(CDPATH= cd -- "$(dirname -- "$BOOTUI_AGENT_JAR")" && pwd)/$(basename -- "$BOOTUI_AGENT_JAR")
fi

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

# Unlike the Spring MVC sample, this one does not depend on bootui-agent, so the agent is named in -pl.
python3 .github/scripts/spring-sample.py seed-tail
./mvnw -B -ntp "-Dmaven.repo.local=$MAVEN_REPO_LOCAL" "-Dmaven.repo.local.tail=$MAVEN_REPO_TAIL" \
    -DskipTests -pl bootui-spring-webflux-sample-app,bootui-agent -am install

if [ -z "$AGENT_JAR" ]; then
    # The jar plugin records the version it just built; the agent jar is bootui-agent-<version>.jar beside it.
    AGENT_PROPERTIES=bootui-agent/target/maven-archiver/pom.properties
    AGENT_VERSION=$(sed -n 's/^version=//p' "$AGENT_PROPERTIES" 2>/dev/null || true)
    if [ -n "$AGENT_VERSION" ]; then
        AGENT_JAR=$REPOSITORY_ROOT/bootui-agent/target/bootui-agent-$AGENT_VERSION.jar
    fi
    if [ -z "$AGENT_JAR" ] || [ ! -f "$AGENT_JAR" ]; then
        echo "No BootUI agent jar in $REPOSITORY_ROOT/bootui-agent/target." >&2
        echo "Run ./mvnw install -pl bootui-agent -am, or set BOOTUI_AGENT_JAR to the jar's path." >&2
        exit 1
    fi
fi

echo "Attaching the BootUI agent: $AGENT_JAR"

case $AGENT_JAR in
    *,*)
        echo "The agent jar path contains a comma, which spring-boot.run.agents splits: $AGENT_JAR" >&2
        echo "Copy the jar to a path without commas and set BOOTUI_AGENT_JAR to it." >&2
        exit 1
        ;;
esac

# run-local.sh with the BootUI agent attached: the same dev profile (no Docker), and the agent's default sensors, since
# this script sets no bootui.agent.sensors. spring-boot.run.agents adds -javaagent to the forked JVM and leaves
# spring-boot.run.jvmArguments free for callers. DevTools restarts stay enabled: each restart claims the agent again in
# the same slot. BOOTUI_SAMPLE_PROFILES picks other profiles; BOOTUI_AGENT_SENSORS picks other sensors.
exec ./mvnw -B -ntp "-Dmaven.repo.local=$MAVEN_REPO_LOCAL" "-Dmaven.repo.local.tail=$MAVEN_REPO_TAIL" \
    -Dmaven.test.skip=true -pl bootui-spring-webflux-sample-app \
    spring-boot:run "-Dspring-boot.run.profiles=${BOOTUI_SAMPLE_PROFILES:-dev}" \
    "-Dspring-boot.run.agents=$AGENT_JAR" "$@"
