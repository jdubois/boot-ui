#!/usr/bin/env python3
"""Container-mode helpers for running a pre-built Spring Boot 4 archive in the BootUI GitHub Action."""

import glob
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

sys.dont_write_bytecode = True

ENV_NAME = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")
STABLE_VERSION = re.compile(r"^(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)$")
HEX_SHA = re.compile(r"^[0-9a-f]{40}$")
PROPERTIES_LAUNCHER_ENTRY = "org/springframework/boot/loader/launch/PropertiesLauncher.class"
DEFAULT_IMAGE_REPO = "jdubois/bootui-spring-runner"
LAST_WITHOUT_CI = (2, 3, 0)

BOOTUI_GROUPS = frozenset({"com.julien-dubois.bootui", "io.github.jdubois.bootui"})
BOOTUI_RUNTIME_ARTIFACTS = frozenset({"bootui-spring-boot-starter", "bootui-quarkus", "bootui-quarkus-4"})

RESERVED_CONTAINER_VARS = frozenset({
    "_JAVA_OPTIONS",
    "CLASSPATH",
    "GRADLE_OPTS",
    "HOME",
    "HOSTNAME",
    "JAVA_HOME",
    "JAVA_OPTS",
    "JAVA_TOOL_OPTIONS",
    "JDK_JAVA_OPTIONS",
    "JRE_HOME",
    "LD_LIBRARY_PATH",
    "LD_PRELOAD",
    "LOGNAME",
    "MAVEN_OPTS",
    "OLDPWD",
    "PATH",
    "PWD",
    "SHELL",
    "SPRING_APPLICATION_JSON",
    "TEMP",
    "TMP",
    "TMPDIR",
    "USER",
})

BLOCKED_PREFIXES = (
    "ACTIONS_",
    "BOOTUI_",
    "GITHUB_",
    "RUNNER_",
)

BLOCKED_RELAXED_KEYS = frozenset({
    "BOOTUIALLOWEDHOSTS",
    "BOOTUIALLOWNONLOCALHOST",
    "BOOTUIAPIPATH",
    "BOOTUIAPPDIR",
    "BOOTUIAPPJAR",
    "BOOTUIAUTHENTICATIONTOKEN",
    "BOOTUICLIENABLED",
    "BOOTUICONTAINERREPOSITORY",
    "BOOTUIENABLED",
    "BOOTUIEXPOSEVALUES",
    "BOOTUIMASKSECRETS",
    "BOOTUIMCPENABLED",
    "BOOTUIOVERRIDESFILE",
    "BOOTUIPATH",
    "BOOTUITRUSTCONTAINERNS",
    "BOOTUITRUSTCONTAINERGATEWAY",
    "BOOTUITRUSTEDPROXIES",
    "SERVERADDRESS",
    "SERVERPORT",
    "SPRINGAOTENABLED",
    "SPRINGAPPLICATIONJSON",
})

AUTO_FORWARD_PREFIXES = (
    "SPRING_",
    "SERVER_",
    "MANAGEMENT_",
    "LOGGING_",
    "JDBC_",
    "DB_",
    "DATABASE_",
    "POSTGRES_",
    "MYSQL_",
    "MARIADB_",
    "ORACLE_",
    "REDIS_",
    "KAFKA_",
    "RABBITMQ_",
    "OTEL_",
)

SKIPPED_DIRS = frozenset({".git", ".gradle", ".m2", "node_modules", "__pycache__"})
NON_APP_SUFFIXES = ("-sources.jar", "-javadoc.jar", "-tests.jar", "-test.jar")


def fail(message):
    print(f"::error::{message}", file=sys.stderr)
    raise SystemExit(1)


def normalize_relaxed(name):
    return re.sub(r"[^A-Za-z0-9]", "", name).upper()


def is_blocked_env_key(name):
    if name in RESERVED_CONTAINER_VARS:
        return True
    if name.startswith(BLOCKED_PREFIXES):
        return True
    return normalize_relaxed(name) in BLOCKED_RELAXED_KEYS


def parse_app_env(raw):
    if not raw or not raw.strip():
        return []
    names = []
    seen = set()
    for token in re.split(r"[,\s]+", raw.strip()):
        if not token:
            continue
        if "=" in token:
            fail(
                f"app-env must list environment variable names from step/job env (not KEY=VALUE): '{token.split('=', 1)[0]}'."
            )
        if not ENV_NAME.fullmatch(token):
            fail(f"Invalid environment variable name in app-env: '{token}'.")
        if token in RESERVED_CONTAINER_VARS or token.startswith(("GITHUB_", "ACTIONS_", "RUNNER_")):
            fail(f"app-env cannot forward reserved runner/JVM variable '{token}'.")
        if is_blocked_env_key(token):
            fail(f"app-env cannot override BootUI CI safety variable '{token}'.")
        if token not in os.environ:
            fail(f"app-env variable '{token}' is not set in the step or job environment.")
        if token not in seen:
            seen.add(token)
            names.append(token)
    return names


