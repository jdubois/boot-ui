#!/usr/bin/env bash
#
# Consumer smoke tests for one BootUI version, run from standalone projects outside the reactor that resolve
# BootUI exactly as a consumer does.
#
# Usage: consumer-smoke-tests.sh <version> [staged-repository-directory]
#
# Without a staged repository, every BootUI artifact must come from Maven Central: release.yml runs this after
# publication. With one, every BootUI artifact must come from that file repository, a release candidate staged by
# stage-release-candidate.sh: release.yml runs this before the release tag is created and again before
# publication, and build.yml on every change to the published shape, so a broken consumer POM fails before a Maven
# Central coordinate is consumed. Either way, the origin of every resolved BootUI file is checked, so a candidate
# version that also exists on Maven Central cannot pass by downloading the published one.
#
# Environment:
#   SMOKE_LOCAL_REPO       Maven local repository the consumers resolve into (default: ~/.m2/repository). The
#                          BootUI group is removed from it first, so pass a dedicated directory locally.
#   SMOKE_MVC_PORT         HTTP port of the Spring MVC consumer (default: 8080).
#   SMOKE_WEBFLUX_PORT     HTTP port of the Spring WebFlux consumer (default: 8081).
#   SMOKE_TIMEOUT_SECONDS  How long a Spring consumer may take to serve BootUI (default: 300).
#   SMOKE_JAVA17_HOME      JDK 17 for legacy consumer compilation/execution (required with a newer build JDK).
#   SMOKE_JAVA21_HOME      JDK 21 for Quarkus 4 consumers (defaults to the build JDK).

set -euo pipefail

