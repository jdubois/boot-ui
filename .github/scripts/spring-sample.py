#!/usr/bin/env python3
"""Incremental, worktree-local preparation and Spring/Vite development launcher."""

import argparse
from contextlib import contextmanager
import ctypes
import errno
import fcntl
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
SAMPLE = "bootui-spring-sample-app"
UI = "bootui-ui"
MODULES = (
    "bootui-agent-bridge", "bootui-agent", "bootui-engine", UI,
    "bootui-conformance", "bootui-spring-boot-starter", SAMPLE,
)
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def log(message):
    print(f"[sample] {message}", flush=True)


def digest(paths, root):
    result = hashlib.sha256()
    for path in sorted(set(paths)):
        if path.is_file():
            result.update(str(path.relative_to(root)).encode())
            result.update(b"\0")
            result.update(path.read_bytes())
            result.update(b"\0")
    return result.hexdigest()


def files(directory):
    return [p for p in directory.rglob("*") if p.is_file()] if directory.exists() else []


def atomic_json(path, value):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(value, sort_keys=True), encoding="utf-8")
    temporary.replace(path)


def copy_artifact(source, target):
    # APFS clones are independent writable files without duplicating cached JAR data.
    if sys.platform == "darwin":
        libc = ctypes.CDLL(None, use_errno=True)
        if libc.clonefile(os.fsencode(source), os.fsencode(target), 0) == 0:
            return
        error = ctypes.get_errno()
        if error not in (errno.EXDEV, errno.ENOTSUP, errno.EINVAL):
            raise OSError(error, os.strerror(error), str(target))
    shutil.copy2(source, target)


@contextmanager
def locked(path, timeout=600):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a") as handle:
        deadline = time.monotonic() + timeout
        announced = False
        while True:
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if not announced:
                    log("Waiting for this worktree's preparation to finish...")
                    announced = True
                if time.monotonic() >= deadline:
                    raise RuntimeError("Timed out waiting for worktree preparation")
                time.sleep(0.1)
        yield


def signal_group(process, event):
    process.poll()
    try:
        os.killpg(process.pid, event)
    except ProcessLookupError:
        pass
    except PermissionError as error:
        # macOS can return EPERM while the last group member is becoming a zombie.
        try:
            process.wait(timeout=0.1)
        except subprocess.TimeoutExpired:
            raise error


def terminate(process, *, signalled=False):
    # Each child has its own process group, including Maven's forked application.
    if not signalled:
        signal_group(process, signal.SIGTERM)
    try:
        process.wait(timeout=10)
    except subprocess.TimeoutExpired:
        pass
    signal_group(process, signal.SIGKILL)
    process.wait()


def run(command, *, cwd, env):
    log(" ".join(str(part) for part in command))
    process = subprocess.Popen(command, cwd=cwd, env=env, start_new_session=True)
    try:
        if process.wait():
            raise RuntimeError(f"Command failed: {command[0]}")
    finally:
        terminate(process)