def validate_image_ref(image_ref, label="runner-image"):
    if (
        not image_ref
        or any(ch.isspace() for ch in image_ref)
        or image_ref.startswith("-")
        or "\x00" in image_ref
    ):
        fail(f"{label} must be a valid container image reference without whitespace.")
    return image_ref


def cmd_validate_inputs():
    mode = os.environ.get("BOOTUI_MODE", "jar") or "jar"
    app_jar = os.environ.get("BOOTUI_APP_JAR", "")
    app_env = os.environ.get("BOOTUI_APP_ENV", "")
    runner_image = os.environ.get("BOOTUI_RUNNER_IMAGE", "")
    app_command = os.environ.get("BOOTUI_APP_COMMAND", "auto")

    if mode not in ("jar", "docker", "auto"):
        fail("mode must be jar, docker, or auto.")

    if mode == "jar":
        if app_jar or app_env.strip() or runner_image.strip():
            fail("app-jar, app-env, and runner-image require mode: docker (or mode: auto).")
        return

    if mode == "docker" and app_command != "auto":
        fail(
            "mode: docker cannot be combined with app-command; omit app-command for docker mode or use mode: jar."
        )
    if mode == "auto" and app_command != "auto" and (app_jar or app_env.strip() or runner_image.strip()):
        fail(
            "app-jar, app-env, and runner-image cannot be combined with app-command in mode: auto."
        )
    if app_jar and ("\n" in app_jar or "\r" in app_jar or not app_jar.strip()):
        fail("app-jar must name an archive path, glob, or 'auto' without newlines.")
    if runner_image:
        validate_image_ref(runner_image, "runner-image")
    parse_app_env(app_env)


def is_archive_name(name):
    lower = name.lower()
    if not (lower.endswith(".jar") or lower.endswith(".war")):
        return False
    return not any(lower.endswith(suffix) for suffix in NON_APP_SUFFIXES)


def manifest_boot_major(zf):
    try:
        raw = zf.read("META-INF/MANIFEST.MF").decode("utf-8", errors="ignore")
    except KeyError:
        return None
    unfolded = re.sub(r"\r?\n ", "", raw)
    for line in unfolded.splitlines():
        if line.lower().startswith("spring-boot-version:"):
            version = line.split(":", 1)[1].strip()
            match = re.match(r"^([0-9]+)", version)
            if match:
                return int(match.group(1))
    return None


def is_spring_boot_4_archive(path):
    try:
        with zipfile.ZipFile(path, "r") as zf:
            if PROPERTIES_LAUNCHER_ENTRY not in zf.namelist():
                return False
            major = manifest_boot_major(zf)
            return major is None or major >= 4
    except (OSError, zipfile.BadZipFile):
        return False


def discover_auto_archives(workspace):
    found = []
    for current, dirs, files in os.walk(workspace):
        dirs[:] = sorted(d for d in dirs if d not in SKIPPED_DIRS)
        rel_parts = Path(current).relative_to(workspace).parts
        in_build_output = (
            ("target" in rel_parts)
            or (len(rel_parts) >= 2 and rel_parts[-2:] == ("build", "libs"))
        )
        if not in_build_output:
            continue
        for file_name in sorted(files):
            if not is_archive_name(file_name):
                continue
            candidate = Path(current) / file_name
            if candidate.is_symlink() or not candidate.is_file():
                continue
            if is_spring_boot_4_archive(candidate):
                found.append(candidate.resolve())
    return found


def strip_gradle_or_toml_comments(text, is_toml):
    if is_toml:
        return "\n".join(line.split("#", 1)[0] for line in text.splitlines())
    without_block = re.sub(r"/\*[\s\S]*?\*/", "", text)
    return "\n".join(line.split("//", 1)[0] for line in without_block.splitlines())