if [[ $# -lt 1 || $# -gt 2 ]]; then
  printf 'Usage: %s <version> [staged-repository-directory]\n' "$0" >&2
  exit 2
fi

readonly VERSION="$1"
REPOSITORY_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
readonly REPOSITORY_ROOT
readonly MVNW="$REPOSITORY_ROOT/mvnw"
readonly LOCAL_REPO="${SMOKE_LOCAL_REPO:-$HOME/.m2/repository}"
readonly MVC_PORT="${SMOKE_MVC_PORT:-8080}"
readonly WEBFLUX_PORT="${SMOKE_WEBFLUX_PORT:-8081}"
readonly BOOTUI_SMOKE_TIMEOUT="${SMOKE_TIMEOUT_SECONDS:-300}"
readonly QUARKUS4_JAVA_HOME="${SMOKE_JAVA21_HOME:-${JAVA_HOME:-}}"
if [[ -n "${SMOKE_JAVA17_HOME:-}" ]]; then
  export JAVA_HOME="$SMOKE_JAVA17_HOME"
  export PATH="$JAVA_HOME/bin:$PATH"
fi
if ! java -version 2>&1 | grep -Eq 'version "17[.]'; then
  echo "::error::Legacy distribution consumers must execute on Java 17; set SMOKE_JAVA17_HOME."
  exit 1
fi
if [[ -z "$QUARKUS4_JAVA_HOME" || ! -x "$QUARKUS4_JAVA_HOME/bin/java" ]]; then
  echo "::error::Set SMOKE_JAVA21_HOME to a JDK supporting the Quarkus 4 consumer."
  exit 1
fi

# The ten published coordinates. Everything a consumer resolves from com.julien-dubois.bootui must be one of
# them, and together the consumers below resolve all of them. Keep this list in step with release.yml.
readonly PUBLISHED_ARTIFACTS=(
  bootui-engine
  bootui-ui
  bootui-spring-boot-starter
  bootui-quarkus
  bootui-quarkus-deployment
  bootui-quarkus-4
  bootui-quarkus-4-deployment
  bootui-cli
  bootui-standalone
  bootui-agent
)

sha1_hex() {
  if command -v sha1sum >/dev/null 2>&1; then sha1sum; else shasum -a 1; fi | cut -d ' ' -f 1
}

if [[ $# -eq 2 ]]; then
  STAGED_REPOSITORY="$(cd "$2" && pwd)"
  if [[ ! -d "$STAGED_REPOSITORY/com/julien-dubois/bootui" ]]; then
    printf 'No staged BootUI artifacts in %s\n' "$STAGED_REPOSITORY" >&2
    exit 2
  fi
  readonly EXPECTED_ORIGIN="bootui-staged"
  readonly EXPECTED_ORIGIN_URL="file://${STAGED_REPOSITORY}"
  readonly SOURCE_LABEL="the staged release candidate in $STAGED_REPOSITORY"
else
  STAGED_REPOSITORY=""
  readonly EXPECTED_ORIGIN="central"
  readonly EXPECTED_ORIGIN_URL="https://repo.maven.apache.org/maven2"
  readonly SOURCE_LABEL="Maven Central"
fi
readonly STAGED_REPOSITORY
# Maven records where it downloaded a file from in _remote.repositories: Maven Resolver 1 (Maven 3.9) as the
# repository id, Maven Resolver 2 (Maven 3.10 and later) as the id, a hyphen, and the SHA-1 of the repository URL.
EXPECTED_ORIGIN_KEY="${EXPECTED_ORIGIN}-$(printf '%s' "$EXPECTED_ORIGIN_URL" | sha1_hex)"
readonly EXPECTED_ORIGIN_KEY

# Whether this file in the local repository was downloaded from the source under test, in either format. Both name
# exactly that repository, never another one or a locally installed file, whose origin is empty.
resolved_from_source_under_test() {
  local name
  name="$(basename "$1")"
  grep -Fxq -e "${name}>${EXPECTED_ORIGIN}=" -e "${name}>${EXPECTED_ORIGIN_KEY}=" \
    "$(dirname "$1")/_remote.repositories" 2>/dev/null
}

WORK_DIR="$(mktemp -d)"
readonly WORK_DIR
readonly SETTINGS="$WORK_DIR/settings.xml"

# A settings file of its own, so a mirror or repository in the developer's settings can neither redirect nor
# supply BootUI. In staged mode, the candidate is the first repository Maven searches.
if [[ -n "$STAGED_REPOSITORY" ]]; then
  cat > "$SETTINGS" <<SETTINGS_XML
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <localRepository>${LOCAL_REPO}</localRepository>
  <profiles>
    <profile>
      <id>bootui-staged</id>
      <repositories>
        <repository>
          <id>bootui-staged</id>
          <url>file://${STAGED_REPOSITORY}</url>
          <releases><enabled>true</enabled></releases>
          <snapshots><enabled>false</enabled></snapshots>
        </repository>
      </repositories>
    </profile>
  </profiles>
  <activeProfiles>
    <activeProfile>bootui-staged</activeProfile>
  </activeProfiles>
</settings>
SETTINGS_XML
else
  cat > "$SETTINGS" <<SETTINGS_XML
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <localRepository>${LOCAL_REPO}</localRepository>
</settings>
SETTINGS_XML
fi

# MAVEN_OPTS is cleared so an inherited -Dmaven.repo.local cannot point the consumers at another repository.
consumer_mvn() {
  MAVEN_OPTS="" "$MVNW" -B -ntp -s "$SETTINGS" -Dmaven.repo.local="$LOCAL_REPO" "$@"
}

consumer_quarkus4_mvn() {
  JAVA_HOME="$QUARKUS4_JAVA_HOME" PATH="$QUARKUS4_JAVA_HOME/bin:$PATH" \
    consumer_mvn "$@"
}

# Maven reports resolution errors on stdout. Preserve them when an evaluation fails instead of losing them inside
# command substitution, while keeping only the final value on success.
project_property() {
  local expression="$1" output status
  if output="$("$MVNW" -B -ntp -q -N -f "$REPOSITORY_ROOT/pom.xml" -DforceStdout help:evaluate "-Dexpression=$expression")"; then
    printf '%s\n' "$output" | tail -n 1
  else
    status=$?
    printf 'Maven help:evaluate failed for %s:\n%s\n' "$expression" "$output" >&2
    return "$status"
  fi
}

SPRING_BOOT_VERSION="$(project_property spring-boot.version)"
QUARKUS_VERSION="$(project_property quarkus.platform.version)"
QUARKUS4_VERSION="$(project_property quarkus4.platform.version)"
DEPENDENCY_PLUGIN_VERSION="$(project_property maven-dependency-plugin.version)"
readonly SPRING_BOOT_VERSION QUARKUS_VERSION QUARKUS4_VERSION DEPENDENCY_PLUGIN_VERSION
readonly DEPENDENCY_PLUGIN="org.apache.maven.plugins:maven-dependency-plugin:${DEPENDENCY_PLUGIN_VERSION}"

echo "Smoke-testing BootUI ${VERSION} from ${SOURCE_LABEL}."
echo "Distributions: Spring MVC and Spring WebFlux (bootui-spring-boot-starter), CLI and its client, Quarkus extensions, Java agent, plain Java."

# Drop every locally built or installed BootUI artifact, so each consumer below resolves it from the source
# under test, exactly what a consumer downloads. Never re-install between the tests.
rm -rf "$LOCAL_REPO/com/julien-dubois/bootui"

# True when something accepts connections on the local port.
port_open() {
  (echo > "/dev/tcp/127.0.0.1/$1") 2>/dev/null
}

# APP_PID is the consumer application's own JVM, started with java -jar, so stopping it stops the application:
# nothing is left holding its port for the next run of this script in the same release job.
APP_PID=""
APP_PORT=""
stop_app() {
  if [[ -n "$APP_PID" ]]; then
    kill "$APP_PID" 2>/dev/null || true
    wait "$APP_PID" 2>/dev/null || true
    APP_PID=""
  fi
  if [[ -n "$APP_PORT" ]]; then
    local deadline=$(( SECONDS + 60 ))
    while port_open "$APP_PORT"; do
      if (( SECONDS > deadline )); then
        echo "::error::Port ${APP_PORT} is still in use after its smoke application stopped."
        return 1
      fi
      sleep 1
    done
    APP_PORT=""
  fi
}
trap stop_app EXIT

# Usage: wait_for_bootui <label> <base-url> <log-file>
wait_for_bootui() {
  local label="$1" base_url="$2" log="$3"
  local body="" ready="" deadline=$(( SECONDS + BOOTUI_SMOKE_TIMEOUT ))
  while (( SECONDS <= deadline )); do
    if ! kill -0 "$APP_PID" 2>/dev/null; then
      echo "::error::${label}: app exited before BootUI became available at ${base_url}."
      cat "$log"; return 1
    fi
    body="$(curl -fsSL -H 'X-Forwarded-For: 127.0.0.1' "$base_url" 2>/dev/null || true)"
    if [[ "$body" == *'id="app"'* ]]; then ready=1; break; fi
    sleep 5
  done
  if [[ -z "$ready" ]]; then
    echo "::error::${label}: BootUI did not serve its UI at ${base_url} within the timeout."
    cat "$log"; return 1
  fi
  if [[ "$body" != *'<title>BootUI</title>'* ]]; then
    echo "::error::${label}: BootUI index.html at ${base_url} is missing <title>BootUI</title>."
    printf '%s\n' "$body"; return 1
  fi
  local asset
  asset="$(printf '%s' "$body" | grep -oE 'assets/[A-Za-z0-9._-]+\.js' | head -n 1 || true)"
  if [[ -z "$asset" ]]; then
    echo "::error::${label}: No bundled JS asset reference found in BootUI index.html."
    printf '%s\n' "$body"; return 1
  fi
  curl -fsSL -o /dev/null -H 'X-Forwarded-For: 127.0.0.1' "${base_url%/}/${asset}"
  echo "${label}: BootUI served its index and bundled assets."
}

# Usage: create_spring_smoke_project <dir> <web-starter> <port> [boot-version]
# The application declares its own web starter, as every Spring Boot web application does; the BootUI starter
# brings none. SmokeApplication prints the web application type Spring Boot deduced and the server it started.
create_spring_smoke_project() {
  local project_dir="$1" web_starter="$2" port="$3"
  local boot_version="${4:-$SPRING_BOOT_VERSION}"
  mkdir -p "$project_dir/src/main/java/smoke" "$project_dir/src/main/resources"
  cat > "$project_dir/pom.xml" <<SPRING_POM
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>${boot_version}</version>
  </parent>
  <groupId>smoke</groupId>
  <artifactId>${web_starter}-consumer-smoke</artifactId>
  <version>1</version>
  <properties>
    <java.version>17</java.version>
  </properties>
  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>${web_starter}</artifactId>
    </dependency>
    <dependency>
      <groupId>com.julien-dubois.bootui</groupId>
      <artifactId>bootui-spring-boot-starter</artifactId>
      <version>${VERSION}</version>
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
SPRING_POM
  cat > "$project_dir/src/main/java/smoke/SmokeApplication.java" <<'SPRING_APPLICATION'
package smoke;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
public class SmokeApplication {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(SmokeApplication.class);
        ConfigurableApplicationContext context = application.run(args);
        System.out.println("BOOTUI_SMOKE web-application-type=" + application.getWebApplicationType()
                + " web-server=" + ((WebServerApplicationContext) context).getWebServer().getClass().getName());
    }
}
SPRING_APPLICATION
  cat > "$project_dir/src/main/resources/application.properties" <<SPRING_PROPERTIES
bootui.enabled=ON
server.port=${port}
SPRING_PROPERTIES
}

# Usage: runtime_classpath <project-dir>  (prints groupId:artifactId of every runtime dependency)
runtime_classpath() {
  local project_dir="$1" listing="$1/runtime-classpath.txt"
  consumer_mvn -q -f "$project_dir/pom.xml" "${DEPENDENCY_PLUGIN}:list" \
    -DincludeScope=runtime -DoutputFile="$listing" -DoutputAbsoluteArtifactFilename=false >/dev/null
  if ! grep -qE '[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[a-z-]+:' "$listing"; then
    echo "::error::No runtime dependency was listed for ${project_dir}:" >&2
    cat "$listing" >&2
    return 1
  fi
  grep -oE '[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[a-z-]+:' "$listing" | cut -d: -f1,2 | sort -u
}

# Usage: forbid_on_classpath <label> <classpath> <groupId:artifactId>...
forbid_on_classpath() {
  local label="$1" classpath="$2"; shift 2
  local forbidden found=""
  for forbidden in "$@"; do
    if grep -Fxq -- "$forbidden" <<<"$classpath"; then
      echo "::error::${label}: ${forbidden} is on the runtime classpath; bootui-spring-boot-starter must not bring a web stack."
      found=1
    fi
  done
  [[ -z "$found" ]]
}

# Usage: run_spring_smoke <label> <dir> <port> <expected-type> <expected-server-class>
# Builds the consumer's executable jar, as an application ships, and runs it.
run_spring_smoke() {
  local label="$1" project_dir="$2" port="$3" expected_type="$4" expected_server="$5"
  local log="$project_dir/app.log"
  if port_open "$port"; then
    echo "::error::${label}: port ${port} is already in use; set SMOKE_MVC_PORT or SMOKE_WEBFLUX_PORT to a free port."
    return 1
  fi
  consumer_mvn -q -f "$project_dir/pom.xml" -Dmaven.test.skip=true package
  local app_jar
  app_jar="$(ls "$project_dir"/target/*-consumer-smoke-1.jar)"
  java -jar "$app_jar" > "$log" 2>&1 &
  APP_PID=$!
  APP_PORT="$port"
  wait_for_bootui "$label" "http://localhost:${port}/bootui/" "$log"
  # The line is printed once SpringApplication.run returns, after the runners, which can follow the UI by a moment.
  local expected="BOOTUI_SMOKE web-application-type=${expected_type} web-server=${expected_server}"
  local deadline=$(( SECONDS + 120 ))
  until grep -Fq -- 'BOOTUI_SMOKE' "$log"; do
    if (( SECONDS > deadline )) || ! kill -0 "$APP_PID" 2>/dev/null; then
      break
    fi
    sleep 1
  done
  if ! grep -Fq -- "$expected" "$log"; then
    echo "::error::${label}: expected '${expected}', but the application reported:"
    grep -F 'BOOTUI_SMOKE' "$log" || cat "$log"
    return 1
  fi
  echo "${label}: ${expected_type} application on ${expected_server##*.}."
}

# ── 1/6: Spring MVC — bootui-spring-boot-starter with spring-boot-starter-web ──────────────────────────────
echo "=== Smoke test 1/6: Spring MVC (bootui-spring-boot-starter + spring-boot-starter-web) ==="
MVC_SMOKE_DIR="$WORK_DIR/spring-mvc"
create_spring_smoke_project "$MVC_SMOKE_DIR" "spring-boot-starter-web" "$MVC_PORT"
MVC_CLASSPATH="$(runtime_classpath "$MVC_SMOKE_DIR")"
forbid_on_classpath "Spring MVC" "$MVC_CLASSPATH" \
  org.springframework:spring-webflux \
  io.projectreactor.netty:reactor-netty-http \
  org.springframework.boot:spring-boot-starter-webflux \
  org.springframework.boot:spring-boot-reactor-netty
run_spring_smoke "Spring MVC" "$MVC_SMOKE_DIR" "$MVC_PORT" SERVLET org.springframework.boot.tomcat.TomcatWebServer

# ── 2/6: CLI and its client, against the running Spring MVC application ──────────────────────────────────────
# The runnable CLI is the shaded "all" classifier (JBang's alias and the documented download). The plain
# bootui-cli jar is the dependency-free client library: a consumer depending on it must get no dependency,
# picocli included, and must be able to talk to BootUI with it.
echo "=== Smoke test 2/6: CLI (bootui-cli:all) and its dependency-free client (bootui-cli) ==="
CLI_SMOKE_DIR="$WORK_DIR/cli"
mkdir -p "$CLI_SMOKE_DIR/src/main/java/smoke"
cat > "$CLI_SMOKE_DIR/pom.xml" <<CLI_POM
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>smoke</groupId>
  <artifactId>bootui-cli-consumer-smoke</artifactId>
  <version>1</version>
  <properties>
    <maven.compiler.release>17</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencies>
    <dependency>
      <groupId>com.julien-dubois.bootui</groupId>
      <artifactId>bootui-cli</artifactId>
      <version>${VERSION}</version>
    </dependency>
  </dependencies>
</project>
CLI_POM
cat > "$CLI_SMOKE_DIR/src/main/java/smoke/ClientSmoke.java" <<'CLIENT_SMOKE'
package smoke;

import io.github.jdubois.bootui.cli.ci.CiCollection;
import io.github.jdubois.bootui.client.BootUiCatalog;
import io.github.jdubois.bootui.client.BootUiClient;
import io.github.jdubois.bootui.client.BootUiClientOptions;
import java.time.Duration;

public class ClientSmoke {

    public static void main(String[] args) {
        if (CiCollection.class.getName().isEmpty()) {
            throw new IllegalStateException("CiCollection missing from thin bootui-cli jar");
        }
        BootUiClientOptions options = new BootUiClientOptions(
                args[0], BootUiClientOptions.DEFAULT_API_PATH, null, Duration.ofSeconds(60));
        try (BootUiClient client = new BootUiClient(options)) {
            BootUiCatalog catalog = client.catalog();
            if (!catalog.enabled() || catalog.tools().isEmpty()) {
                throw new IllegalStateException("BootUI advertised no command-line tools: " + catalog);
            }
            System.out.println("BOOTUI_CLIENT_SMOKE tools=" + catalog.tools().size());
        }
    }
}
CLIENT_SMOKE
CLI_CLASSPATH="$(runtime_classpath "$CLI_SMOKE_DIR")"
if [[ "$CLI_CLASSPATH" != "com.julien-dubois.bootui:bootui-cli" ]]; then
  echo "::error::The published bootui-cli ${VERSION} POM must give a client consumer no dependency (picocli is optional), but its runtime classpath resolved:"
  printf '%s\n' "$CLI_CLASSPATH"
  exit 1
fi
consumer_mvn -q -f "$CLI_SMOKE_DIR/pom.xml" compile "${DEPENDENCY_PLUGIN}:copy-dependencies" \
  -DincludeScope=runtime -DoutputDirectory="$CLI_SMOKE_DIR/lib"
CLIENT_OUTPUT="$(java -cp "$CLI_SMOKE_DIR/target/classes:$CLI_SMOKE_DIR/lib/bootui-cli-${VERSION}.jar" \
  smoke.ClientSmoke "http://localhost:${MVC_PORT}")"
printf '%s\n' "$CLIENT_OUTPUT"
if ! grep -q '^BOOTUI_CLIENT_SMOKE tools=[1-9]' <<<"$CLIENT_OUTPUT"; then
  echo "::error::The bootui-cli ${VERSION} client did not read the application's tool catalog."
  exit 1
fi
if java -cp "$CLI_SMOKE_DIR/lib/bootui-cli-${VERSION}.jar" io.github.jdubois.bootui.cli.BootUiCli --version \
  >/dev/null 2>&1; then
  echo "::error::The thin bootui-cli ${VERSION} jar ran the command line on its own; picocli must not be in it."
  exit 1
fi
consumer_mvn -q -f "$CLI_SMOKE_DIR/pom.xml" "${DEPENDENCY_PLUGIN}:copy" \
  -Dartifact="com.julien-dubois.bootui:bootui-cli:${VERSION}:jar:all" -DoutputDirectory="$CLI_SMOKE_DIR/all"
CLI_ALL_JAR="$CLI_SMOKE_DIR/all/bootui-cli-${VERSION}-all.jar"
export BOOTUI_NO_UPDATE_CHECK=1
CLI_VERSION_OUTPUT="$(java -jar "$CLI_ALL_JAR" --version)"
if [[ "$CLI_VERSION_OUTPUT" != "bootui ${VERSION}" ]]; then
  echo "::error::java -jar bootui-cli-${VERSION}-all.jar --version printed '${CLI_VERSION_OUTPUT}', expected 'bootui ${VERSION}'."
  exit 1
fi
java -jar "$CLI_ALL_JAR" --help >/dev/null
CLI_TOOLS_OUTPUT="$(java -jar "$CLI_ALL_JAR" --url "http://localhost:${MVC_PORT}" --json tools)"
if [[ -z "$CLI_TOOLS_OUTPUT" ]] || ! grep -q '"tools"' <<<"$CLI_TOOLS_OUTPUT"; then
  echo "::error::java -jar bootui-cli-${VERSION}-all.jar tools did not list the application's tools:"
  printf '%s\n' "$CLI_TOOLS_OUTPUT"
  exit 1
fi
echo "CLI smoke test passed: the all jar runs, and the client works without picocli."
stop_app
echo "Spring MVC smoke test passed."

# ── 3/6: Spring WebFlux — bootui-spring-boot-starter with spring-boot-starter-webflux ──────────────────────
# The same starter as above. The application must stay REACTIVE on Netty: before 2.0, a servlet starter on a
# WebFlux application made Spring Boot pick SERVLET.
echo "=== Smoke test 3/6: Spring WebFlux (bootui-spring-boot-starter + spring-boot-starter-webflux) ==="
WEBFLUX_SMOKE_DIR="$WORK_DIR/spring-webflux"
create_spring_smoke_project "$WEBFLUX_SMOKE_DIR" "spring-boot-starter-webflux" "$WEBFLUX_PORT"
WEBFLUX_CLASSPATH="$(runtime_classpath "$WEBFLUX_SMOKE_DIR")"
forbid_on_classpath "Spring WebFlux" "$WEBFLUX_CLASSPATH" \
  jakarta.servlet:jakarta.servlet-api \
  org.apache.tomcat.embed:tomcat-embed-core \
  org.springframework:spring-webmvc \
  org.springframework.boot:spring-boot-starter-web \
  org.springframework.boot:spring-boot-starter-tomcat \
  org.springframework.boot:spring-boot-tomcat
run_spring_smoke "Spring WebFlux" "$WEBFLUX_SMOKE_DIR" "$WEBFLUX_PORT" REACTIVE org.springframework.boot.reactor.netty.NettyWebServer
stop_app
echo "Spring WebFlux smoke test passed."

# ── 4/6: Quarkus — bootui-quarkus + bootui-quarkus-deployment ───────────────────────────────────────────────
# Declaring the runtime artifact is enough: Quarkus build-time augmentation resolves bootui-quarkus-deployment
# through the extension's quarkus-extension.properties, so both coordinates are exercised. A clean augmentation
# is the bar; no HTTP server is started.
echo "=== Smoke test 4/6: Quarkus extension (bootui-quarkus + bootui-quarkus-deployment) ==="
QUARKUS_SMOKE_DIR="$WORK_DIR/quarkus"
mkdir -p "$QUARKUS_SMOKE_DIR/src/main/java"
cat > "$QUARKUS_SMOKE_DIR/pom.xml" <<QUARKUS_POM
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>smoke</groupId>
  <artifactId>bootui-quarkus-consumer-smoke</artifactId>
  <version>1</version>
  <properties>
    <maven.compiler.release>17</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>io.quarkus.platform</groupId>
        <artifactId>quarkus-bom</artifactId>
        <version>${QUARKUS_VERSION}</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>
    </dependencies>
  </dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>com.julien-dubois.bootui</groupId>
      <artifactId>bootui-quarkus</artifactId>
      <version>${VERSION}</version>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>io.quarkus.platform</groupId>
        <artifactId>quarkus-maven-plugin</artifactId>
        <version>${QUARKUS_VERSION}</version>
        <extensions>true</extensions>
        <executions>
          <execution>
            <goals>
              <goal>build</goal>
              <goal>generate-code</goal>
            </goals>
          </execution>
        </executions>
      </plugin>
    </plugins>
  </build>
</project>
QUARKUS_POM
consumer_mvn -f "$QUARKUS_SMOKE_DIR/pom.xml" package -Dmaven.test.skip=true
echo "Quarkus extension smoke test passed."

# The same baseline-built binaries resolve from the source under test on both Q4 baseline
# and minimum. The 4.0.0 BOM is published under io.quarkus, not io.quarkus.platform.
for platform in "$QUARKUS4_VERSION" 4.0.0; do
  QUARKUS4_SMOKE_DIR="$WORK_DIR/quarkus-4-$platform"
  mkdir -p "$QUARKUS4_SMOKE_DIR/src/main/java"
  python3 - "$QUARKUS_SMOKE_DIR/pom.xml" "$QUARKUS4_SMOKE_DIR/pom.xml" "$QUARKUS_VERSION" "$platform" <<'QUARKUS4_POM'
from pathlib import Path
import sys
source, destination, previous, platform = sys.argv[1:]
pom = Path(source).read_text(encoding="utf-8")
pom = pom.replace("<artifactId>bootui-quarkus</artifactId>", "<artifactId>bootui-quarkus-4</artifactId>")
pom = pom.replace("<maven.compiler.release>17</maven.compiler.release>", "<maven.compiler.release>21</maven.compiler.release>")
pom = pom.replace(f"<version>{previous}</version>", f"<version>{platform}</version>")
if platform == "4.0.0":
    pom = pom.replace("<groupId>io.quarkus.platform</groupId>", "<groupId>io.quarkus</groupId>")
Path(destination).write_text(pom, encoding="utf-8")
QUARKUS4_POM
  consumer_quarkus4_mvn -f "$QUARKUS4_SMOKE_DIR/pom.xml" package -Dmaven.test.skip=true
  echo "Quarkus 4 extension consumer passed on platform $platform."
done

echo "=== Compatibility: rejected Quarkus platform below the declared minimum ==="
QUARKUS_OLD_DIR="$WORK_DIR/quarkus-old"
mkdir -p "$QUARKUS_OLD_DIR/src/main/java"
sed "s|<version>${QUARKUS_VERSION}</version>|<version>3.32.4</version>|g" \
  "$QUARKUS_SMOKE_DIR/pom.xml" > "$QUARKUS_OLD_DIR/pom.xml"
if consumer_mvn -f "$QUARKUS_OLD_DIR/pom.xml" package -Dmaven.test.skip=true \
  > "$QUARKUS_OLD_DIR/rejected.log" 2>&1; then
  echo "::error::Quarkus below BootUI's declared minimum unexpectedly augmented."
  exit 1
fi
if ! grep -Fq 'BOOTUI-COMPAT-010' "$QUARKUS_OLD_DIR/rejected.log"; then
  echo "::error::Quarkus rejection did not include BootUI's compatibility diagnostic."
  cat "$QUARKUS_OLD_DIR/rejected.log"
  exit 1
fi

# ── 5/6: Java agent — bootui-agent ──────────────────────────────────────────────────────────────────────────
# The published POM must give a consumer no dependency: the bridge and Byte Buddy are shaded in and declared
# optional, and bootui-agent-bridge is never published, so the runtime classpath must hold the agent jar alone.
# The JVM then starts with it as its -javaagent, and the agent must report itself attached and dormant.
echo "=== Smoke test 5/6: Java agent (bootui-agent) ==="
AGENT_SMOKE_DIR="$WORK_DIR/agent"
mkdir -p "$AGENT_SMOKE_DIR"
cat > "$AGENT_SMOKE_DIR/pom.xml" <<AGENT_POM
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>smoke</groupId>
  <artifactId>bootui-agent-consumer-smoke</artifactId>
  <version>1</version>
  <packaging>pom</packaging>
  <dependencies>
    <dependency>
      <groupId>com.julien-dubois.bootui</groupId>
      <artifactId>bootui-agent</artifactId>
      <version>${VERSION}</version>
    </dependency>
  </dependencies>
</project>
AGENT_POM
consumer_mvn -f "$AGENT_SMOKE_DIR/pom.xml" \
  "${DEPENDENCY_PLUGIN}:copy-dependencies" \
  -DincludeScope=runtime \
  -DoutputDirectory="$AGENT_SMOKE_DIR/lib"
AGENT_JAR="$AGENT_SMOKE_DIR/lib/bootui-agent-${VERSION}.jar"
AGENT_CLASSPATH="$(ls -1 "$AGENT_SMOKE_DIR/lib")"
if [[ "$AGENT_CLASSPATH" != "bootui-agent-${VERSION}.jar" ]]; then
  echo "::error::The published bootui-agent ${VERSION} POM must give a consumer no compile or runtime dependency, but its runtime classpath resolved:"
  printf '%s\n' "$AGENT_CLASSPATH"
  exit 1
fi
AGENT_STDERR="$AGENT_SMOKE_DIR/stderr.txt"
# java -version prints to stderr, which also carries the agent's dormant line and, on HotSpot, a class-data-sharing
# warning because the agent appends itself to the bootstrap class path.
if ! java -javaagent:"$AGENT_JAR" -version 2> "$AGENT_STDERR"; then
  echo "::error::A JVM started with -javaagent:bootui-agent-${VERSION}.jar exited with a failure."
  cat "$AGENT_STDERR"
  exit 1
fi
cat "$AGENT_STDERR"
AGENT_DORMANT_LINE="[BootUI agent] BootUI agent ${VERSION} attached (javaagent); dormant until BootUI claims it"
if ! grep -Fxq -- "$AGENT_DORMANT_LINE" "$AGENT_STDERR"; then
  echo "::error::bootui-agent ${VERSION} did not report itself attached and dormant; expected: ${AGENT_DORMANT_LINE}"
  exit 1
fi
echo "Java agent smoke test passed."

echo "=== Smoke test 6/6: Plain Java (bootui-standalone) ==="
STANDALONE_SMOKE_DIR="$WORK_DIR/standalone"
mkdir -p "$STANDALONE_SMOKE_DIR/src/main/java/example"
cp "$REPOSITORY_ROOT/.github/scripts/fixtures/standalone/example/PlainJava.java" "$STANDALONE_SMOKE_DIR/src/main/java/example/"
cat > "$STANDALONE_SMOKE_DIR/pom.xml" <<STANDALONE_POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>smoke</groupId>
  <artifactId>plain-java-consumer</artifactId>
  <version>1</version>
  <properties>
    <maven.compiler.release>17</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencies>
    <dependency>
      <groupId>com.julien-dubois.bootui</groupId>
      <artifactId>bootui-standalone</artifactId>
      <version>${VERSION}</version>
    </dependency>
  </dependencies>
</project>
STANDALONE_POM
STANDALONE_CLASSPATH="$(runtime_classpath "$STANDALONE_SMOKE_DIR")"
while IFS= read -r dependency; do
  case "$dependency" in
    com.julien-dubois.bootui:bootui-standalone|com.julien-dubois.bootui:bootui-engine|\
    com.julien-dubois.bootui:bootui-ui|com.julien-dubois.bootui:bootui-cli) ;;
    io.micrometer:*|org.hdrhistogram:HdrHistogram|org.latencyutils:LatencyUtils|org.jspecify:jspecify|\
    com.tngtech.archunit:archunit|org.slf4j:slf4j-api) ;;
    *) echo "::error::Unexpected plain Java runtime dependency: $dependency"; exit 1 ;;
  esac
