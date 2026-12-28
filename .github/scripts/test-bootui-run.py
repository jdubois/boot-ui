#!/usr/bin/env python3
"""Exercise the packaged `bootui run` on disposable, external consumers (POSIX).

First install the checkout's starter and agent into its worktree Maven repository and package bootui-cli:all.
Quarkus consumers also require the matching runtime and deployment modules in the same repository.
Gradle consumers use `gradle` on PATH. No changes to Maven or Gradle user settings are needed.

    python3 .github/scripts/test-bootui-run.py
    python3 .github/scripts/test-bootui-run.py --stack mvc --case smoke
    python3 .github/scripts/test-bootui-run.py --stack plain
    python3 .github/scripts/test-bootui-run.py --stack plain --build gradle --dsl kotlin
    python3 .github/scripts/test-bootui-run.py --case packaged  # hash a real pre-existing application jar
    python3 .github/scripts/test-bootui-run.py --version 4.0.8 --actuator both --case no-agent --case no-mcp
    python3 .github/scripts/test-bootui-run.py --build gradle --dsl groovy --stack mvc --case smoke
    python3 .github/scripts/test-bootui-run.py --build gradle --dsl kotlin --stack webflux --case smoke
    python3 .github/scripts/test-bootui-run.py --build gradle --case working-directory
    python3 .github/scripts/test-bootui-run.py --stack quarkus --case reload
    python3 .github/scripts/test-bootui-run.py --maven4 --stack quarkus --version 4.0.1
    python3 .github/scripts/test-bootui-run.py --maven4 --stack quarkus --case profile-selected
    python3 .github/scripts/test-bootui-run.py --build gradle --stack quarkus --version 3.40.2
    python3 .github/scripts/test-bootui-run.py --build gradle --stack quarkus --version 4.0.1 --case reload
"""

import argparse
from contextlib import suppress
from dataclasses import dataclass
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import tempfile
import time
import uuid
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
POM = ET.parse(ROOT / "pom.xml")
BOOTUI = POM.findtext("{*}version")
BASELINE = POM.findtext("{*}properties/{*}spring-boot.version")
CLI = ROOT / f"bootui-cli/target/bootui-cli-{BOOTUI}-all.jar"
HEAD = Path(os.environ.get("BOOTUI_MAVEN_REPO_LOCAL", ROOT / ".m2")).resolve()
TAIL = Path.home() / ".m2/bootui-tail"
PREFIX = "/orders"
UI = PREFIX + "/dev-console/"
API = PREFIX + "/diagnostics"
GRADLE_SENTINEL = "do-not-return-this-fixture-value"


@dataclass(frozen=True)
class Case:
    flags: tuple = ()
    properties: str = ""
    active: bool = True
    profiles: str = ""


CASES = {
    "short": Case(),
    "smoke": Case(),
    "packaged": Case(),
    "no-agent": Case(("--no-agent",), "bootui.agent.enabled=true"),
    "no-mcp": Case(("--no-mcp",), "bootui.mcp.enabled=ON"),
    "no-both": Case(("--no-agent", "--no-mcp"), "bootui.agent.enabled=true\nbootui.mcp.enabled=ON"),
    "app-off": Case(properties="bootui.agent.enabled=false\nbootui.mcp.enabled=OFF"),
    "app-auto": Case(properties="bootui.mcp.enabled=AUTO"),
    "existing": Case(),
    "devtools": Case(),
    "system-maven": Case(),
    "maven4-root": Case(),
    "profile-default": Case(("--no-mcp",), "bootui.mcp.enabled=ON"),
    "profile-selected": Case(),
    "spring-profile": Case(),
    "working-directory": Case(),
    "filtered-classpath": Case(),
    "late-agent-off": Case(),
    "profile-inactive": Case(active=False),
    "reload": Case(("--no-mcp",), "bootui.mcp.enabled=ON"),
    "fixed": Case(),
    "custom": Case(properties="bootui.enabled-profiles=work", profiles="work"),
    "off": Case(properties="bootui.enabled=OFF", active=False),
    "staging": Case(profiles="staging", active=False),
    "prod": Case(profiles="prod", active=False),
    "mixed": Case(profiles="dev,prod", active=False),
    "default-prod": Case(properties="spring.profiles.default=prod", active=False),
}
DEFAULT_CASES = ("smoke", "no-agent", "no-mcp", "no-both", "off", "devtools")

# Identify the actual bound server independently of BootUI's logs and discovery.
APPLICATION = """package example;

import java.lang.management.ManagementFactory;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@RestController
public class Orders {
    private final Environment env;

    public Orders(Environment env) {
        this.env = env;
    }

    public static void main(String[] args) {
        var app = SpringApplication.run(Orders.class, args);
        System.out.println("ORDERS_READY " + ProcessHandle.current().pid() + " "
                + app.getEnvironment().getRequiredProperty("local.server.port"));
    }

    @GetMapping("/ping")
    public Map<String, Object> ping() {
        return Map.of("name", env.getRequiredProperty("spring.application.name"),
                "workingDir", System.getProperty("user.dir"),
                "pid", ProcessHandle.current().pid(),
                "start", ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli(),
                "profiles", env.getActiveProfiles(),
                "agents", ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                        .filter(arg -> arg.startsWith("-javaagent:")).count());
    }
}
"""


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def maven_tool(project, name, maven4):
    tool = "mvn" if name == "system-maven" else "./mvnw"
    if tool == "./mvnw":
        for file in ("mvnw", "mvnw.cmd"):
            shutil.copy2(ROOT / file, project)
        shutil.copytree(ROOT / ".mvn/wrapper", project / ".mvn/wrapper")
        if maven4:
            wrapper = project / ".mvn/wrapper/maven-wrapper.properties"
            lines = [line for line in wrapper.read_text().splitlines()
                     if not line.startswith(("distributionUrl=", "distributionSha256Sum="))]
            lines.extend([
                "distributionUrl=https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/"
                "4.0.0-rc-7/apache-maven-4.0.0-rc-7-bin.zip",
                "distributionSha256Sum=6ef648cbd5d06c4669fb43256b2fd03954019d97ab4f42fdfaa0a2d46ede9f2e",
            ])
            write(wrapper, "\n".join(lines) + "\n")
    write(project / ".mvn/maven.config", f"-Dmaven.repo.local={HEAD}\n-Dmaven.repo.local.tail={TAIL}\n")
    return tool