def pom_declares_quarkus_or_bootui(pom_path):
    try:
        root = ET.parse(pom_path).getroot()
    except (OSError, ET.ParseError):
        return False
    ns = root.tag[:-len("project")] if root.tag.endswith("project") else ""

    def q(path):
        return "/".join(ns + part for part in path.split("/"))

    for plugin in root.findall(f".//{ns}plugin"):
        artifact = (plugin.findtext(q("artifactId")) or "").strip()
        if artifact == "quarkus-maven-plugin":
            return True

    containers = [root] + root.findall(q("profiles/profile"))
    for container in containers:
        for dep in container.findall(q("dependencies/dependency")):
            group = (dep.findtext(q("groupId")) or "").strip()
            artifact = (dep.findtext(q("artifactId")) or "").strip()
            scope = (dep.findtext(q("scope")) or "compile").strip()
            if group in BOOTUI_GROUPS and artifact in BOOTUI_RUNTIME_ARTIFACTS and scope in ("compile", "runtime"):
                return True
    return False


def workspace_declares_quarkus_or_bootui(workspace):
    for current, dirs, files in os.walk(workspace):
        dirs[:] = [d for d in dirs if d not in SKIPPED_DIRS and d != "target" and d != "build"]
        for name in files:
            full = Path(current) / name
            if name == "pom.xml":
                if pom_declares_quarkus_or_bootui(full):
                    return True
            elif name in ("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts", "libs.versions.toml"):
                try:
                    raw = full.read_text(encoding="utf-8", errors="ignore")
                except OSError:
                    continue
                cleaned = strip_gradle_or_toml_comments(raw, name.endswith(".toml"))
                if any(group in cleaned and artifact in cleaned for group in BOOTUI_GROUPS for artifact in BOOTUI_RUNTIME_ARTIFACTS):
                    return True
                if re.search(r"(^|[^A-Za-z0-9_])io\.quarkus([^A-Za-z0-9_]|$)", cleaned):
                    return True
    return False


