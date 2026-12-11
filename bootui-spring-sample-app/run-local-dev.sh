#!/bin/sh

set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
REPOSITORY_ROOT=$(dirname "$SCRIPT_DIR")

# run-local.sh with the JVM tuned for a fast local edit-restart loop, as JVM Tuning's "Local development" objective
# suggests. These flags trade peak performance for start-up time and a small footprint: never use them in production.
#
# - -XX:TieredStopAtLevel=1 compiles with the fast JIT tier only: shorter start-up and lower CPU use.
# - -XX:+UseSerialGC has no background GC threads and the smallest collector footprint for a small local heap.
# - -Xmx512m caps the heap so the JVM does not grow toward a quarter of the machine's memory.
# - No class data sharing archive: spring-boot:run puts target/classes on the class path, and the JVM only archives a
#   class path of JAR files.
# - bootui.runtime-journal.baseline-file keeps the last run's summary, so JVM Tuning > Compare can score this run's time
#   to ready against the previous cold start.
#
# DevTools restarts keep this JVM warm; restart the JVM itself only to try other launch flags. BOOTUI_DEV_JVM_ARGUMENTS
# replaces these flags (not the baseline file), for example to compare with the JVM defaults:
# BOOTUI_DEV_JVM_ARGUMENTS= ./bootui-spring-sample-app/run-local-dev.sh

# The baseline file's directory must exist: BootUI never creates it.
mkdir -p "$SCRIPT_DIR/.bootui"

DEFAULT_JVM_ARGUMENTS="-XX:TieredStopAtLevel=1 -XX:+UseSerialGC -Xmx512m"
JVM_ARGUMENTS=${BOOTUI_DEV_JVM_ARGUMENTS-$DEFAULT_JVM_ARGUMENTS}

echo "Local development JVM arguments: ${JVM_ARGUMENTS:-<JVM defaults>}"

export MAVEN_OPTS="${MAVEN_OPTS:+$MAVEN_OPTS }-Dmaven.repo.local=$REPOSITORY_ROOT/.m2"

cd "$REPOSITORY_ROOT"

./mvnw -B -ntp -DskipTests -pl bootui-spring-sample-app -am install
exec ./mvnw -B -ntp -Dmaven.test.skip=true -pl bootui-spring-sample-app \
    spring-boot:run -Dspring-boot.run.profiles=dev \
    "-Dspring-boot.run.jvmArguments=-Dbootui.runtime-journal.baseline-file=.bootui/run-baseline.bin $JVM_ARGUMENTS" "$@"