def maven(project, version, dependencies, name, maven4):
    tool = maven_tool(project, name, maven4)
    entries = []
    for group, artifact, pin in dependencies:
        release = f"<version>{pin}</version>" if pin else ""
        optional = "<optional>true</optional>" if artifact in ("lombok", "spring-boot-devtools") else ""
        entries.append(f"<dependency><groupId>{group}</groupId><artifactId>{artifact}</artifactId>{release}{optional}</dependency>")
    configuration = ""
    if name == "spring-profile":
        config = project / ".mvn/maven.config"
        write(config, config.read_text() + "-Papplication\n")
    if name == "working-directory":
        configuration = """<configuration><workingDirectory>${project.build.directory}</workingDirectory></configuration>"""
    if name == "devtools":
        configuration = """<configuration><excludes><exclude>
          <groupId>org.projectlombok</groupId><artifactId>lombok</artifactId>
        </exclude></excludes></configuration>"""
    write(project / "pom.xml", f"""<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>{version}</version>
    <relativePath/>
  </parent>
  <groupId>example</groupId>
  <artifactId>orders</artifactId>
  <version>1</version>
  <properties><java.version>17</java.version></properties>
  <dependencies>{"".join(entries)}</dependencies>
  {'<profiles><profile><id>application</id>' if name == 'spring-profile' else ''}
  <build><plugins><plugin>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-maven-plugin</artifactId>
    {configuration}
  </plugin></plugins></build>
  {'</profile></profiles>' if name == 'spring-profile' else ''}
</project>
""")
    return [tool, "-B", "-ntp", "spring-boot:run"], [tool, "-B", "-ntp", "package"]


def gradle(project, version, dependencies, dsl, name):
    extension = ".gradle.kts" if dsl == "kotlin" else ".gradle"
    write(project / ("settings" + extension), 'rootProject.name = "orders"\n')
    write(project / "gradle.properties",
          f"org.gradle.daemon=false\norg.gradle.console=plain\nfixturePassword={GRADLE_SENTINEL}\n")
    entries = "\n".join(f'    implementation("{group}:{artifact}{":" + pin if pin else ""}")'
                        for group, artifact, pin in dependencies)
    customize = ""
    if name == "filtered-classpath":
        customize = ('tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") { classpath = classpath.filter { !it.name.startsWith("h2-") } }'
                     if dsl == "kotlin" else 'bootRun { classpath = classpath.filter { !it.name.startsWith("h2-") } }')
    if name == "working-directory":
        customize = ('tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") { workingDir("build") }'
                     if dsl == "kotlin" else 'bootRun { workingDir("build") }')
    write(project / ("build" + extension), f"""plugins {{
    id("java")
    id("org.springframework.boot") version "{version}"
}}
version = "1"
repositories {{
    maven {{
        url = uri("{HEAD.as_uri()}")
        content {{ includeGroup("com.julien-dubois.bootui") }}
    }}
    mavenCentral {{ content {{ excludeGroup("com.julien-dubois.bootui") }} }}
}}
dependencies {{
    implementation(platform("org.springframework.boot:spring-boot-dependencies:{version}"))
{entries}
}}
{customize}
""")
    return ["gradle", "bootRun"], ["gradle", "bootJar"]


def quarkus_gradle(project, version):
    write(project / "settings.gradle", 'rootProject.name = "orders"\n')
    write(project / "gradle.properties",
          f"org.gradle.daemon=false\norg.gradle.console=plain\nsystemProp.debug=false\nfixturePassword={GRADLE_SENTINEL}\n")
    write(project / "build.gradle", f"""plugins {{
    id 'java'
    id 'io.quarkus' version '{version}'
}}
repositories {{
    maven {{ url = uri('{HEAD.as_uri()}'); content {{ includeGroup('com.julien-dubois.bootui') }} }}
    mavenCentral {{ content {{ excludeGroup('com.julien-dubois.bootui') }} }}
}}
dependencies {{
    implementation enforcedPlatform('io.quarkus.platform:quarkus-bom:{version}')
    implementation 'io.quarkus:quarkus-rest-jackson'
}}
""")
    return ["gradle", "quarkusDev"], ["gradle", "quarkusBuild"]