done <<<"$STANDALONE_CLASSPATH"
consumer_mvn -q -f "$STANDALONE_SMOKE_DIR/pom.xml" compile "${DEPENDENCY_PLUGIN}:copy-dependencies" \
  -DincludeScope=runtime -DoutputDirectory="$STANDALONE_SMOKE_DIR/lib"
(
  cd "$STANDALONE_SMOKE_DIR"
  export BOOTUI_HOME="$STANDALONE_SMOKE_DIR/home"
  unset BOOTUI_ENABLED BOOTUI_INSTANCES_DIR
  java -cp 'target/classes:lib/*' example.PlainJava disabled
  java -Dbootui.enabled=true -cp 'target/classes:lib/*' example.PlainJava "$CLI_ALL_JAR"
  javac -d host "$REPOSITORY_ROOT/.github/scripts/fixtures/standalone/example/AgentHost.java"
  java -Dbootui.enabled=true -Dbootui.allow-non-localhost=true \
    "-javaagent:$AGENT_JAR=standalone=$STANDALONE_SMOKE_DIR/lib" -cp host example.AgentHost refused
  java -Dbootui.enabled=true -Dbootui.standalone.base-package=example \
    "-javaagent:$AGENT_JAR=standalone=$STANDALONE_SMOKE_DIR/lib" -cp host example.AgentHost "$CLI_ALL_JAR"
  if compgen -G "$BOOTUI_HOME/instances/*.json" >/dev/null; then
    echo "::error::Plain Java left a discovery lease after close."
    exit 1
  fi
)
echo "Plain Java smoke test passed."

