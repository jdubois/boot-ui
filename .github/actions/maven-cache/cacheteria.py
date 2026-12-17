"""Bootstrap pinned Cacheteria tools outside the checkout and bound trusted snapshots."""

import hashlib
import os
from pathlib import Path
import subprocess
import sys


VERSION = "0.1.0"
ASSETS = {
    "Linux-X64": ("linux-x64", "5d9e19677d8096235f2ad301e6efca9ba9c532c990481d64c033c0a7d5ed1dbd"),
    "macOS-ARM64": ("macos-arm64", "bb3c1bf8b279b2b9eec5a87e613455b9b07f66965da6d8e3df9f28d5ab509270"),
    "macOS-X64": ("macos-x64", "d2aa252d70b391d7a2dc7d9dd3c64a8221d57dd657a550ef04dec57d33860695"),
    "Windows-X64": ("windows-x64.exe", "3f265e10cb12a7f9527aa5a42044fc1ca722ca5e689e920b7ee49feb9c13fed8"),
}
EXTENSION_SHA256 = "5f6c459464c551f88103e6a9dfe90fa925b78bfdbfb2ca542c937869cce4a3b9"
MAX_BYTES = 80_000_000


def download(asset, expected, target):
    url = f"https://github.com/jdubois/cacheteria/releases/download/v{VERSION}/cacheteria-{asset}"
    subprocess.run(["curl", "-fsSL", "--retry", "3", "--max-time", "60", "-o", target, url], check=True)
    if hashlib.sha256(target.read_bytes()).hexdigest() != expected:
        raise SystemExit(f"Checksum mismatch for {url}")


def namespace(platform, jdk, flavor):
    if jdk not in ("17", "21", "25"):
        raise ValueError(f"Unexpected Temurin JDK: {jdk}")
    suffix = "-lts" if flavor == "quarkus-lts" else ""
    return f"bootui-cacheteria-v1-{VERSION}-{platform}-temurin{jdk}{suffix}-"


def trusted_writer():
    return (
        os.environ.get("GITHUB_REPOSITORY") == "jdubois/boot-ui"
        and os.environ.get("GITHUB_REF") == "refs/heads/main"
        and os.environ.get("GITHUB_EVENT_NAME") in ("push", "schedule", "workflow_dispatch")
    )


def java_major():
    release = (Path(os.environ["JAVA_HOME"]) / "release").read_text()
    version = next(line for line in release.splitlines() if line.startswith("JAVA_VERSION="))
    return version.split("=")[1].strip('"').split(".")[0]


def plan_lts():
    # setup-cacheteria appends OS, arch, ref, SHA, run id and attempt to its input prefix.
    if java_major() != "17":
        raise ValueError("The Quarkus LTS cache requires Temurin 17")
    prefix = f"bootui-cacheteria-v1-{VERSION}-temurin17-lts"
    main = f"{prefix}-{os.environ['RUNNER_OS']}-{os.environ['RUNNER_ARCH']}-main-"
    commit = f"{main}{os.environ['GITHUB_SHA']}-"
    writer = trusted_writer()
    with open(os.environ["GITHUB_OUTPUT"], "a") as out:
        print(f"key-prefix={prefix}", file=out)
        print(f"commit={commit}", file=out)
        # For a new commit the writer leaves fallback restore to the action itself.
        print(f"restore={commit if writer else main}", file=out)
        print(f"writer={str(writer).lower()}", file=out)


def setup(root):
    mode = os.environ["MODE"]
    if mode == "write" and not trusted_writer():
        mode = "read"
    platform = f"{os.environ['RUNNER_OS']}-{os.environ['RUNNER_ARCH']}"
    if mode in ("docker-21", "docker-25"):
        jdk = mode.split("-")[1]
    elif mode in ("read", "write"):
        jdk = java_major()
    else:
        raise ValueError(f"Unexpected Cacheteria mode: {mode}")

    prefix = namespace(platform, jdk, os.environ["FLAVOR"])
    prepare_tools(root, platform, docker=mode.startswith("docker-"))
    print(f"Cacheteria outputs: {prefix} (mode: {mode})")
    with open(os.environ["GITHUB_OUTPUT"], "a") as out:
        print(f"prefix={prefix}", file=out)
        if mode == "write":
            print(f"writer-key={prefix}{os.environ['GITHUB_SHA']}", file=out)