def quarkus_maven(project, version, name, maven4):
    tool = maven_tool(project, name, maven4)
    extension = "bootui-quarkus-4" if version.startswith("4.") else "bootui-quarkus"
    installed = f"""<dependency><groupId>com.julien-dubois.bootui</groupId>
    <artifactId>{extension}</artifactId><version>{BOOTUI}</version></dependency>""" if name == "existing" else ""
    packaging = "<packaging>quarkus</packaging>" if name == "maven4-root" else ""
    executions = "" if packaging else """<executions><execution><goals>
        <goal>build</goal><goal>generate-code</goal><goal>generate-code-tests</goal>
      </goals></execution></executions>"""
    activation = ""
    if name == "profile-default":
        activation = "<activation><activeByDefault>true</activeByDefault></activation>"
    if name == "profile-selected":
        config = project / ".mvn/maven.config"
        write(config, config.read_text() + "-Papplication\n")
    profile = name.startswith("profile-")
    configuration = "<configuration><debug>false</debug></configuration>" if name == "profile-selected" else ""
    write(project / "pom.xml", f"""<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId><artifactId>orders</artifactId><version>1</version>
  {packaging}
  <properties>
    <maven.compiler.release>{21 if version.startswith("4.") else 17}</maven.compiler.release>
    <quarkus.platform.version>{version}</quarkus.platform.version>
    <debug>false</debug>
  </properties>
  <dependencyManagement><dependencies><dependency>
    <groupId>io.quarkus.platform</groupId><artifactId>quarkus-bom</artifactId>
    <version>${{quarkus.platform.version}}</version><type>pom</type><scope>import</scope>
  </dependency></dependencies></dependencyManagement>
  <dependencies><dependency>
    <groupId>io.quarkus</groupId><artifactId>quarkus-rest-jackson</artifactId>
  </dependency>{installed}</dependencies>
  {f'<profiles><profile><id>application</id>{activation}' if profile else ''}
  <build><plugins>
    <plugin>
      {configuration}
      <groupId>io.quarkus</groupId><artifactId>quarkus-maven-plugin</artifactId>
      <version>${{quarkus.platform.version}}</version><extensions>true</extensions>
      {executions}
    </plugin>
    <plugin><artifactId>maven-compiler-plugin</artifactId><version>3.16.0</version></plugin>
  </plugins></build>
  {'</profile></profiles>' if profile else ''}
</project>
""")
    return [tool, "-B", "-ntp", "quarkus:dev"], [tool, "-B", "-ntp", "package"]


def quarkus(project, args, name, app):
    port = 0
    if name == "fixed":
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            port = reservation.getsockname()[1]
        write(project / "src/main/java/example/Delay.java", """package example;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
@ApplicationScoped
public class Delay {
    void start(@Observes @Priority(5000) StartupEvent event) throws InterruptedException {
        Thread.sleep(1500);
    }
}
""")
    write(project / "src/main/resources/application.properties", f"""quarkus.application.name={app}
quarkus.http.host=127.0.0.1
quarkus.http.port={port}
quarkus.http.root-path={PREFIX}
quarkus.devservices.enabled=false
quarkus.test.continuous-testing=disabled
quarkus.console.enabled=false
bootui.path=/dev-console
bootui.api-path=/diagnostics
{CASES[name].properties}
""")
    write(project / "src/main/java/example/Orders.java", """package example;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import java.lang.management.ManagementFactory;
import java.util.Map;
import org.eclipse.microprofile.config.ConfigProvider;
@Path("/ping")
public class Orders {
    @GET
    public Map<String,Object> ping() {
        return Map.of("revision", 1, "name", ConfigProvider.getConfig().getValue("quarkus.application.name", String.class),
            "workingDir", System.getProperty("user.dir"),
            "pid", ProcessHandle.current().pid(),
            "start", ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli(),
            "profiles", java.util.List.of(),
            "agents", ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(arg -> arg.startsWith("-javaagent:") && arg.contains("bootui-agent")).count());
    }
}
""")
    if args.build == "maven":
        return quarkus_maven(project, args.version, name, args.maven4)
    return quarkus_gradle(project, args.version)


def fixture(project, args, stack, actuator, name, app):
    if stack == "quarkus":
        return quarkus(project, args, name, app)
    case = CASES[name]
    path = "server.servlet.context-path" if stack == "mvc" else "spring.webflux.base-path"
    source = APPLICATION
    if name == "late-agent-off":
        source = source.replace("@RestController", '@org.springframework.context.annotation.PropertySource("classpath:late.properties")\n@RestController')
        write(project / "src/main/resources/late.properties", "bootui.agent.enabled=false\n")
    if name == "filtered-classpath":
        source = source.replace("var app = SpringApplication.run", """
        if (Orders.class.getResource("/org/h2/Driver.class") != null) {
            throw new IllegalStateException("bootRun classpath exclusion lost");
        }
        var app = SpringApplication.run""")
    write(project / "src/main/java/example/Orders.java", source)
    write(project / "src/main/resources/application.properties", f"""spring.application.name={app}
server.address=127.0.0.1
server.port=0
{path}={PREFIX}
bootui.path=/dev-console
bootui.api-path=/diagnostics
{case.properties}
""" + (f"spring.profiles.active={case.profiles}\n" if case.profiles else ""))
    web = "webmvc" if stack == "mvc" else "webflux"
    deps = [("org.springframework.boot", "spring-boot-starter-" + web, None)]
    if actuator:
        deps.append(("org.springframework.boot", "spring-boot-starter-actuator", None))
    if name == "existing":
        deps.append(("com.julien-dubois.bootui", "bootui-spring-boot-starter", BOOTUI))
    if name == "devtools":
        deps.append(("org.springframework.boot", "spring-boot-devtools", None))
    if args.build == "maven":
        if name == "devtools":
            deps.append(("org.projectlombok", "lombok", None))
        return maven(project, args.version, deps, name, args.maven4)
    if name == "filtered-classpath":
        deps.append(("com.h2database", "h2", None))
    return gradle(project, args.version, deps, args.dsl, name)


def snapshot(project):
    # Ignore compiler/cache output but never ignore a packaged application or a new client configuration.
    def tracked(path):
        relative = path.relative_to(project)
        return relative.parts[0] not in {"build", "target", ".gradle", ".kotlin"} or (
            relative.parent in (Path("target"), Path("build/libs")) and path.suffix == ".jar")

    return {p.relative_to(project): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in project.rglob("*") if tracked(p) and p.is_file()}