def docker_linux_daemon_available():
    try:
        result = subprocess.run(
            ["docker", "info", "--format", "{{.OSType}}"],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        return result.returncode == 0 and result.stdout.strip().lower() == "linux"
    except (OSError, subprocess.TimeoutExpired):
        return False


def detect_mode(workspace_raw):
    app_command = os.environ.get("BOOTUI_APP_COMMAND", "auto")
    if app_command != "auto":
        return "jar"
    if (
        os.environ.get("BOOTUI_APP_JAR", "")
        or os.environ.get("BOOTUI_APP_ENV", "").strip()
        or os.environ.get("BOOTUI_RUNNER_IMAGE", "").strip()
    ):
        return "docker"

    workspace = Path(workspace_raw).resolve()
    if workspace_declares_quarkus_or_bootui(workspace):
        return "jar"

    if discover_auto_archives(workspace) and docker_linux_daemon_available():
        return "docker"

    fail(
        "mode: auto found neither a BootUI runtime dependency nor a built Spring Boot 4 archive with a running Linux Docker daemon. "
        "Add BootUI to pom.xml/build.gradle (mode: jar) or build your Spring Boot 4 archive before this step (mode: docker)."
    )


def resolve_archive(workspace_raw, spec_raw):
    workspace = Path(workspace_raw).resolve()
    spec = spec_raw.strip()
    if "\n" in spec or "\r" in spec or not spec:
        fail("app-jar must name a readable .jar or .war archive.")

    if spec == "auto":
        candidates = discover_auto_archives(workspace)
        if not candidates:
            fail(
                "app-jar: auto found no repackaged Spring Boot 4 .jar or .war under target/ or build/libs/. "
                "Build the archive before this step (for example './mvnw -DskipTests package') or set app-jar explicitly."
            )
        if len(candidates) > 1:
            names = ", ".join(str(p.relative_to(workspace)) for p in candidates[:5])
            fail(f"app-jar: auto found multiple Spring Boot archives ({names}). Set app-jar explicitly.")
        return candidates[0]

    has_glob = any(ch in spec for ch in ("*", "?", "["))
    if not has_glob:
        raw_path = Path(spec) if os.path.isabs(spec) else (workspace / spec)
        if raw_path.is_symlink():
            fail(f"app-jar must not be a symlink: '{spec}'.")
        if not raw_path.is_file() or not os.access(raw_path, os.R_OK):
            fail(f"app-jar does not exist or is not a readable file: '{spec}'.")
        resolved = raw_path.resolve()
        if not os.path.isabs(spec) and not resolved.is_relative_to(workspace):
            fail(f"Relative app-jar path escapes the workspace: '{spec}'.")
        lower = resolved.name.lower()
        if not (lower.endswith(".jar") or lower.endswith(".war")):
            fail(f"app-jar must point to a .jar or .war archive: '{spec}'.")
        return resolved

    pattern = spec if os.path.isabs(spec) else str(workspace / spec)
    matched = []
    for entry in sorted(glob.glob(pattern, recursive=True)):
        candidate = Path(entry)
        if candidate.is_symlink() or not candidate.is_file() or not os.access(candidate, os.R_OK):
            continue
        if not is_archive_name(candidate.name):
            continue
        resolved = candidate.resolve()
        if not os.path.isabs(spec) and not resolved.is_relative_to(workspace):
            continue
        matched.append(resolved)

    if not matched:
        fail(f"app-jar pattern '{spec}' matched no readable .jar or .war archive.")
    if len(matched) > 1:
        repackaged = [p for p in matched if is_spring_boot_4_archive(p)]
        if len(repackaged) == 1:
            return repackaged[0]
        shown = repackaged if repackaged else matched
        names = ", ".join(p.name for p in shown[:5])
        fail(f"app-jar pattern '{spec}' matched multiple archives ({names}). Narrow app-jar to one archive.")
    return matched[0]


def validate_ci_version(version):
    if not STABLE_VERSION.fullmatch(version):
        fail("bootui-version must resolve to a stable major.minor.patch version.")
    if tuple(int(p) for p in version.split(".")) <= LAST_WITHOUT_CI:
        fail("Published 2.3.0 and earlier do not support the CI commands.")
    return version


def resolve_version(action_root_raw, configured_version):
    version = configured_version.strip() if configured_version else "auto"
    if version != "auto":
        return validate_ci_version(version)

    action_ref = (os.environ.get("BOOTUI_ACTION_REF") or os.environ.get("GITHUB_ACTION_REF") or "").strip()
    if action_ref.startswith("v") and STABLE_VERSION.fullmatch(action_ref[1:]):
        return validate_ci_version(action_ref[1:])
    if action_ref and not HEX_SHA.fullmatch(action_ref):
        fail(
            f"Action ref '{action_ref}' is not a release tag or commit SHA; set bootui-version explicitly (or pass runner-image + cli-jar for source builds)."
        )

    manifest_path = Path(action_root_raw) / "docs/ci/release.json"
    if manifest_path.is_file():
        try:
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            manifest_version = manifest.get("version")
            if manifest.get("available") is True and isinstance(manifest_version, str) and STABLE_VERSION.fullmatch(manifest_version):
                return validate_ci_version(manifest_version)
        except (OSError, ValueError):
            pass

    resolver = Path(action_root_raw) / ".github/actions/bootui/resolve-version.py"
    result = subprocess.run(
        [sys.executable, str(resolver), "auto"],
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode == 0 and STABLE_VERSION.fullmatch(result.stdout.strip()):
        return validate_ci_version(result.stdout.strip())

    fail(
        "Could not determine the BootUI release version automatically; set bootui-version explicitly."
    )


def resolve_image(action_root_raw, configured_version, configured_image, local_cli_jar=""):
    if configured_image:
        image = validate_image_ref(configured_image, "runner-image")
        if not local_cli_jar and (not configured_version or configured_version.strip() == "auto"):
            resolve_version(action_root_raw, "auto")
        return image
    version = resolve_version(action_root_raw, configured_version)
    return f"{DEFAULT_IMAGE_REPO}:{version}"


def forwarded_env_keys(explicit_names):
    selected = []
    seen = set()
    for key in sorted(os.environ):
        if not ENV_NAME.fullmatch(key) or is_blocked_env_key(key):
            continue
        if key.startswith(AUTO_FORWARD_PREFIXES):
            seen.add(key)
            selected.append(key)
    for key in explicit_names:
        if key not in seen:
            seen.add(key)
            selected.append(key)
    return selected


def start_container(state_dir_raw, runner_image, archive_raw, host, port_raw, api_path):
    state_dir = Path(state_dir_raw)
    validate_image_ref(runner_image, "runner-image")
    archive = Path(archive_raw).resolve(strict=True)
    port = int(port_raw)
    normalized_api_path = (api_path or "/bootui/api").rstrip("/") or "/bootui/api"

    explicit_names = parse_app_env(os.environ.get("BOOTUI_APP_ENV", ""))
    pass_keys = forwarded_env_keys(explicit_names)

    preset_name = os.environ.get("BOOTUI_CONTAINER_NAME", "").strip()
    if preset_name:
        container_name = preset_name
    else:
        suffix = re.sub(r"[^a-z0-9_.-]", "-", state_dir.name.lower()).strip("-") or "run"
        container_name = f"bootui-ci-{suffix}"[:63]

    subprocess.run(["docker", "rm", "-f", container_name], capture_output=True, check=False)

    child_env = os.environ.copy()
    forced = {
        "BOOTUI_API_PATH": normalized_api_path,
        "BOOTUI_CLI_ENABLED": "true",
        "BOOTUI_ENABLED": "ON",
        "BOOTUI_EXPOSE_VALUES": "METADATA_ONLY",
        "BOOTUI_OVERRIDES_FILE": "/var/bootui/application-bootui.properties",
    }

    command = ["docker", "run", "--rm", "--name", container_name]
    if sys.platform.startswith("linux"):
        command.extend(["--network", "host"])
        bind_address = host
    else:
        host_bind = f"[{host}]" if ":" in host else host
        command.extend([
            "-p",
            f"{host_bind}:{port}:{port}",
            "--add-host=host.docker.internal:host-gateway",
        ])
        bind_address = "0.0.0.0"
        forced["BOOTUI_TRUST_CONTAINER_GATEWAY"] = "AUTO"

    forced["SERVER_ADDRESS"] = bind_address
    forced["SERVER_PORT"] = str(port)

    for key, value in sorted(forced.items()):
        child_env[key] = value
        command.extend(["-e", key])

    for key in pass_keys:
        command.extend(["-e", key])

    ext = ".war" if archive.name.lower().endswith(".war") else ".jar"
    command.extend(["-v", f"{archive}:/app/app{ext}:ro", runner_image])

    # Command-line arguments outrank application.properties, YAML, SPRING_APPLICATION_JSON, and env vars in Spring Boot.
    cli_args = [
        "--bootui.enabled=ON",
        "--bootui.cli.enabled=true",
        "--bootui.expose-values=METADATA_ONLY",
        "--bootui.overrides-file=/var/bootui/application-bootui.properties",
        f"--bootui.api-path={normalized_api_path}",
        f"--server.address={bind_address}",
        f"--server.port={port}",
    ]
    if not sys.platform.startswith("linux"):
        cli_args.append("--bootui.trust-container-gateway=AUTO")
    command.extend(cli_args)

    log_path = state_dir / "application.log"
    pid_path = state_dir / "application.pid"
    name_path = state_dir / "container.name"
    name_path.write_text(f"{container_name}\n", encoding="ascii")

    with open(log_path, "ab", buffering=0) as log_stream:
        process = subprocess.Popen(
            command,
            cwd=os.environ.get("GITHUB_WORKSPACE") or os.getcwd(),
            env=child_env,
            stdin=subprocess.DEVNULL,
            stdout=log_stream,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )
    pid_path.write_text(f"{process.pid}\n", encoding="ascii")
    print(container_name)


def main():
    if len(sys.argv) < 2:
        fail("Usage: docker-app.py <subcommand> [args...]")
    sub = sys.argv[1]
    if sub == "validate-inputs":
        cmd_validate_inputs()
    elif sub == "detect-mode":
        if len(sys.argv) != 4:
            fail("Usage: docker-app.py detect-mode <action-root> <workspace>")
        print(detect_mode(sys.argv[3]))
    elif sub == "resolve-jar":
        if len(sys.argv) != 4:
            fail("Usage: docker-app.py resolve-jar <workspace> <spec>")
        print(resolve_archive(sys.argv[2], sys.argv[3]))
    elif sub == "resolve-version":
        if len(sys.argv) != 4:
            fail("Usage: docker-app.py resolve-version <action-root> <bootui-version>")
        print(resolve_version(sys.argv[2], sys.argv[3]))
    elif sub == "resolve-image":
        if len(sys.argv) not in (5, 6):
            fail("Usage: docker-app.py resolve-image <action-root> <bootui-version> <runner-image> [cli-jar]")
        local_cli = sys.argv[5] if len(sys.argv) == 6 else ""
        print(resolve_image(sys.argv[2], sys.argv[3], sys.argv[4], local_cli))
    elif sub == "forwarded-keys":
        explicit = parse_app_env(os.environ.get("BOOTUI_APP_ENV", ""))
        for key in forwarded_env_keys(explicit):
            print(key)
    elif sub == "start-container":
        if len(sys.argv) != 8:
            fail("Usage: docker-app.py start-container <state-dir> <image> <archive> <host> <port> <api-path>")
        start_container(sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5], sys.argv[6], sys.argv[7])
    else:
        fail(f"Unknown docker-app.py mode: '{sub}'.")


if __name__ == "__main__":
    main()
