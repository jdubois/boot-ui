"""Offline tests for incremental Spring sample preparation and process ownership."""

import importlib.util
import json
import os
from pathlib import Path
import signal
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("spring_sample", ROOT / ".github/scripts/spring-sample.py")
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


def write(path, content="fixture"):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content)


class PreparationTests(unittest.TestCase):
    CHECKER_FILES = (
        "typescript/lib/typescript.js", "typescript/lib/tsc.js", "typescript/lib/_tsc.js",
        "typescript/package.json", ".bin/vue-tsc", "vue-tsc/package.json", "vue-tsc/index.js",
        "vite-plugin-checker/package.json", "vite-plugin-checker/dist/main.js",
    )

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        write(self.root / "pom.xml", """<project xmlns="http://maven.apache.org/POM/4.0.0">
<version>1.0</version><properties><node.version>v24</node.version>
<npm.version>11</npm.version></properties></project>""")
        self.environment = patch.dict(os.environ, {
            "BOOTUI_MAVEN_REPO_LOCAL": str(self.root / ".m2"),
            "BOOTUI_MAVEN_REPO_TAIL": str(self.root / ".m2-tail"),
        })
        self.environment.start()
        self.addCleanup(self.environment.stop)
        self.preparation = MODULE.Preparation(self.root)
        self.frontend = self.preparation.frontend
        write(self.frontend / "package.json", "{}")
        write(self.frontend / "package-lock.json", "{}")
        write(self.frontend / "src/App.vue", "before")
        write(self.root / "bootui-engine/src/main/java/App.java", "before")
        java = patch.object(MODULE.subprocess, "check_output", return_value="java fixture")
        self.java = java.start()
        self.addCleanup(java.stop)
        self.seed = patch.object(MODULE.Preparation, "seed")
        self.seed.start()
        self.addCleanup(self.seed.stop)
        self.harvest = patch.object(MODULE.Preparation, "harvest")
        self.harvest.start()
        self.addCleanup(self.harvest.stop)
        self.runner = patch.object(MODULE, "run", side_effect=self.build)
        self.run = self.runner.start()
        self.addCleanup(self.runner.stop)

    def build(self, command, **_):
        group = self.root / ".m2/com/julien-dubois/bootui"
        for module in ("bootui-parent",) + MODULE.INSTALLED_MODULES:
            write(group / module / "1.0" / f"{module}-1.0.pom")
            if module != "bootui-parent":
                write(group / module / "1.0" / f"{module}-1.0.jar")
        for module in MODULE.MODULES:
            write(self.root / module / "target/classes/fixture.class")
        write(self.root / "bootui-agent/target/bootui-agent-1.0.jar")
        write(self.root / MODULE.UI / "target/classes/META-INF/resources/bootui/index.html")
        if "-Dbootui.skipFrontendInstall=false" in command:
            modules = self.frontend / "node_modules"
            for name in (".package-lock.json", ".bin/vite", *self.CHECKER_FILES):
                write(modules / name)
        write(self.preparation.node_bin / "node")

    def prepare(self, **kwargs):
        self.preparation.prepare(**kwargs)
        return self.run.call_count

    def test_unchanged_and_live_ui_edits_do_not_build(self):
        self.assertEqual(1, self.prepare(live=True))
        self.assertEqual(1, self.prepare(live=True))
        write(self.frontend / "src/App.vue", "after")
        self.assertEqual(1, self.prepare(live=True))
        self.assertEqual(2, self.prepare())
        self.assertIn("-Dbootui.skipFrontendInstall=true", self.run.call_args.args[0])
        self.assertIn("-Dbootui.skipFrontendBuild=false", self.run.call_args.args[0])
        self.assertEqual(2, self.prepare())

    def test_java_resources_build_configuration_and_deletions_invalidate(self):
        self.prepare(live=True)
        for index, name in enumerate((
            "bootui-engine/src/main/java/App.java",
            "bootui-spring-sample-app/src/main/resources/application.properties",
            "bootui-ui/src/main/resources/example",
            ".mvn/maven.config",
            "bootui-engine/pom.xml",
        ), start=2):
            with self.subTest(name=name):
                write(self.root / name, "changed")
                self.assertEqual(index, self.prepare(live=True))
                self.assertIn("-Dbootui.skipFrontendBuild=true", self.run.call_args.args[0])
        stale = self.root / "bootui-engine/target/classes/Removed.class"
        write(stale)
        (self.root / "bootui-engine/src/main/java/App.java").unlink()
        self.assertEqual(7, self.prepare(live=True))
        self.assertFalse(stale.exists())

    def test_lockfile_missing_dependencies_outputs_and_force_invalidate(self):
        self.prepare(live=True)
        write(self.frontend / "package-lock.json", '{"changed":true}')
        self.assertEqual(2, self.prepare(live=True))
        self.assertIn("-Dbootui.skipFrontendInstall=false", self.run.call_args.args[0])
        (self.frontend / "node_modules/.package-lock.json").unlink()
        self.assertEqual(3, self.prepare(live=True))
        (self.root / "bootui-engine/target/classes/fixture.class").unlink()
        self.assertEqual(4, self.prepare(live=True))
        (self.root / ".m2/com/julien-dubois/bootui/bootui-engine/1.0/bootui-engine-1.0.jar").unlink()
        self.assertEqual(5, self.prepare(live=True))
        (self.root / "bootui-spring-sample-app/target/classes/fixture.class").unlink()
        self.assertEqual(6, self.prepare(live=True))
        self.assertEqual(7, self.prepare(live=True, force=True))
        self.assertIn("-Dbootui.skipFrontendBuild=false", self.run.call_args.args[0])

    def test_live_restart_repairs_missing_checker_files_once_without_rebundling(self):
        self.prepare(live=True)
        for name in self.CHECKER_FILES:
            with self.subTest(name=name):
                path = self.frontend / "node_modules" / name
                path.unlink()
                self.run.reset_mock()
                self.assertEqual(1, self.prepare(live=True))
                self.assertIn("-Dbootui.skipFrontendInstall=false", self.run.call_args.args[0])
                self.assertIn("-Dbootui.skipFrontendBuild=true", self.run.call_args.args[0])
                self.assertTrue(path.is_file())
                self.assertEqual(1, self.prepare(live=True))

    def test_incomplete_repair_does_not_save_new_state(self):
        self.prepare(live=True)
        state = self.preparation.state_dir / "state.json"
        previous = state.read_bytes()
        (self.frontend / "node_modules/typescript/lib/typescript.js").unlink()
        write(self.root / "bootui-engine/src/main/java/App.java", "changed")
        self.run.side_effect = None
        with self.assertRaisesRegex(RuntimeError, r"typescript/lib/typescript\.js"):
            self.prepare(live=True)
        self.assertEqual(2, self.run.call_count)
        self.assertEqual(previous, state.read_bytes())

    def test_failed_or_concurrently_edited_build_does_not_update_state(self):
        self.prepare()
        state = self.preparation.state_dir / "state.json"
        previous = state.read_bytes()
        write(self.root / "bootui-engine/src/main/java/App.java", "changed")
        self.run.side_effect = RuntimeError("failed")
        with self.assertRaisesRegex(RuntimeError, "failed"):
            self.prepare()
        self.assertEqual(previous, state.read_bytes())

        def editing_build(*args, **kwargs):
            self.build(*args, **kwargs)
            write(self.root / "bootui-engine/src/main/java/App.java", "edited during build")

        self.run.side_effect = editing_build
        with self.assertRaisesRegex(RuntimeError, "Sources changed"):
            self.prepare()
        self.assertEqual(previous, state.read_bytes())

    def test_profile_and_jdk_change_invalidate_without_rebundling(self):
        self.prepare(live=True)
        self.assertEqual(2, self.prepare(live=True, profile="oracle-sample"))
        self.assertIn("-Poracle-sample", self.run.call_args.args[0])
        self.java.return_value = "different JDK"
        self.assertEqual(3, self.prepare(live=True, profile="oracle-sample"))

    def test_missing_bundle_bootstraps_even_in_live_mode(self):
        self.prepare(live=True)
        (self.root / MODULE.UI / "target/classes/META-INF/resources/bootui/index.html").unlink()
        self.prepare(live=True)
        self.assertIn("-Dbootui.skipFrontendBuild=false", self.run.call_args.args[0])

    def test_build_context_does_not_store_jvm_option_secrets(self):
        self.preparation.env["MAVEN_OPTS"] = (
            self.preparation.env.get("MAVEN_OPTS", "") + " -Dexample.password=not-for-persistence"
        ).strip()
        self.prepare()
        state = (self.preparation.state_dir / "state.json").read_text()
        self.assertNotIn("not-for-persistence", state)

    def test_maven_invocation_uses_absolute_user_properties_and_strips_relative_maven_opts(self):
        with patch.dict(os.environ, {
            "BOOTUI_MAVEN_REPO_LOCAL": ".m2",
            "BOOTUI_MAVEN_REPO_TAIL": ".m2-tail",
            "MAVEN_OPTS": "-Dmaven.repo.local=.m2 -Dmaven.repo.local.tail=.m2-tail -Xmx1g",
        }):
            preparation = MODULE.Preparation(self.root)
        resolved = self.root.resolve()
        self.assertEqual(resolved / ".m2", preparation.repository)
        self.assertEqual(resolved / ".m2-tail", preparation.tail)
        self.assertEqual("-Xmx1g", preparation.env["MAVEN_OPTS"])
        self.assertIn(f"-Dmaven.repo.local={resolved / '.m2'}", preparation.maven)
        self.assertIn(f"-Dmaven.repo.local.tail={resolved / '.m2-tail'}", preparation.maven)