class Preparation:
    def __init__(self, root=ROOT):
        self.root = root
        self.frontend = root / UI / "src/main/frontend"
        self.state_dir = root / SAMPLE / "target/local-run"
        if (root / ".m2").is_symlink():
            raise RuntimeError("The worktree .m2 must be independent, not a symlink")
        self.repository = (root / ".m2").resolve()
        self.env = os.environ.copy()
        self.env["MAVEN_OPTS"] = (
            self.env.get("MAVEN_OPTS", "") + " -Dmaven.repo.local=.m2"
        ).strip()
        self.maven = [str(root / "mvnw"), "-B", "-ntp", f"-Dmaven.repo.local={self.repository}"]
        pom = ET.parse(root / "pom.xml").getroot()
        self.version = pom.findtext("m:version", namespaces=NS)
        self.node_version = pom.findtext("m:properties/m:node.version", namespaces=NS)
        self.npm_version = pom.findtext("m:properties/m:npm.version", namespaces=NS)
        self.node_bin = root / UI / "target/node/node"

    def seed(self):
        marker = self.repository / ".bootui-seeded"
        source = Path.home() / ".m2/repository"
        if source.resolve() == self.repository.resolve():
            raise RuntimeError("The sample requires an isolated Maven repository, not ~/.m2/repository")
        if marker.exists():
            return
        count = 0
        if source.is_dir():
            log("Seeding isolated Maven repository with third-party release artifacts...")
            for directory, directories, names in os.walk(source, followlinks=False):
                relative = Path(directory).relative_to(source)
                directories[:] = [
                    name for name in directories
                    if not name.startswith(".") and not name.endswith("-SNAPSHOT")
                    and not (Path(directory) / name).is_symlink()
                    and (relative / name).as_posix() != "com/julien-dubois"
                ]
                for name in names:
                    origin = Path(directory) / name
                    if origin.is_symlink() or not (
                        name.endswith((".jar", ".pom", ".jar.sha1", ".pom.sha1", ".jar.sha256", ".pom.sha256"))
                        or name == "_remote.repositories"
                    ):
                        continue
                    target = self.repository / relative / name
                    if not target.exists():
                        target.parent.mkdir(parents=True, exist_ok=True)
                        copy_artifact(origin, target)
                        count += 1
        else:
            log("No ~/.m2/repository seed; Maven will download missing dependencies.")
        self.repository.mkdir(parents=True, exist_ok=True)
        marker.touch()
        log(f"Seeded {count} files; Maven remains online for missing dependencies.")

    def inputs(self, live, profile):
        build = [self.root / "pom.xml", self.root / "mvnw",
                 self.root / ".github/scripts/spring-sample.py"]
        build += files(self.root / ".mvn")
        build += [self.root / module / "pom.xml" for module in MODULES]
        sources = []
        for module in MODULES:
            if module != UI:
                sources += files(self.root / module / "src/main")
        sources += files(self.root / UI / "src/main/resources")
        # The sample copies this stylesheet even when Vite serves the console.
        sources += [self.frontend / "public/bootui-theme.css"]
        java = os.environ.get("JAVA_HOME", "")
        identity = subprocess.check_output(
            [str(Path(java) / "bin/java") if java else "java", "-version"],
            stderr=subprocess.STDOUT, text=True,
        )
        options = [option for option in self.env["MAVEN_OPTS"].split()
                   if not option.startswith("-Dmaven.repo.local=")]
        context = json.dumps([identity, java, str(self.repository), profile, options])
        frontend = files(self.frontend / "src") + files(self.frontend / "public")
        frontend = [p for p in frontend if "generated" not in p.relative_to(self.frontend).parts]
        frontend += files(self.frontend / "scripts")
        frontend += [p for p in self.frontend.iterdir() if p.is_file()]
        dependencies = [self.frontend / "package.json", self.frontend / "package-lock.json",
                        self.frontend / ".npmrc"]
        return {
            "java": digest(build + sources, self.root) + hashlib.sha256(context.encode()).hexdigest(),
            "bundle": digest(frontend, self.root),
            "dependencies": digest(dependencies, self.root) + str([self.node_version, self.npm_version]),
            "sources": [str(p.relative_to(self.root)) for p in sources],
        }

    def outputs(self):
        paths = []
        group = self.repository / "com/julien-dubois/bootui"
        for module in ("bootui-parent",) + MODULES:
            base = group / module / self.version / f"{module}-{self.version}"
            expected = [Path(str(base) + ".pom")]
            if module != "bootui-parent":
                expected += [Path(str(base) + ".jar")]
                classes = self.root / module / "target/classes"
                if not classes.is_dir():
                    return None
                paths += files(classes)
            if not all(p.is_file() for p in expected):
                return None
            paths += expected
        agent = self.root / "bootui-agent/target" / f"bootui-agent-{self.version}.jar"
        if not agent.is_file():
            return None
        paths.append(agent)
        # Use separate roots because an explicitly configured repository may be external.
        return digest([p for p in paths if p.is_relative_to(self.root)], self.root) + digest(
            [p for p in paths if not p.is_relative_to(self.root)], self.repository
        )

    def prepare(self, live=False, profile=None, force=False):
        with locked(self.root / ".m2/.sample-prepare.lock"):
            self.state_dir.mkdir(parents=True, exist_ok=True)
            self.seed()
            state_path = self.state_dir / "state.json"
            previous = json.loads(state_path.read_text()) if state_path.exists() else {}
            current = self.inputs(live, profile)
            dependencies_ready = (
                previous.get("dependencies") == current["dependencies"]
                and (self.frontend / "node_modules/.package-lock.json").is_file()
                and (self.frontend / "node_modules/.bin/vite").is_file()
                and (self.node_bin / "node").is_file()
            )
            bundle_exists = (self.root / UI / "target/classes/META-INF/resources/bootui/index.html").is_file()
            build_bundle = force or not bundle_exists or (
                not live and previous.get("bundle") != current["bundle"]
            )
            outputs = self.outputs()
            if (not force and dependencies_ready and not build_bundle
                    and previous.get("java") == current["java"]
                    and outputs is not None and previous.get("outputs") == outputs):
                log("Preparation unchanged; reusing this worktree's build.")
                return
            # Maven can leave resources/classes behind after source deletions.
            deleted = set(previous.get("sources", [])) - set(current["sources"])
            for module in MODULES:
                if any(name.startswith(module + "/src/main/") for name in deleted):
                    target = self.root / module / "target/classes"
                    if target.exists():
                        shutil.rmtree(target)
            command = self.maven + [
                "-pl", SAMPLE, "-am", "-DskipTests", "-Dmaven.test.skip=true",
                "-Dmdep.skip=true",
                f"-Dbootui.skipFrontendInstall={str(dependencies_ready and not force).lower()}",
                f"-Dbootui.skipFrontendBuild={str(not build_bundle).lower()}",
            ]
            if profile:
                command.append(f"-P{profile}")
            run(command + ["install"], cwd=self.root, env=self.env)
            after = self.inputs(live, profile)
            if current != after:
                raise RuntimeError("Sources changed during preparation; run again to build a consistent snapshot")
            outputs = self.outputs()
            if outputs is None:
                raise RuntimeError("Preparation succeeded but required worktree outputs are missing")
            atomic_json(state_path, {
                **current,
                "bundle": current["bundle"] if build_bundle else previous.get("bundle"),
                "outputs": outputs,
            })


