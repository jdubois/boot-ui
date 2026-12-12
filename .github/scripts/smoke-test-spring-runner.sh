#!/usr/bin/env bash
#
# End-to-end smoke test for the pre-installed BootUI Spring Runner Docker image
# (Dockerfile-spring-runner), exercised by both PR CI (build.yml) and release
# multi-arch image publication (release.yml) before any tag is pushed.
#
# Verifies:
#   1. Running the image without an application archive fails closed with usage help.
#   2. A BootUI-free Spring MVC executable .jar (spring-boot-starter-web only, no
#      Actuator and no BootUI dependency) rejects untrusted gateway requests with
#      HTTP 403 by default, then with BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO serves its
#      own endpoint, the BootUI UI and assets, platform="spring-boot", an ARMED Java
#      agent, and the bundled /opt/bootui/bootui-cli.jar.
#   3. A BootUI-free Spring WebFlux executable .jar (spring-boot-starter-webflux only)
#      stays REACTIVE (platform="spring-boot-reactive") on Netty with an ARMED agent.
#   4. A BootUI-free Spring MVC executable .war (WEB-INF/{classes,lib,lib-provided}/)
#      copied into a derived `FROM <image>` Dockerfile auto-discovers and serves both
#      the application and BootUI with an ARMED agent.
#
# Usage: smoke-test-spring-runner.sh <image-ref>

set -euo pipefail

