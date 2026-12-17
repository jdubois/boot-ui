#!/usr/bin/env bash
# The writer has already installed the Spring and Quarkus 3 modules with -DskipTests.
set -euo pipefail

# Surefire adds Modulith to the tagged execution only. Quarkus resolves the forced
# Kafka extensions during test bootstrap, not during test-compile or sample augmentation.
./mvnw -B -ntp -Dcacheteria.tests=false -pl bootui-spring-boot-starter,bootui-quarkus-deployment test \
  -Dtest=SpringModulithEventPublicationTests,BootUiKafkaMessagingTest,BootUiKafkaClientOnlyTest

# Load the staging profile's Central extension and source/GPG plugins on the parent
# alone. No module rebuild, signing, installation or deployment.
./mvnw -B -ntp -N -Prelease -Dgpg.skip=true verify