def request(port, path, payload=None, statuses=(200,)):
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        if payload is None:
            conn.request("GET", path)
        else:
            conn.request("POST", path, json.dumps(payload), {"Content-Type": "application/json"})
        response = conn.getresponse()
        body = response.read()
        require(response.status in statuses, f"{path}: unexpected HTTP {response.status}: {body[:250]!r}")
        return body
    finally:
        conn.close()


def verify_mcp(port, enabled, veto):
    def check():
        status = json.loads(request(port, API + "/mcp-server"))
        require(status["enabled"] is enabled, f"MCP enabled={status['enabled']}, expected {enabled}")
        reply = json.loads(request(port, API + "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"}))
        require(reply["id"] == 1 and reply["jsonrpc"] == "2.0", "Not an MCP JSON-RPC response")
        if enabled:
            tools = {t["name"] for t in reply["result"]["tools"]}
            require("get_overview" in tools, "Missing MCP overview")
            return tools
        require(reply["error"]["code"] == -32000, "Expected disabled MCP transport")

    tools = check()
    if veto:
        request(port, API + "/mcp-server/toggle", {"enabled": True}, (200, 400, 403, 409))
        check()
    return tools


def verify_build(port, args, name, project, mcp):
    maven = args.build == "maven"
    panels = {panel["id"]: panel for panel in json.loads(request(port, API + "/panels"))["panels"]}
    require(panels["build"]["available"] is maven, "Maven Dashboard availability does not match the project")
    require(panels["build-advisor"]["available"]
            and panels["build-advisor"]["title"] == ("Maven Build" if maven else "Gradle Build"),
            "Wrong build advisor for the launched project")
    cli = {tool["name"] for tool in json.loads(request(port, API + "/cli"))["tools"]}
    for tools in (cli, mcp):
        if tools is not None:
            require(("get_build_report" in tools) is maven, "Incorrect Maven Dashboard tool availability")
            require({"build_advisor_scan", "get_build_advisor_report", "get_build_advisor_rule_violations"} <= tools,
                    "Missing build advisor tools")
    advisor = json.loads(request(port, API + "/build-advisor"))
    require(advisor["scan"]["status"] == "NOT_SCANNED", "Build checks ran on page load")
    workspace = advisor["workspace"]
    require(workspace["tool"] == args.build.upper()
            and workspace["checkoutId"] == hashlib.sha256(str(project.resolve()).encode()).hexdigest()[:12],
            "Build advisor does not point at the launched checkout")
    if maven:
        history = json.loads(request(port, API + "/build"))
        require(history["available"] and history["builds"], "Missing Maven recording")
        current = history["builds"][0]
        require(current["status"] == "RUNNING" and current["modules"] and current["executions"],
                "Missing live Maven module/goal evidence")
        require(current["mavenVersion"].startswith("4." if args.maven4 else "3.") or name == "system-maven",
                "Unexpected observed Maven version")
        require(workspace == history["workspace"], "Maven panels selected different workspaces")
        require(workspace["buildFile"] == workspace["pom"] == "pom.xml", "Wrong Maven build file")
        return

    build_file = "build.gradle.kts" if args.dsl == "kotlin" else "build.gradle"
    require(workspace["buildFile"] == build_file and workspace["pom"] is None and workspace["historyId"] is None,
            "Gradle workspace must identify the build script without Maven history")
    reason = panels["build"]["unavailableReason"]
    require(json.loads(request(port, API + "/build", statuses=(409,)))["error"] == reason,
            "Direct Maven Dashboard rejection differs from the manifest")
    request(port, API + "/cli/tools/get_build_report", {}, (404,))
    if name != "smoke":
        return

    summary = json.loads(request(port, API + "/cli/tools/build_advisor_scan", {}))
    report = json.loads(request(port, API + "/build-advisor"))
    require(report["scan"]["status"] in ("SCANNED", "PARTIAL") and report["workspace"] == workspace,
            "Gradle scan did not retain the launched checkout")
    require("rules" not in summary and report["rules"] and summary["findingsFound"] == report["violationsFound"]
            and summary["tipCount"] == sum(rule["status"] == "TIP" for rule in report["rules"]),
            "Gradle scan summary does not match the cached report")
    confidence = {rule["id"]: rule["heuristic"] for rule in report["results"]}
    require(all(row["heuristic"] == confidence[row["id"]] for row in summary["topFindings"]),
            "Compact Gradle findings lost their heuristic flag")
    require(GRADLE_SENTINEL not in json.dumps([summary, report]) and str(project.resolve()) not in json.dumps(report),
            "Build advisor exposed a property value or absolute path")
    require(json.loads(request(port, API + "/cli/tools/get_build_advisor_report", {})) == report,
            "CLI did not return the cached Gradle report")
    if mcp is not None:
        reply = json.loads(request(port, API + "/mcp", {"jsonrpc": "2.0", "id": 2, "method": "tools/call",
                                                       "params": {"name": "get_build_advisor_report", "arguments": {}}}))
        require(json.loads(reply["result"]["content"][0]["text"]) == report,
                "MCP did not return the cached Gradle report")
        error = json.loads(request(port, API + "/mcp", {"jsonrpc": "2.0", "id": 3, "method": "tools/call",
                                                       "params": {"name": "get_build_report"}}))["error"]
        require(error["code"] == -32602 and error["data"]["reason"] == reason,
                "MCP did not reject Maven history with the manifest reason")
    scan_id = summary["violationDetails"]["scanId"]
    require(scan_id and scan_id == report["violationDetails"]["scanId"], "Wrong cached Gradle scan")
    finding = next((rule for rule in summary["topFindings"] if rule["id"] == "BUILD-CONFIG-104"), None)
    require(finding, "The Gradle properties fixture was not detected")
    page = json.loads(request(port, API + f"/build-advisor/rules/{finding['id']}/violations?scanId={scan_id}&limit=1"))
    require(page["scanId"] == scan_id and page["violationCount"] == finding["count"] and len(page["violations"]) == 1
            and GRADLE_SENTINEL not in json.dumps(page), "Inconsistent Gradle violation page")