# Separate supported-line evidence from the current build baseline. These are consumer fixtures,
# not an exact-patch allowlist used by the runtime compatibility policy.
echo "=== Compatibility: supported Spring Boot 4.0 line (MVC) ==="
SPRING_40_MVC_DIR="$WORK_DIR/spring-40-mvc"
create_spring_smoke_project "$SPRING_40_MVC_DIR" "spring-boot-starter-web" "$MVC_PORT" "4.0.8"
run_spring_smoke "Spring Boot 4.0 MVC" "$SPRING_40_MVC_DIR" "$MVC_PORT" "SERVLET" \
  "org.springframework.boot.tomcat.TomcatWebServer"
stop_app

echo "=== Compatibility: supported Spring Boot 4.0 line (WebFlux) ==="
SPRING_40_WEBFLUX_DIR="$WORK_DIR/spring-40-webflux"
create_spring_smoke_project "$SPRING_40_WEBFLUX_DIR" "spring-boot-starter-webflux" "$WEBFLUX_PORT" "4.0.8"
run_spring_smoke "Spring Boot 4.0 WebFlux" "$SPRING_40_WEBFLUX_DIR" "$WEBFLUX_PORT" "REACTIVE" \
  "org.springframework.boot.reactor.netty.NettyWebServer"
stop_app