class SeedAndLockTests(unittest.TestCase):
    def test_seed_populates_shared_tail_once_without_cloning_per_worktree(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            home = root / "home"
            source = home / ".m2/repository"
            tail = home / ".m2/bootui-tail"
            first_worktree = root / "worktree-1/.m2"
            second_worktree = root / "worktree-2/.m2"
            for name in (
                "org/example/lib/1/lib-1.jar", "org/example/lib/1/lib-1.pom",
                "org/example/lib/1/lib-1.jar.sha1", "com/github/eirslett/node/24/node-24.tar.gz",
                "org/example/lib/1/_remote.repositories",
                "com/julien-dubois/bootui/bootui-engine/1/bootui-engine-1.jar",
                "org/example/lib/2-SNAPSHOT/lib-2-SNAPSHOT.jar",
                "org/example/lib/1/lib-1.jar.lastUpdated", "settings.xml",
            ):
                write(source / name)
            (source / "linked").symlink_to(source / "org", target_is_directory=True)
            (source / "secret.jar").symlink_to(source / "settings.xml")
            preparation = object.__new__(MODULE.Preparation)
            preparation.repository = first_worktree
            preparation.tail = tail
            with patch.object(Path, "home", return_value=home):
                preparation.seed()
            copied = tail / "org/example/lib/1/lib-1.jar"
            self.assertTrue(copied.is_file())
            self.assertTrue((tail / "com/github/eirslett/node/24/node-24.tar.gz").is_file())
            self.assertNotEqual(copied.stat().st_ino, (source / copied.relative_to(tail)).stat().st_ino)
            self.assertFalse((tail / "com/julien-dubois").exists())
            self.assertFalse((tail / "org/example/lib/2-SNAPSHOT").exists())
            self.assertFalse((tail / "org/example/lib/1/_remote.repositories").exists())
            self.assertFalse((tail / "linked").exists())
            self.assertFalse((tail / "secret.jar").exists())
            self.assertFalse((tail / "settings.xml").exists())
            self.assertFalse(list(tail.rglob("*.lastUpdated")))
            self.assertEqual([], list(first_worktree.iterdir()))
            copied.write_text("changed independently")
            self.assertEqual("fixture", (source / copied.relative_to(tail)).read_text())

            # A second worktree reuses the seeded tail without walking ~/.m2/repository or cloning into .m2.
            write(source / "org/example/new/1/new-1.jar")
            second = object.__new__(MODULE.Preparation)
            second.repository = second_worktree
            second.tail = tail
            with patch.object(Path, "home", return_value=home):
                second.seed()
            self.assertFalse((tail / "org/example/new/1/new-1.jar").exists())
            self.assertEqual([], list(second_worktree.iterdir()))

    def test_harvest_promotes_third_party_releases_into_shared_tail(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            home = root / "home"
            worktree_repo = root / "worktree/.m2"
            tail = home / ".m2/bootui-tail"
            for name in (
                "org/springframework/spring-core/7.0.0/spring-core-7.0.0.jar",
                "org/springframework/spring-core/7.0.0/spring-core-7.0.0.pom",
                "org/springframework/spring-core/7.0.0/_remote.repositories",
                "com/julien-dubois/bootui/bootui-engine/2.7.0/bootui-engine-2.7.0.jar",
                "org/example/snap/1.0-SNAPSHOT/snap-1.0-SNAPSHOT.jar",
                "org/springframework/spring-core/7.0.0/spring-core-7.0.0.jar.lastUpdated",
            ):
                write(worktree_repo / name)
            preparation = object.__new__(MODULE.Preparation)
            preparation.repository = worktree_repo
            preparation.tail = tail
            with patch.object(Path, "home", return_value=home):
                self.assertEqual(2, preparation.harvest())
                self.assertEqual(0, preparation.harvest())
            self.assertTrue((tail / "org/springframework/spring-core/7.0.0/spring-core-7.0.0.jar").is_file())
            self.assertTrue((tail / "org/springframework/spring-core/7.0.0/spring-core-7.0.0.pom").is_file())
            self.assertFalse((tail / "com/julien-dubois").exists())
            self.assertFalse((tail / "org/example/snap").exists())
            self.assertFalse((tail / "org/springframework/spring-core/7.0.0/_remote.repositories").exists())

    def test_absent_seed_stays_online_and_invalid_repositories_are_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            home = Path(temporary)
            preparation = object.__new__(MODULE.Preparation)
            preparation.repository = home / "worktree/.m2"
            preparation.tail = home / ".m2/bootui-tail"
            with patch.object(Path, "home", return_value=home):
                preparation.seed()
                self.assertTrue((preparation.tail / ".bootui-seeded").exists())
                self.assertTrue(preparation.repository.is_dir())
                preparation.repository = home / ".m2/repository"
                with self.assertRaisesRegex(RuntimeError, "isolated"):
                    preparation.seed()
                preparation.repository = home / "worktree/.m2"
                preparation.tail = home / ".m2/repository"
                with self.assertRaisesRegex(RuntimeError, "tail"):
                    preparation.seed()
                preparation.tail = preparation.repository
                with self.assertRaisesRegex(RuntimeError, "separate"):
                    preparation.seed()

    def test_maven_config_writes_absolute_head_and_tail_and_preserves_existing(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary) / "worktree with spaces"
            write(root / "pom.xml", """<project xmlns="http://maven.apache.org/POM/4.0.0">
<version>1.0</version></project>""")
            with patch.dict(os.environ, {
                "BOOTUI_MAVEN_REPO_LOCAL": str(root / ".m2"),
                "BOOTUI_MAVEN_REPO_TAIL": str(root / ".m2-tail"),
            }), patch.object(Path, "home", return_value=Path(temporary) / "home"):
                preparation = MODULE.Preparation(root)
                config = preparation.write_maven_config()
                expected = (
                    f"-Dmaven.repo.local={preparation.repository}\n"
                    f"-Dmaven.repo.local.tail={preparation.tail}\n"
                )
                self.assertEqual(expected, config.read_text())
                config.write_text("-T 1C\n" + expected)
                preparation.write_maven_config()
                self.assertTrue(config.read_text().startswith("-T 1C\n"))
                preparation.write_maven_config(overwrite=True)
                self.assertEqual(expected, config.read_text())

    def test_lock_serializes_same_worktree_but_not_independent_worktrees(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "one/.m2/preparation.lock"
            with MODULE.locked(path):
                with self.assertRaisesRegex(RuntimeError, "Timed out"):
                    with MODULE.locked(path, timeout=0):
                        self.fail("same worktree lock should be held")
                with MODULE.locked(Path(temporary) / "two/.m2/preparation.lock", timeout=0):
                    pass
            with MODULE.locked(path, timeout=0):
                pass


class LifecycleTests(unittest.TestCase):
    def test_readiness_is_announced_only_after_both_servers_are_ready(self):
        child = unittest.mock.Mock()
        child.poll.return_value = None
        child.stdout = iter(())
        with patch.object(MODULE.subprocess, "Popen", return_value=child), patch.object(
            MODULE, "ready", side_effect=[False, True, True]
        ), patch.object(MODULE, "log") as log, patch.object(
            MODULE.time, "sleep", side_effect=[None, KeyboardInterrupt]
        ), patch.object(MODULE, "terminate") as terminate, patch.object(
            MODULE.os, "killpg"
        ) as killpg, patch.object(MODULE, "relay_output"):
            with self.assertRaises(KeyboardInterrupt):
                MODULE.supervise(
                    ["backend"], ["frontend"], root=ROOT, frontend_root=ROOT,
                    env={}, backend_port=20000, frontend_port=20001,
                )
            log.assert_called_once_with("BootUI live available at http://127.0.0.1:20001/bootui/")
            self.assertEqual(2, terminate.call_count)
            self.assertEqual(2, killpg.call_count)

    def test_zombie_group_is_reaped_but_real_permission_errors_surface(self):
        process = unittest.mock.Mock()
        process.poll.side_effect = [None, 0]
        with patch.object(MODULE.os, "killpg", side_effect=[PermissionError(), ProcessLookupError()]):
            MODULE.signal_group(process, signal.SIGTERM)
        process.poll.side_effect = [None, None]
        process.wait.side_effect = subprocess.TimeoutExpired("owned child", 0.1)
        with patch.object(MODULE.os, "killpg", side_effect=PermissionError()):
            with self.assertRaises(PermissionError):
                MODULE.signal_group(process, signal.SIGTERM)

    def test_port_pair_matches_existing_cksum_and_avoids_copilot_port(self):
        workspace = "/tmp/worktree with spaces"
        checksum = subprocess.check_output(["cksum"], input=workspace.encode()).split()[0]
        expected = 20000 + int(checksum) % 5000 * 2
        self.assertEqual((expected, expected + 1), MODULE.ports(workspace, "-1"))
        alternate = 20000 if expected == 29998 else expected + 2
        self.assertEqual((alternate, alternate + 1), MODULE.ports(workspace, str(expected + 1)))

    def test_occupied_port_fails_without_killing_listener(self):
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            port = listener.getsockname()[1]
            with self.assertRaises(OSError):
                MODULE.available(port)
            self.assertEqual(port, listener.getsockname()[1])

    def test_child_failure_and_timeout_stop_both_owned_children(self):
        for timeout, failing_child in ((1, True), (0, False)):
            with self.subTest(failing_child=failing_child), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                sleeper = [sys.executable, "-c", "import time; time.sleep(60)"]
                failing = [sys.executable, "-c", "raise SystemExit(4)"]
                real_popen = subprocess.Popen
                children = []

                def start(*args, **kwargs):
                    child = real_popen(*args, **kwargs)
                    children.append(child)
                    return child

                with patch.object(MODULE.subprocess, "Popen", side_effect=start), patch.object(
                    MODULE, "ready", return_value=False
                ):
                    with self.assertRaisesRegex(RuntimeError, "exited|Timed out"):
                        MODULE.supervise(
                            sleeper, failing if failing_child else sleeper,
                            root=root, frontend_root=root, env=os.environ.copy(),
                            backend_port=1, frontend_port=2, timeout=timeout,
                        )
                self.assertEqual(2, len(children))
                self.assertTrue(all(child.poll() is not None for child in children))
                for child in children:
                    child.stdout.close()

    def test_signal_cleanup_stops_owned_process_group_and_grandchild(self):
        with tempfile.TemporaryDirectory() as temporary:
            marker = Path(temporary) / "child.json"
            code = (
                "import json, pathlib, subprocess, sys, time; "
                "child = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)']); "
                f"pathlib.Path({str(marker)!r}).write_text(json.dumps(child.pid)); "
                "time.sleep(60)"
            )
            parent = subprocess.Popen([sys.executable, "-c", code], start_new_session=True)
            try:
                deadline = time.monotonic() + 10
                while not marker.exists() and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertTrue(marker.exists())
                MODULE.terminate(parent)
                self.assertIsNotNone(parent.poll())
                # The grandchild may briefly remain a zombie, but cannot keep a listener alive.
                child = int(marker.read_text())
                state = subprocess.run(
                    ["ps", "-o", "stat=", "-p", str(child)], capture_output=True, text=True
                )
                self.assertTrue(state.returncode != 0 or state.stdout.strip().startswith("Z"))
            finally:
                MODULE.terminate(parent)

    def test_supervisor_signal_runs_cleanup(self):
        for event in (signal.SIGTERM, signal.SIGINT):
            with self.subTest(signal=event), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                markers = [root / "backend", root / "frontend"]
                code = f"""
import importlib.util, pathlib, signal, sys
spec = importlib.util.spec_from_file_location('sample', {str(ROOT / '.github/scripts/spring-sample.py')!r})
sample = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sample)
signal.signal(signal.SIGTERM, sample.stop_on_signal)
signal.signal(signal.SIGINT, sample.stop_on_signal)
def command(marker):
    return [sys.executable, '-c', f"import os, pathlib, time; pathlib.Path({{marker!r}}).write_text(str(os.getpid())); time.sleep(60)"]
sample.supervise(command({str(markers[0])!r}), command({str(markers[1])!r}),
                 root=pathlib.Path({str(root)!r}), frontend_root=pathlib.Path({str(root)!r}),
                 env={{}}, backend_port=1, frontend_port=2)
"""
                supervisor = subprocess.Popen([sys.executable, "-c", code],
                                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                try:
                    deadline = time.monotonic() + 10
                    while (not all(marker.exists() and marker.read_text() for marker in markers)
                           and time.monotonic() < deadline):
                        time.sleep(0.01)
                    self.assertTrue(all(marker.exists() and marker.read_text() for marker in markers))
                    children = [int(marker.read_text()) for marker in markers]
                    supervisor.send_signal(event)
                    supervisor.wait(timeout=15)
                    for child in children:
                        with self.assertRaises(ProcessLookupError):
                            os.kill(child, 0)
                finally:
                    if supervisor.poll() is None:
                        supervisor.kill()
                    supervisor.wait()

    def test_wrappers_preserve_profiles_and_forward_runtime_arguments(self):
        for suffix, profile in (
            ("", "dev"), ("-agent", "dev"), ("-ai", "docker"), ("-mysql", "docker-mysql"),
            ("-postgresql", "docker-postgresql"), ("-oracle", "docker-oracle"),
        ):
            with self.subTest(suffix=suffix), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary).resolve()
                sample = root / MODULE.SAMPLE
                sample.mkdir()
                script = sample / f"run-local{suffix}.sh"
                script.write_bytes((ROOT / MODULE.SAMPLE / script.name).read_bytes())
                write(root / ".github/scripts/spring-sample.py",
                      "import pathlib, sys; pathlib.Path('prepare-args.json').write_text(__import__('json').dumps(sys.argv[1:]))")
                write(root / "mvnw", "#!/bin/sh\nprintf '%s\\n' \"$@\" > run-args.txt\n")
                (root / "mvnw").chmod(0o755)
                write(root / "bootui-agent/target/maven-archiver/pom.properties", "version=1.0\n")
                write(root / "bootui-agent/target/bootui-agent-1.0.jar")
                subprocess.run(
                    ["sh", str(script), "-Dexample=argument with spaces"], cwd=root, check=True,
                    env={
                        **os.environ,
                        "BOOTUI_AGENT_JAR": "",
                        "BOOTUI_SAMPLE_PROFILES": "dev",
                        "BOOTUI_MAVEN_REPO_LOCAL": ".m2",
                        "BOOTUI_MAVEN_REPO_TAIL": ".m2-tail",
                    },
                )
                arguments = (root / "run-args.txt").read_text().splitlines()
                self.assertIn(f"-Dmaven.repo.local={root}/.m2", arguments)
                self.assertIn(f"-Dmaven.repo.local.tail={root}/.m2-tail", arguments)
                self.assertIn(f"-Dspring-boot.run.profiles={profile}", arguments)
                self.assertIn("-Dexample=argument with spaces", arguments)
                self.assertIn("spring-boot:run", arguments)
                if suffix == "-agent":
                    self.assertIn(f"-Dspring-boot.run.agents={root}/bootui-agent/target/bootui-agent-1.0.jar",
                                  arguments)
                preparation = json.loads((root / "prepare-args.json").read_text())
                self.assertEqual(["prepare", "--profile", "oracle-sample"] if suffix == "-oracle" else ["prepare"],
                                 preparation)

        for module_dir, goal in (
            ("bootui-spring-webflux-sample-app", "spring-boot:run"),
            ("bootui-quarkus-sample-app", "quarkus:dev"),
        ):
            for suffix in ("", "-agent"):
                with self.subTest(module=module_dir, suffix=suffix), tempfile.TemporaryDirectory() as temporary:
                    root = Path(temporary).resolve()
                    sample = root / module_dir
                    sample.mkdir()
                    script = sample / f"run-local{suffix}.sh"
                    script.write_bytes((ROOT / module_dir / script.name).read_bytes())
                    write(root / ".github/scripts/spring-sample.py",
                          "import pathlib, sys; pathlib.Path('prepare-args.json').write_text(__import__('json').dumps(sys.argv[1:]))")
                    write(root / "mvnw", "#!/bin/sh\nprintf '%s\\n' \"$@\" >> run-args.txt\nprintf -- '---\\n' >> run-args.txt\n")
                    (root / "mvnw").chmod(0o755)
                    write(root / "bootui-agent/target/maven-archiver/pom.properties", "version=1.0\n")
                    write(root / "bootui-agent/target/bootui-agent-1.0.jar")
                    subprocess.run(
                        ["sh", str(script), "-Dexample=argument with spaces"], cwd=root, check=True,
                        env={
                            **os.environ,
                            "BOOTUI_AGENT_JAR": "",
                            "BOOTUI_MAVEN_REPO_LOCAL": ".m2",
                            "BOOTUI_MAVEN_REPO_TAIL": ".m2-tail",
                        },
                    )
                    invocations = [
                        block.splitlines() for block in (root / "run-args.txt").read_text().split("---\n") if block
                    ]
                    self.assertEqual(2, len(invocations))
                    for arguments in invocations:
                        self.assertIn(f"-Dmaven.repo.local={root}/.m2", arguments)
                        self.assertIn(f"-Dmaven.repo.local.tail={root}/.m2-tail", arguments)
                    self.assertIn(goal, invocations[1])
                    self.assertIn("-Dexample=argument with spaces", invocations[1])
                    self.assertEqual(["seed-tail"], json.loads((root / "prepare-args.json").read_text()))


if __name__ == "__main__":
    unittest.main()