def verify_console(port, ping, args, stack, name, project, env):
    case = CASES[name]
    shell = request(port, UI)
    asset = re.search(rb"assets/[\w.-]+\.js", shell)
    require(b"<title>BootUI</title>" in shell and b'id="app"' in shell and asset, "Missing BootUI shell")
    script = request(port, UI + asset.group().decode())
    require(script and b"<title>BootUI</title>" not in script, "Expected bundled JavaScript")
    overview = json.loads(request(port, API + "/overview"))
    expected = {
        "serverPort": port, "applicationName": ping["name"],
        "frameworkVersion": args.version, "bootUiVersion": BOOTUI,
    }
    if stack != "quarkus":
        expected.update(activeProfiles=ping["profiles"], webApplicationType="SERVLET" if stack == "mvc" else "REACTIVE")
    for key, value in expected.items():
        require(overview[key] == value, f"overview.{key}: {overview[key]!r}, expected {value!r}")
    require(overview["activation"]["localhostOnly"] and overview["activation"]["enabled"], "Unsafe activation")
    run = overview["run"]
    origin = f"http://localhost:{port}"
    lease = Path(env["BOOTUI_HOME"]) / "instances" / (run["instanceId"] + ".json")
    identity = json.loads(lease.read_text())
    require(identity["pid"] == ping["pid"] and identity["processStartEpochMillis"] == ping["start"]
            and identity["runId"] == run["runId"] and identity["instanceId"] == run["instanceId"]
            and identity["baseUrl"] == origin and identity["apiPath"] == API, "Wrong application lease")
    result = subprocess.run(["java", "-jar", CLI, "--url", origin, "--api-path", API, "overview", "--json"],
                            cwd=project, env=env, check=True, stdout=subprocess.PIPE, timeout=30)
    require(json.loads(result.stdout)["run"] == run, "Packaged CLI reached another run")
    agent = json.loads(request(port, API + "/java-agent"))
    if "--no-agent" in case.flags:
        require(not ping["agents"] and agent["state"] in ("NOT_ATTACHED", "DISABLED"), "Agent veto failed")
    elif name == "late-agent-off":
        require(agent["state"] == "DISARMED", f"Late application veto did not disarm the early claim: {agent['state']}")
    elif name == "app-off":
        require(agent["state"] in ("NOT_ATTACHED", "DORMANT", "DISABLED"), "Application disabled agent claims")
    else:
        require(ping["agents"] == 1 and agent["state"] == "ARMED" and agent["agentVersion"] == BOOTUI,
                f"Expected one armed {BOOTUI} agent, got {agent['state']}")
    veto = "--no-mcp" in case.flags
    mcp = verify_mcp(port, not veto and name not in ("app-off", "app-auto"), veto)
    verify_build(port, args, name, project, mcp)


def ready(log, process, timeout, name, ordinary, stack):
    deadline = time.monotonic() + timeout
    case = CASES[name]
    while time.monotonic() < deadline:
        require(process.poll() is None, f"Exited during launch ({process.returncode})")
        text = re.sub(r"\x1b\[[0-9;]*m", "", log.read_text(errors="replace"))
        match = re.search(r"^ORDERS_READY (\d+) (\d+)\n", text, re.M)
        if match:
            pid, port = map(int, match.groups())
        elif stack == "quarkus" and (address := re.search(r"Listening on: http://127\.0\.0\.1:(\d+)", text)):
            port = int(address[1])
            pid = json.loads(request(port, PREFIX + "/ping"))["pid"]
        else:
            time.sleep(0.2)
            continue
        if port:
            origin = f"http://localhost:{port}"
            if ordinary:
                return pid, port
            if not case.active and "BootUI is inactive" in text:
                require(not re.search(r"^Console: ", text, re.M), "Advertised an inactive console")
                return pid, port
            consoles = re.findall(r"^Console: (\S+).*\n", text, re.M)
            if case.active and consoles:
                require(consoles == [origin + UI], f"Unexpected console URL(s): {consoles}")
                agent = "--no-agent" not in case.flags and name not in ("app-off", "late-agent-off")
                mcp = "--no-mcp" not in case.flags and name not in ("app-off", "app-auto")
                if (bool(re.search(r"^Java agent: ARMED", text, re.M)) == agent
                        and re.findall(r"^MCP: enabled at (\S+).*\n", text, re.M)
                        == ([origin + API + "/mcp"] if mcp else [])):
                    return pid, port
        time.sleep(0.2)
    raise AssertionError(f"Startup or verified launch banner timed out after {timeout}s")


def alive(pid):
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False