echo "=== Compatibility: supported Spring Boot 4.1 line (MVC) ==="
SPRING_41_MVC_DIR="$WORK_DIR/spring-41-mvc"
create_spring_smoke_project "$SPRING_41_MVC_DIR" "spring-boot-starter-web" "$MVC_PORT" "4.1.3"
run_spring_smoke "Spring Boot 4.1 MVC" "$SPRING_41_MVC_DIR" "$MVC_PORT" "SERVLET" \
  "org.springframework.boot.tomcat.TomcatWebServer"
stop_app

echo "=== Compatibility: supported Spring Boot 4.1 line (WebFlux) ==="
SPRING_41_WEBFLUX_DIR="$WORK_DIR/spring-41-webflux"
create_spring_smoke_project "$SPRING_41_WEBFLUX_DIR" "spring-boot-starter-webflux" "$WEBFLUX_PORT" "4.1.3"
run_spring_smoke "Spring Boot 4.1 WebFlux" "$SPRING_41_WEBFLUX_DIR" "$WEBFLUX_PORT" "REACTIVE" \
  "org.springframework.boot.reactor.netty.NettyWebServer"
stop_app

echo "=== Compatibility: rejected Spring Boot 3 generation ==="
SPRING_3_DIR="$WORK_DIR/spring-3"
create_spring_smoke_project "$SPRING_3_DIR" "spring-boot-starter-web" "$MVC_PORT" "3.5.0"
cat > "$SPRING_3_DIR/src/main/java/smoke/SmokeApplication.java" <<'SPRING_3_APPLICATION'
package smoke;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class SmokeApplication {
    public static void main(String[] args) {
        SpringApplication.run(SmokeApplication.class, args);
    }
}
SPRING_3_APPLICATION
consumer_mvn -q -f "$SPRING_3_DIR/pom.xml" -Dmaven.test.skip=true package
for mode in ON OFF AUTO; do
  rejection_log="$SPRING_3_DIR/rejected-${mode}.log"
  java -jar "$SPRING_3_DIR/target/spring-boot-starter-web-consumer-smoke-1.jar" \
    "--bootui.enabled=$mode" --spring.profiles.active=prod --spring.main.web-application-type=none \
    > "$rejection_log" 2>&1 &
  APP_PID=$!
  deadline=$(( SECONDS + 60 ))
  while kill -0 "$APP_PID" 2>/dev/null; do
    if (( SECONDS > deadline )); then
      stop_app
      echo "::error::Spring Boot 3 did not reject within 60 seconds ($mode)."
      cat "$rejection_log"
      exit 1
    fi
    sleep 1
  done
  if wait "$APP_PID"; then
    APP_PID=""
    echo "::error::Spring Boot 3 unexpectedly started with BootUI ($mode)."
    exit 1
  fi
  APP_PID=""
  if ! grep -Fq 'BOOTUI-COMPAT-001' "$rejection_log" \
    || ! grep -Fq 'APPLICATION FAILED TO START' "$rejection_log"; then
    echo "::error::Spring Boot 3 did not render BootUI's compatibility failure analysis ($mode)."
    cat "$rejection_log"
    exit 1
  fi