def prepare_tools(root, platform, *, docker=False, action=False):
    root.mkdir(exist_ok=True)
    if action:
        engine = Path(os.environ["CACHETERIA_BIN"])
        if Path(os.environ["CACHETERIA_DIR"]) != root / "store":
            raise ValueError("Unexpected Cacheteria action store")
    else:
        asset, checksum = ASSETS[platform]
        engine = root / ("cacheteria.exe" if platform == "Windows-X64" else "cacheteria")
        download(asset, checksum, engine)
        engine.chmod(0o755)
    jar = root / "extension.jar"
    download("maven-extension.jar", EXTENSION_SHA256, jar)
    subprocess.run([engine, "--version"], check=True)
    if not docker:
        # The XML was filtered before Maven startup. Load only this verified JAR, never via the dependency cache.
        opts = os.environ.get("MAVEN_OPTS", "")
        # Some suites also read docs, skills, frontend files and POMs outside their test classpath.
        inputs = subprocess.check_output(["git", "ls-files", "--stage", "-z", "--", ":!*.java", ":!*.kt"])
        with open(os.environ["GITHUB_ENV"], "a") as env:
            print(f"BOOTUI_RESOLVER_OPTS={opts}", file=env)
            print(f"BOOTUI_TEST_INPUTS={hashlib.sha256(inputs).hexdigest()}", file=env)
            print(f"CACHETERIA_BIN={engine}", file=env)
            print(f"CACHETERIA_DIR={root / 'store'}", file=env)
            print(f"MAVEN_OPTS={opts} -Dmaven.ext.class.path={jar.as_posix()} "
                  "-Dcacheteria.testEnv=BOOTUI_TEST_INPUTS -Dbootui.ci.freshLiveTests=true "
                  "-Dcacheteria.checks=false -Dcacheteria.repo=false -Dcacheteria.daemon=false", file=env)


def trim(root, *, auto_save=False):
    # No other process shares this runner's store. Collect orphaned blobs now, not after the default ten minutes.
    subprocess.run([os.environ["CACHETERIA_BIN"], "gc", "--max-size", "48M", "--grace-secs", "0"], check=True)
    store = root / "store"
    total = 0
    for path in store.rglob("*"):
        if path.is_symlink():
            raise ValueError(f"Unexpected link in Cacheteria store: {path}")
        total += path.stat().st_size
    print(f"Cacheteria store after GC: {total} bytes (limit {MAX_BYTES})")
    if total > MAX_BYTES or not any((store / "ac").rglob("*.json")) or not (store / "cas").is_dir():
        print("::warning::Skipping oversized or empty Cacheteria snapshot.")
        # setup-cacheteria auto-saves on success. Leave none of its four archive paths in place.
        if auto_save and store.exists():
            store.rename(root / "rejected-store")
        return
    with open(os.environ["GITHUB_OUTPUT"], "a") as out:
        print("save=true", file=out)


if __name__ == "__main__":
    root = Path(os.environ["RUNNER_TEMP"]) / "bootui-cacheteria"
    if sys.argv[1] == "plan-lts":
        plan_lts()
    elif sys.argv[1] == "lts-tools":
        prepare_tools(root, f"{os.environ['RUNNER_OS']}-{os.environ['RUNNER_ARCH']}",
                      action=os.environ["ACTION_SETUP"] == "success")
    elif sys.argv[1] == "trim-lts":
        trim(root, auto_save=True)
    else:
        {"setup": setup, "trim": trim}[sys.argv[1]](root)
