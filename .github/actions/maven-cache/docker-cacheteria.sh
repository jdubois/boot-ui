#!/bin/sh
# Sourced only in the build RUN. The default scratch context and a cold reader have no outputs.
if [ -d /mnt/cacheteria/store/ac ]; then
    # Match the Ubuntu producer's JVM locale (en, not the Temurin image's en_US).
    export LC_ALL=C.UTF-8
    # Copy to tmpfs as the build user: Quarkus builds as uid 1001 and keeps its Maven home at runtime.
    export CACHETERIA_DIR=/tmp/bootui-cacheteria/store
    export CACHETERIA_BIN=/mnt/cacheteria/cacheteria
    cp -R /mnt/cacheteria/store "$CACHETERIA_DIR" || exit 1
    "$CACHETERIA_BIN" --version || exit 1
    export MAVEN_OPTS="${MAVEN_OPTS:-} -Dmaven.ext.class.path=/mnt/cacheteria/extension.jar -Dcacheteria.tests=false -Dcacheteria.checks=false -Dcacheteria.repo=false -Dcacheteria.daemon=false"
fi