done
echo "Spring Boot 3 rejected with a rendered diagnostic, including OFF and production profiles."

# ── Where BootUI came from ──────────────────────────────────────────────────────────────────────────────────
# Together, the consumers above resolved every published coordinate, and only those: a parent POM, the agent
# bridge, or a pre-2.0 coordinate here means a consumer POM still points at an artifact that is not published.
# Each file must have been downloaded from the source under test (resolved_from_source_under_test).
BOOTUI_LOCAL="$LOCAL_REPO/com/julien-dubois/bootui"
RESOLVED_ARTIFACTS="$(find "$BOOTUI_LOCAL" -mindepth 1 -maxdepth 1 -type d -exec basename {} \; | sort)"
EXPECTED_ARTIFACTS="$(printf '%s\n' "${PUBLISHED_ARTIFACTS[@]}" | sort)"
if [[ "$RESOLVED_ARTIFACTS" != "$EXPECTED_ARTIFACTS" ]]; then
  echo "::error::The consumers resolved these BootUI artifacts:"
  printf '%s\n' "$RESOLVED_ARTIFACTS"
  echo "::error::expected exactly the published coordinates:"
  printf '%s\n' "$EXPECTED_ARTIFACTS"
  exit 1
fi
origin_errors=0
for artifact in "${PUBLISHED_ARTIFACTS[@]}"; do
  artifact_dir="$BOOTUI_LOCAL/$artifact/$VERSION"
  for file in "$artifact_dir"/*.pom "$artifact_dir"/*.jar; do
    [[ -e "$file" ]] || continue
    if ! resolved_from_source_under_test "$file"; then
      echo "::error::$(basename "$file") was not resolved from ${SOURCE_LABEL} (origin '${EXPECTED_ORIGIN}' or '${EXPECTED_ORIGIN_KEY}'):"
      cat "$artifact_dir/_remote.repositories" 2>/dev/null || echo "(no _remote.repositories)"
      origin_errors=$((origin_errors + 1))
    fi
  done
  if [[ ! -e "$artifact_dir/$artifact-$VERSION.pom" ]]; then
    echo "::error::No $artifact $VERSION POM was resolved."
    origin_errors=$((origin_errors + 1))
  fi
done
if (( origin_errors > 0 )); then
  exit 1
fi

rm -rf "$WORK_DIR"
echo "All BootUI ${VERSION} distribution smoke tests passed from ${SOURCE_LABEL} (Spring MVC, CLI and client, Spring WebFlux, Quarkus 3 and 4, Java agent, plain Java)."