def launch(command, project, env, args, stack, actuator, name, app, ordinary):
    log = project.parent / ("ordinary.log" if ordinary else "run.log")
    with log.open("wb") as out:
        process = subprocess.Popen(command, cwd=project, env=env, stdout=out, stderr=subprocess.STDOUT,
                                   start_new_session=True)
    try:
        if stack == "quarkus" and name == "off" and not ordinary:
            require(process.wait(timeout=args.timeout) != 0, "Expected a refused launch")
            text = log.read_text(errors="replace")
            require("Quarkus launch refused" in text and "Console: " not in text, "Expected a local policy refusal")
            return
        pid, port = ready(log, process, args.timeout, name, ordinary, stack)
        ping = json.loads(request(port, PREFIX + "/ping"))
        case = CASES[name]
        profiles = case.profiles.split(",") if case.profiles else []
        require(ping["name"] == app and ping["pid"] == pid and ping["profiles"] == profiles,
                f"Wrong consumer or profiles: {ping}")
        if stack == "quarkus" and args.build == "maven":
            require(Path(ping["workingDir"]).samefile(project), "Quarkus did not start in the application directory")
        if name == "working-directory":
            working_dir = project / ("target" if args.build == "maven" else "build")
            require(Path(ping["workingDir"]).samefile(working_dir), "Spring did not use the configured working directory")
        if actuator:
            require(json.loads(request(port, PREFIX + "/actuator/health"))["status"] == "UP", "Unhealthy app")
        elif ordinary and name != "existing" and stack != "quarkus":
            request(port, PREFIX + "/actuator/health", statuses=(404,))
        if ordinary and stack == "quarkus" and name == "existing":
            request(port, UI)
            verify_mcp(port, False, False)
            require(ping["agents"] == 0, "Agent persisted on ordinary launch")
        elif ordinary or not case.active:
            for path in (UI, API + "/overview", API + "/cli", API + "/java-agent", PREFIX + "/bootui/"):
                request(port, path, statuses=(404,))
            request(port, API + "/mcp", {"jsonrpc": "2.0", "id": 1, "method": "tools/list"}, (404,))
            if ordinary:
                require(ping["agents"] == 0, "Agent persisted on ordinary launch")
        else:
            verify_console(port, ping, args, stack, name, project, env)
            if name == "reload":
                source = project / "src/main/java/example/Orders.java"
                original = source.read_text()
                try:
                    write(source, original.replace('"revision", 1', '"revision", 2'))
                    deadline = time.monotonic() + 30
                    while time.monotonic() < deadline:
                        changed = json.loads(request(port, PREFIX + "/ping"))
                        if changed["revision"] == 2:
                            break
                        time.sleep(0.5)
                    require(changed["revision"] == 2 and changed["pid"] == pid, "Expected a live code reload")
                    verify_console(port, changed, args, stack, name, project, env)
                finally:
                    write(source, original)
            if name == "devtools":
                # The acknowledgement must not trigger a restart in a watched classpath directory.
                time.sleep(3)
                require(json.loads(request(port, PREFIX + "/ping")) == ping, "Unexpected DevTools restart")
                require(log.read_text(errors="replace").count("ORDERS_READY ") == 1, "DevTools restarted the app")

        # Signal only the CLI so killing its entire group cannot mask a leaked application JVM.
        require(process.poll() is None, "Launcher exited before Ctrl+C")
        if ordinary:
            os.killpg(process.pid, signal.SIGINT)
        else:
            process.send_signal(signal.SIGINT)
        process.wait(timeout=30)
        deadline = time.monotonic() + 10
        while alive(pid) and time.monotonic() < deadline:
            time.sleep(0.1)
        require(not alive(pid), f"Application PID {pid} survived Ctrl+C")
        with socket.socket() as probe:
            probe.settimeout(1)
            require(probe.connect_ex(("127.0.0.1", port)) != 0, f"Port {port} still listening")
    except BaseException:
        print(log.read_text(errors="replace")[-6000:], flush=True)
        with suppress(ProcessLookupError):
            os.killpg(process.pid, signal.SIGTERM)
        with suppress(subprocess.TimeoutExpired):
            process.wait(timeout=5)
        with suppress(ProcessLookupError):
            os.killpg(process.pid, signal.SIGKILL)
        process.wait(timeout=5)
        raise