def ports(workspace=None, copilot_port=None):
    workspace = workspace or os.environ.get("COPILOT_WORKSPACE_PATH", str(ROOT))
    checksum = subprocess.check_output(["cksum"], input=workspace.encode()).split()[0]
    port = 20000 + (int(checksum) % 5000) * 2
    copilot_port = copilot_port or os.environ.get("COPILOT_PORT")
    if str(port) == copilot_port or str(port + 1) == copilot_port:
        port = 20000 if port == 29998 else port + 2
    return port, port + 1


def available(port):
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", port))


def ready(url):
    try:
        # Ignore proxy environment variables for local readiness requests.
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(url, timeout=1) as response:
            return response.status == 200
    except (urllib.error.URLError, TimeoutError):
        return False


def relay_output(process):
    with process.stdout:
        for line in process.stdout:
            # Only the supervisor advertises readiness for the combined action.
            line = line.replace("BootUI is available at", "Bundled backend console:")
            line = line.replace("Local:", "Vite:")
            print(line, end="", flush=True)


def supervise(backend, frontend, *, root, frontend_root, env, backend_port, frontend_port, timeout=180):
    children = []
    try:
        for command, cwd in ((backend, root), (frontend, frontend_root)):
            process = subprocess.Popen(
                command, cwd=cwd, env=env, stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, text=True, start_new_session=True,
            )
            children.append(process)
            threading.Thread(target=relay_output, args=(process,), daemon=True).start()
        deadline = time.monotonic() + timeout
        announced = False
        while True:
            for name, process in zip(("Spring", "Vite"), children):
                if process.poll() is not None:
                    raise RuntimeError(f"{name} exited with status {process.returncode}")
            if not announced:
                if ready(f"http://127.0.0.1:{backend_port}/bootui/api/panels") and ready(
                    f"http://127.0.0.1:{frontend_port}/bootui/"
                ):
                    log(f"BootUI live available at http://127.0.0.1:{frontend_port}/bootui/")
                    announced = True
                elif time.monotonic() >= deadline:
                    raise RuntimeError("Timed out waiting for Spring and Vite readiness")
            time.sleep(0.2)
    finally:
        # Signal both groups before waiting: an external Stop may give the
        # supervisor only a short grace period before terminating it.
        for process in children:
            signal_group(process, signal.SIGTERM)
        for process in reversed(children):
            terminate(process, signalled=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("prepare", "live", "ports"))
    parser.add_argument("--live", action="store_true", help="Serve UI through Vite, without rebundling UI edits")
    parser.add_argument("--profile", help="Additional Maven build profile (for example oracle-sample)")
    parser.add_argument("--force", action="store_true", help="Reinstall dependencies and rebuild bundled assets")
    args = parser.parse_args()
    if args.action == "ports":
        print(*ports())
        return
    preparation = Preparation()
    if args.action == "live":
        backend_port, frontend_port = ports()
        available(backend_port)
        available(frontend_port)
    preparation.prepare(live=args.live or args.action == "live", profile=args.profile, force=args.force)
    if args.action == "live":
        env = preparation.env.copy()
        env["PATH"] = str(preparation.node_bin) + os.pathsep + env["PATH"]
        env["BOOTUI_API_PROXY_TARGET"] = f"http://127.0.0.1:{backend_port}"
        backend = preparation.maven + [
            "-pl", SAMPLE, "-Dmaven.test.skip=true", "spring-boot:run",
            "-Dspring-boot.run.profiles=dev",
            f"-Dspring-boot.run.arguments=--server.port={backend_port} --server.address=127.0.0.1",
        ]
        frontend = ["npm", "run", "dev", "--", "--host", "127.0.0.1", "--port", str(frontend_port), "--strictPort"]
        supervise(backend, frontend, root=ROOT, frontend_root=preparation.frontend, env=env,
                  backend_port=backend_port, frontend_port=frontend_port)


def stop_on_signal(number, _frame):
    # A second Stop must not interrupt cleanup between signalling the two groups.
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
    signal.signal(signal.SIGINT, signal.SIG_IGN)
    sys.exit(128 + number)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, stop_on_signal)
    signal.signal(signal.SIGINT, stop_on_signal)
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(130)
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
        print(f"[sample] ERROR: {error}", file=sys.stderr)
        sys.exit(1)