if [[ $# -ne 1 ]]; then
  printf 'Usage: %s <image-ref>\n' "$0" >&2
  exit 2
fi

readonly IMAGE_REF="$1"
REPOSITORY_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
readonly REPOSITORY_ROOT
readonly MVNW="$REPOSITORY_ROOT/mvnw"
readonly TIMEOUT_SECONDS="${BOOTUI_RUNNER_SMOKE_TIMEOUT:-120}"
readonly SMOKE_PORT="${BOOTUI_RUNNER_SMOKE_PORT:-18096}"

if ! spring_boot_version_output="$("$MVNW" -B -ntp -q -N -f "$REPOSITORY_ROOT/pom.xml" \
  -DforceStdout help:evaluate -Dexpression=spring-boot.version)"; then
  printf 'Maven help:evaluate failed for spring-boot.version:\n%s\n' "$spring_boot_version_output" >&2
  exit 1
fi
SPRING_BOOT_VERSION="$(printf '%s\n' "$spring_boot_version_output" | tail -n 1)"
readonly SPRING_BOOT_VERSION

WORK_DIR="$(mktemp -d "${RUNNER_TEMP:-/tmp}/bootui-spring-runner-smoke.XXXXXX")"
readonly WORK_DIR

cleanup() {
  docker rm -f bootui-runner-smoke >/dev/null 2>&1 || true
  docker rmi -f bootui-runner-derived-war-smoke >/dev/null 2>&1 || true
  rm -rf "$WORK_DIR"
}
trap cleanup EXIT

wait_for_bootui_container() {
  local label="$1" expected_platform="$2"
  local base_url="http://127.0.0.1:${SMOKE_PORT}"
  local deadline=$(( SECONDS + TIMEOUT_SECONDS ))
  local panels=""

  while (( SECONDS <= deadline )); do
    if [[ "$(docker inspect -f '{{.State.Running}}' bootui-runner-smoke 2>/dev/null || true)" != "true" ]]; then
      echo "::error::${label}: container exited before BootUI became ready." >&2
      docker logs bootui-runner-smoke >&2 || true
      return 1
    fi
    if panels="$(curl -fsS "${base_url}/bootui/api/panels" 2>/dev/null)"; then
      break
    fi
    sleep 1
  done

  if [[ -z "$panels" ]]; then
    echo "::error::${label}: /bootui/api/panels did not respond within ${TIMEOUT_SECONDS}s." >&2
    docker logs bootui-runner-smoke >&2 || true
    return 1
  fi
  if ! grep -Fq "\"platform\":\"${expected_platform}\"" <<<"$panels"; then
    echo "::error::${label}: expected platform '${expected_platform}', got: ${panels}" >&2
    return 1
  fi

  local index_html asset
  index_html="$(curl -fsS "${base_url}/bootui/")"
  if [[ "$index_html" != *'<title>BootUI</title>'* || "$index_html" != *'id="app"'* ]]; then
    echo "::error::${label}: /bootui/ did not return the BootUI SPA shell." >&2
    return 1
  fi
  asset="$(printf '%s' "$index_html" | grep -oE 'assets/[A-Za-z0-9._-]+\.js' | head -n 1 || true)"
  if [[ -z "$asset" ]]; then
    echo "::error::${label}: no bundled JS asset found in /bootui/ index.html." >&2
    return 1
  fi
  curl -fsS -o /dev/null "${base_url}/bootui/${asset}"

  # Agent installation and self-tests run asynchronously after startup; poll briefly for ARMED.
  local agent_json="" agent_deadline=$(( SECONDS + 30 ))
  while (( SECONDS <= agent_deadline )); do
    agent_json="$(curl -fsS "${base_url}/bootui/api/java-agent" 2>/dev/null || true)"
    if [[ "$agent_json" == *'"state":"ARMED"'* ]]; then
      break
    fi
    sleep 1
  done
  if [[ "$agent_json" != *'"state":"ARMED"'* ]]; then
    echo "::error::${label}: BootUI Java agent did not reach ARMED state: ${agent_json}" >&2
    return 1
  fi

  echo "${label}: verified platform=${expected_platform}, UI assets, and ARMED Java agent."
}

echo "=== 1/4: Fail-closed startup without an application archive ==="
NO_JAR_OUTPUT="$(docker run --rm "$IMAGE_REF" 2>&1 || true)"
if [[ "$NO_JAR_OUTPUT" != *"No Spring Boot executable archive"* ]]; then
  echo "::error::Expected fail-closed missing-archive message, got:" >&2
  printf '%s\n' "$NO_JAR_OUTPUT" >&2
  exit 1
fi
echo "Missing-archive fail-closed check passed."

echo "=== 2/4: BootUI-free Spring MVC .jar (fail-closed gateway + active console + CLI) ==="
MVC_DIR="$WORK_DIR/mvc-jar"
mkdir -p "$MVC_DIR/src/main/java/smoke"
cat > "$MVC_DIR/pom.xml" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>${SPRING_BOOT_VERSION}</version>
  </parent>
  <groupId>io.github.jdubois.bootui.smoke</groupId>
  <artifactId>runner-mvc-jar</artifactId>
  <version>1.0.0</version>
  <properties>
    <java.version>17</java.version>
  </properties>
  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
EOF
cat > "$MVC_DIR/src/main/java/smoke/MvcSmokeApp.java" <<'EOF'
package smoke;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@RestController
public class MvcSmokeApp {
    public static void main(String[] args) {
        SpringApplication.run(MvcSmokeApp.class, args);
    }

    @GetMapping("/hello")
    public String hello() {
        return "mvc-ok";
    }
}
EOF
"$MVNW" -q -B -ntp -f "$MVC_DIR/pom.xml" -Dmaven.test.skip=true package
MVC_JAR="$MVC_DIR/target/runner-mvc-jar-1.0.0.jar"

# Without BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO, published-port gateway traffic must be rejected (403).
docker run -d --name bootui-runner-smoke \
  -p "127.0.0.1:${SMOKE_PORT}:8080" \
  -v "$MVC_JAR:/app/app.jar:ro" \
  "$IMAGE_REF" >/dev/null
GATEWAY_CODE=""
DEADLINE=$(( SECONDS + TIMEOUT_SECONDS ))
while (( SECONDS <= DEADLINE )); do
  GATEWAY_CODE="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:${SMOKE_PORT}/bootui/api/panels" || true)"
  if [[ "$GATEWAY_CODE" == "403" ]]; then
    break
  fi
  sleep 1
done
if [[ "$GATEWAY_CODE" != "403" ]]; then
  echo "::error::Expected HTTP 403 without BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO, got '${GATEWAY_CODE}'." >&2
  docker logs bootui-runner-smoke >&2 || true
  exit 1
fi
docker rm -f bootui-runner-smoke >/dev/null
echo "Default fail-closed gateway protection (HTTP 403) verified."

docker run -d --name bootui-runner-smoke \
  -p "127.0.0.1:${SMOKE_PORT}:8080" \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  -v "$MVC_JAR:/app/app.jar:ro" \
  "$IMAGE_REF" >/dev/null
wait_for_bootui_container "Spring MVC .jar" "spring-boot"
if [[ "$(curl -fsS "http://127.0.0.1:${SMOKE_PORT}/hello")" != "mvc-ok" ]]; then
  echo "::error::Spring MVC /hello did not return 'mvc-ok'." >&2
  exit 1
fi
CLI_OUT="$(docker exec -e JAVA_TOOL_OPTIONS="" bootui-runner-smoke \
  /opt/java/bin/java -jar /opt/bootui/bootui-cli.jar agent status)"
if [[ "$CLI_OUT" != *'"state":"ARMED"'* ]]; then
  echo "::error::Bundled bootui-cli agent status did not report ARMED: ${CLI_OUT}" >&2
  exit 1
fi
docker rm -f bootui-runner-smoke >/dev/null

echo "=== 3/4: BootUI-free Spring WebFlux .jar ==="
WF_DIR="$WORK_DIR/webflux-jar"
mkdir -p "$WF_DIR/src/main/java/smoke"
cat > "$WF_DIR/pom.xml" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>${SPRING_BOOT_VERSION}</version>
  </parent>
  <groupId>io.github.jdubois.bootui.smoke</groupId>
  <artifactId>runner-webflux-jar</artifactId>
  <version>1.0.0</version>
  <properties>
    <java.version>17</java.version>
  </properties>
  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-webflux</artifactId>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
EOF
cat > "$WF_DIR/src/main/java/smoke/WebFluxSmokeApp.java" <<'EOF'
package smoke;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@SpringBootApplication
@RestController
public class WebFluxSmokeApp {
    public static void main(String[] args) {
        SpringApplication.run(WebFluxSmokeApp.class, args);
    }

    @GetMapping("/hello")
    public Mono<String> hello() {
        return Mono.just("reactive-ok");
    }
}
EOF
"$MVNW" -q -B -ntp -f "$WF_DIR/pom.xml" -Dmaven.test.skip=true package
WF_JAR="$WF_DIR/target/runner-webflux-jar-1.0.0.jar"

docker run -d --name bootui-runner-smoke \
  -p "127.0.0.1:${SMOKE_PORT}:8080" \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  -v "$WF_JAR:/app/app.jar:ro" \
  "$IMAGE_REF" >/dev/null
wait_for_bootui_container "Spring WebFlux .jar" "spring-boot-reactive"
if [[ "$(curl -fsS "http://127.0.0.1:${SMOKE_PORT}/hello")" != "reactive-ok" ]]; then
  echo "::error::Spring WebFlux /hello did not return 'reactive-ok'." >&2
  exit 1
fi
docker rm -f bootui-runner-smoke >/dev/null

echo "=== 4/4: BootUI-free Spring MVC executable .war via derived FROM Dockerfile ==="
WAR_DIR="$WORK_DIR/mvc-war"
mkdir -p "$WAR_DIR/src/main/java/smoke"
cat > "$WAR_DIR/pom.xml" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>${SPRING_BOOT_VERSION}</version>
  </parent>
  <groupId>io.github.jdubois.bootui.smoke</groupId>
  <artifactId>runner-mvc-war</artifactId>
  <version>1.0.0</version>
  <packaging>war</packaging>
  <properties>
    <java.version>17</java.version>
  </properties>
  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-tomcat</artifactId>
      <scope>provided</scope>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
EOF
cp "$MVC_DIR/src/main/java/smoke/MvcSmokeApp.java" "$WAR_DIR/src/main/java/smoke/MvcSmokeApp.java"
"$MVNW" -q -B -ntp -f "$WAR_DIR/pom.xml" -Dmaven.test.skip=true package

cat > "$WAR_DIR/Dockerfile" <<EOF
FROM ${IMAGE_REF}
COPY target/runner-mvc-war-1.0.0.war /app/
EOF
docker build -q -t bootui-runner-derived-war-smoke "$WAR_DIR" >/dev/null
docker run -d --name bootui-runner-smoke \
  -p "127.0.0.1:${SMOKE_PORT}:8080" \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  bootui-runner-derived-war-smoke >/dev/null
wait_for_bootui_container "Spring MVC derived .war" "spring-boot"
if [[ "$(curl -fsS "http://127.0.0.1:${SMOKE_PORT}/hello")" != "mvc-ok" ]]; then
  echo "::error::Spring MVC WAR /hello did not return 'mvc-ok'." >&2
  exit 1
fi
docker rm -f bootui-runner-smoke >/dev/null

echo "All bootui-spring-runner smoke tests passed."