def exercise(args, stack, actuator, name):
    label = f"{args.build} {args.version} {stack} actuator={actuator} {name}"
    print(f"Testing {label}", flush=True)
    with tempfile.TemporaryDirectory(prefix="bootui consumer ", dir=Path.home()) as directory:
        project = Path(directory) / "orders"
        app = "orders-" + uuid.uuid4().hex
        ordinary, package = fixture(project, args, stack, actuator, name, app)
        if name == "maven4-root":
            pom = project / "pom.xml"
            model = pom.read_text().replace(
                '<project xmlns="http://maven.apache.org/POM/4.0.0">',
                '<project xmlns="http://maven.apache.org/POM/4.1.0" root="true">',
            ).replace("<modelVersion>4.0.0</modelVersion>", "<modelVersion>4.1.0</modelVersion>")
            write(pom, model)
            # The project and its alternate POM must resolve the same head even when their roots differ.
            relative_head = os.path.relpath(HEAD, project)
            write(project / ".mvn/maven.config",
                  f"-Dmaven.repo.local=${{session.rootDirectory}}/{relative_head}\n-Dmaven.repo.local.tail={TAIL}\n")
        env = {key: value for key, value in os.environ.items() if not key.startswith(("BOOTUI_", "SPRING_"))}
        env["BOOTUI_HOME"] = str(project.parent / "home")
        env["QUARKUS_ANALYTICS_DISABLED"] = "true"
        if args.maven4:
            version = subprocess.check_output(["./mvnw", "--version"], cwd=project, env=env, timeout=args.timeout)
            require(b"Apache Maven 4.0.0-rc-7" in version, "The consumer did not use the pinned Maven 4 wrapper")
        if name == "packaged":
            subprocess.run(package, cwd=project, env=env, check=True, timeout=args.timeout)
            require((project / ("target" if args.build == "maven" else "build/libs") / "orders-1.jar").is_file(),
                    "Missing pre-existing packaged application")
        before = snapshot(project)
        if name == "profile-inactive":
            result = subprocess.run(["java", "-jar", CLI, "run"], cwd=project, env=env, timeout=args.timeout,
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
            require(result.returncode == 1 and "activate its Maven profile" in result.stdout, result.stdout[-2000:])
            require(not (project / "target").exists() and snapshot(project) == before, "Inactive profile changed the project")
            print(f"Passed {label}", flush=True)
            return
        for plain, command in ((False, ["java", "-jar", CLI, "run", *CASES[name].flags]), (True, ordinary)):
            launch(command, project, env, args, stack, actuator, name, app, plain)
            if not plain and stack == "quarkus" and args.build == "maven" and name != "packaged":
                require(not (project / "target").exists(), "The temporary Maven project wrote into the real target")
            after = snapshot(project)
            changes = [str(p) for p in before.keys() | after.keys() if before.get(p) != after.get(p)]
            require(not changes, f"Consumer files changed: {changes}")
    print(f"Passed {label}", flush=True)


def plain_java(args, case):
    """No framework dependencies, launcher changes, or app-owned HTTP port."""
    print(f"Testing plain Java {args.build} {args.dsl} {case}", flush=True)
    with tempfile.TemporaryDirectory(prefix="bootui plain ") as folder:
        project = Path(folder) / "orders"
        write(project / "src/main/java/demo/Orders.java", """package demo;
import java.nio.file.*;
public class Orders extends OrderJob {
    static { System.setProperty("orders.initialized", "true"); }
}
class OrderJob {
    public static void main(String[] args) throws Exception {
        if (!Boolean.getBoolean("orders.initialized")) throw new AssertionError("Main class was not initialized");
        var loader = Orders.class.getClassLoader();
        if (loader != Thread.currentThread().getContextClassLoader()
                || loader.getResource("io/github/jdubois/bootui/standalone/BootUi.class") != null)
            throw new AssertionError("Console classpath leaked");
        if (!java.util.Arrays.equals(args, new String[]{"two words", "--app-option"}))
            throw new AssertionError("Main arguments were not preserved");
        boolean agent = loader.getResource("io/github/jdubois/bootui/agent/bridge/AgentBridge.class") != null;
        System.out.println("HOST " + ProcessHandle.current().pid() + " agent=" + agent);
        if (System.getenv("PLAIN_SHORT") == null)
            for (int i=0; i<1200 && !Files.exists(Path.of("../stop")); i++) Thread.sleep(100);
    }
}
""")
        if args.build == "maven":
            maven_tool(project, case, args.maven4)
            write(project / "pom.xml", """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId><artifactId>orders</artifactId><version>1</version>
  <properties><maven.compiler.release>17</maven.compiler.release></properties>
  <build><plugins><plugin>
    <groupId>org.codehaus.mojo</groupId><artifactId>exec-maven-plugin</artifactId><version>3.5.0</version>
    <configuration><mainClass>demo.Orders</mainClass>
      <arguments><argument>two words</argument><argument>--app-option</argument></arguments>
    </configuration>
  </plugin></plugins></build>
</project>
""")
        else:
            ext = ".gradle.kts" if args.dsl == "kotlin" else ".gradle"
            write(project / ("settings" + ext), 'rootProject.name = "orders"\n')
            write(project / ("build" + ext), f"""plugins {{ id("application") }}
repositories {{
    maven {{ url = uri("{HEAD.as_uri()}"); content {{ includeGroup("com.julien-dubois.bootui") }} }}
    mavenCentral {{ content {{ excludeGroup("com.julien-dubois.bootui") }} }}
}}
application {{ mainClass.set("demo.Orders") }}
tasks.withType(JavaExec::class.java).configureEach {{ args("two words", "--app-option") }}
""".replace("JavaExec::class.java", "JavaExec" if args.dsl == "groovy" else "JavaExec::class.java"))
        home = project.parent / "home"
        env = {k: v for k, v in os.environ.items() if not k.startswith("BOOTUI_")}
        env.update(BOOTUI_HOME=str(home), BOOTUI_PATH=UI.rstrip("/"), BOOTUI_API_PATH=API,
                   BOOTUI_STANDALONE_APPLICATION_NAME="orders", BOOTUI_NO_UPDATE_CHECK="1")
        flags = CASES[case].flags
        if case == "short":
            env["PLAIN_SHORT"] = "1"
        if case == "off":
            env["BOOTUI_ENABLED"] = "OFF"
        if case in ("no-both", "no-mcp", "no-agent"):
            env["BOOTUI_MCP_ENABLED"] = "ON"
        before = snapshot(project)
        log = project.parent / "launch.log"
        with log.open("wb") as stream:
            child = subprocess.Popen(["java", "-jar", CLI, "run", *flags], cwd=project, env=env, stdout=stream,
                                     stderr=subprocess.STDOUT, start_new_session=True)
        try:
            if case == "short":
                require(child.wait(timeout=args.timeout) == 0, log.read_text(errors="replace")[-2400:])
                require("HOST " in log.read_text(), "Project main never ran")
                require(not list(home.glob("instances/*.json")), "Short launch left a lease")
                require(snapshot(project) == before, "Short launch changed project files")
                print(f"Passed plain Java {args.build} {args.dsl} {case}", flush=True)
                return
            end = time.monotonic() + args.timeout
            while time.monotonic() < end:
                text = log.read_text(errors="replace")
                host = re.search(r"HOST (\d+) agent=(true|false)", text)
                api = re.search(r"API: http://127\.0\.0\.1:(\d+)" + API + r" \(instance (\w+)\)", text)
                if host and (api or "BootUI is inactive." in text):
                    break
                require(child.poll() is None, text[-3000:])
                time.sleep(.1)
            else:
                raise AssertionError(log.read_text(errors="replace")[-3000:])
            require((host[2] == "true") == ("--no-agent" not in flags), "Unexpected agent state")
            if case == "off":
                require(not api and not list(home.glob("instances/*.json")), "Explicit OFF was overridden")
            else:
                require(api and f"Console: http://127.0.0.1:{api[1]}{UI}" in text, text[-2000:])
                lease = json.loads((home / "instances" / (api[2]+".json")).read_text())
                require(lease["pid"] == int(host[1]) and lease["framework"] == "Plain Java", "Wrong JVM")
                require(b'id="app"' in request(int(api[1]), UI), "Missing shell")
                verify_mcp(int(api[1]), case == "no-agent", "--no-mcp" in flags)
                output = subprocess.check_output(["java", "-jar", CLI, "--app", "orders", "threads", "--limit", "1",
                                                  "--json"], env=env, cwd=project, timeout=30)
                require(len(json.loads(output)["threads"]) == 1, "Live CLI read failed")
            (project.parent / "stop").touch()
            require(child.wait(timeout=30) == 0, log.read_text(errors="replace")[-2000:])
            require(not list(home.glob("instances/*.json")), "Lease survived plain Java shutdown")
            require(snapshot(project) == before, "Plain Java launch changed project inputs or packaged artifacts")
        finally:
            if child.poll() is None:
                child.terminate()
                child.wait(timeout=15)
    print(f"Passed plain Java {args.build} {args.dsl} {case}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--build", choices=("maven", "gradle"), default="maven")
    parser.add_argument("--maven4", action="store_true", help="Use the pinned Maven 4 wrapper in disposable consumers only")
    parser.add_argument("--dsl", choices=("groovy", "kotlin"), default="groovy")
    parser.add_argument("--version", help="Framework version (defaults to the repository baseline)")
    parser.add_argument("--stack", choices=("mvc", "webflux", "both", "quarkus", "plain"), default="both")
    parser.add_argument("--actuator", choices=("yes", "no", "both", "auto"), default="auto",
                        help="auto: MVC with Actuator, WebFlux without")
    parser.add_argument("--case", choices=CASES, action="append", help="repeatable; default: " + ", ".join(DEFAULT_CASES))
    parser.add_argument("--timeout", type=int, default=300, help="seconds per launch")
    args = parser.parse_args()
    if args.stack == "plain":
        require(CLI.is_file(), f"Package the CLI first: missing {CLI}")
        for case in args.case or ("smoke", "no-both", "no-agent", "off", "short"):
            require(case in {"smoke", "no-both", "no-agent", "no-mcp", "off", "short"}, "Unsupported plain Java case")
            plain_java(args, case)
        return
    require("short" not in (args.case or []), "Short jobs require --stack plain")
    if any(name.startswith("profile-") for name in (args.case or [])):
        require(args.stack == "quarkus" and args.build == "maven", "Profile cases require Quarkus with Maven")
    if args.maven4:
        require(args.build == "maven" and "system-maven" not in (args.case or []), "--maven4 requires the Maven wrapper")
    else:
        require("maven4-root" not in (args.case or []), "Use --maven4 to exercise Maven 4.1.0 POMs")
    if args.stack == "quarkus":
        args.version = args.version or POM.findtext("{*}properties/{*}quarkus.platform.version")
        require(args.dsl == "groovy" and args.actuator == "auto", "Quarkus fixtures use Maven or Groovy Gradle")
        require(re.fullmatch(r"[34]\.[0-9]+\.[0-9]+(?:\.[0-9]+)?", args.version), "Specify --version for Quarkus")
        args.case = args.case or ["smoke", "no-both", "fixed", "reload", "off"]
        supported = {"smoke", "fixed", "reload", "no-both", "no-mcp", "no-agent", "app-off", "app-auto", "off"}
        if args.build == "maven":
            supported.update({"existing", "system-maven", "packaged", "maven4-root",
                              "profile-default", "profile-selected", "profile-inactive"})
        require(set(args.case) <= supported, "Unsupported Quarkus case")
    else:
        args.version = args.version or BASELINE
        require("spring-profile" not in (args.case or []) or args.build == "maven", "Spring profile case requires Maven")
        require("filtered-classpath" not in (args.case or []) or args.build == "gradle", "Filtered classpath case requires Gradle")
        require(not {"fixed", "reload"}.intersection(args.case or []), "Use --case devtools for Spring Boot")
        require(re.fullmatch(r"4\.[0-9]+\.[0-9]+(?:[.-][A-Za-z0-9.-]+)?", args.version), "Expected Spring Boot 4.x")
    require(CLI.is_file(), f"Package the CLI first: missing {CLI}")
    require(os.name == "posix", "This test requires POSIX process groups and SIGINT")
    if args.build == "gradle":
        require(shutil.which("gradle"), "Put Gradle on PATH")
        require("system-maven" not in (args.case or []), "Use --build maven for system-maven")
    for stack in ("mvc", "webflux") if args.stack == "both" else (args.stack,):
        modes = {"auto": (stack == "mvc",), "yes": (True,), "no": (False,), "both": (True, False)}
        for actuator in modes[args.actuator]:
            for name in args.case or DEFAULT_CASES:
                exercise(args, stack, actuator, name)


if __name__ == "__main__":
    main()
