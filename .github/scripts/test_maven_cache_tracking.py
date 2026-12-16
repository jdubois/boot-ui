"""Offline tests for the Maven cache and its Docker build context."""

from contextlib import redirect_stdout
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "normalize_tracking", ROOT / ".github/actions/maven-cache/normalize_tracking.py"
)
MODULE = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = MODULE
SPEC.loader.exec_module(MODULE)
OUTPUT_SPEC = importlib.util.spec_from_file_location("cacheteria", ROOT / ".github/actions/maven-cache/cacheteria.py")
CACHE = importlib.util.module_from_spec(OUTPUT_SPEC)
OUTPUT_SPEC.loader.exec_module(CACHE)


class MavenCacheTrackingTests(unittest.TestCase):
    def test_adds_simple_repository_key_beside_resolver_2_hashed_key_idempotently(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            bom_dir = repo / "io/quarkus/platform/quarkus-bom/3.40.2"
            bom_dir.mkdir(parents=True)
            tracking = bom_dir / "_remote.repositories"
            tracking.write_text(
                "#NOTE: This is a Maven Resolver internal implementation file\n"
                "quarkus-bom-3.40.2.pom>central-5f552212679e88c272094127b10eb27a0ff8a863=\n"
                "quarkus-bom-3.40.2.pom\\>maven-central-5f552212679e88c272094127b10eb27a0ff8a863=\n",
                encoding="latin-1",
            )

            self.assertEqual(1, MODULE.normalize_repository(repo))
            lines = tracking.read_text(encoding="latin-1").splitlines()
            self.assertIn("quarkus-bom-3.40.2.pom>central-5f552212679e88c272094127b10eb27a0ff8a863=", lines)
            self.assertIn("quarkus-bom-3.40.2.pom>central=", lines)
            self.assertIn("quarkus-bom-3.40.2.pom\\>maven-central=", lines)

            # Second pass is a no-op.
            self.assertEqual(0, MODULE.normalize_repository(repo))

    def test_missing_repository_returns_zero(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(0, MODULE.normalize_repository(Path(tmp) / "does-not-exist"))


class MavenExtensionTests(unittest.TestCase):
    CACHE = """<extension>
        <groupId>com.julien-dubois.cacheteria</groupId>
        <artifactId>cacheteria-maven-extension</artifactId><version>1</version>
    </extension>"""

    def prepare(self, root):
        subprocess.run(["java", ROOT / ".github/scripts/PrepareMaven.java"], cwd=root, check=True)

    def test_absent_and_cacheteria_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / ".mvn/extensions.xml"
            path.parent.mkdir()
            path.write_text(f"<extensions>{self.CACHE}</extensions>")
            self.prepare(tmp)
            self.assertFalse(path.exists())
            self.prepare(tmp)
            self.assertFalse(path.exists())

    def test_mixed_extensions_keep_both_near_matches(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / ".mvn/extensions.xml"
            path.parent.mkdir()
            other_group = self.CACHE.replace("com.julien-dubois.cacheteria", "other")
            other_artifact = self.CACHE.replace("cacheteria-maven-extension", "other")
            path.write_text(f'<extensions xmlns="urn:test">{other_group}{self.CACHE}{other_artifact}</extensions>')
            self.prepare(tmp)
            remaining = ET.parse(path).getroot()
            self.assertEqual(
                [("other", "cacheteria-maven-extension", "1"), ("com.julien-dubois.cacheteria", "other", "1")],
                [tuple(child.text for child in node) for node in remaining],
            )
            filtered = path.read_bytes()
            self.prepare(tmp)
            self.assertEqual(path.read_bytes(), filtered)


class CacheteriaTests(unittest.TestCase):
    def test_workflow_and_developer_extension_match_the_verified_assets(self):
        extension = ET.parse(ROOT / ".mvn/extensions.xml").find(
            "./extension[artifactId='cacheteria-maven-extension']/version"
        )
        self.assertEqual(extension.text, CACHE.VERSION)
        workflow = (ROOT / ".github/workflows/build.yml").read_text()
        self.assertEqual(re.findall(r"uses: jdubois/cacheteria/\.github/actions/setup-cacheteria@\w+ # v(\S+)", workflow),
                         [CACHE.VERSION])

    def lts_plan(self, **overrides):
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "output"
            (Path(tmp) / "release").write_text('JAVA_VERSION="17.0.17"\n')
            env = dict(JAVA_HOME=tmp, RUNNER_OS="Linux", RUNNER_ARCH="X64", GITHUB_OUTPUT=str(output),
                       GITHUB_REPOSITORY="jdubois/boot-ui", GITHUB_REF="refs/heads/main",
                       GITHUB_EVENT_NAME="push", GITHUB_SHA="a" * 40)
            with patch.dict(os.environ, {**env, **overrides}):
                CACHE.plan_lts()
            return dict(line.split("=", 1) for line in output.read_text().splitlines())

    def test_lts_readers_find_action_archives_but_only_writers_probe_for_same_commit(self):
        writer = self.lts_plan()
        saved = f"{writer['key-prefix']}-Linux-X64-main-{'a' * 40}-1234-2"
        self.assertEqual(writer["writer"], "true")
        self.assertTrue(saved.startswith(writer["restore"]))
        self.assertFalse(saved.startswith(self.lts_plan(GITHUB_SHA="b" * 40)["restore"]))
        for changes in (dict(GITHUB_EVENT_NAME="pull_request"), dict(GITHUB_REPOSITORY="fork/boot-ui"),
                        dict(GITHUB_REF="refs/heads/v2"),
                        dict(GITHUB_REF="refs/heads/topic", GITHUB_EVENT_NAME="workflow_dispatch")):
            with self.subTest(changes=changes):
                reader = self.lts_plan(GITHUB_SHA="b" * 40, **changes)
                self.assertEqual(reader["writer"], "false")
                self.assertTrue(saved.startswith(reader["restore"]))
                self.assertFalse(saved.replace("X64", "ARM64").startswith(reader["restore"]))
                self.assertFalse(saved.replace("-main-", "-v2-").startswith(reader["restore"]))

    def test_lts_writer_uses_action_engine_and_only_downloads_the_pinned_extension(self):
        with (tempfile.TemporaryDirectory() as tmp, patch.object(CACHE, "download") as download,
              patch.object(subprocess, "run") as run):
            root = Path(tmp)
            (root / "store/ac").mkdir(parents=True)
            run.return_value.stdout = b"source index"
            with patch.dict(os.environ, CACHETERIA_BIN="/tools/cacheteria", CACHETERIA_DIR=str(root / "store"),
                            GITHUB_ENV=str(root / "env")):
                CACHE.prepare_tools(root, "Linux-X64", action=True)
                download.assert_called_once_with("maven-extension.jar", CACHE.EXTENSION_SHA256, root / "extension.jar")
                env = (root / "env").read_text()
                self.assertIn("CACHETERIA_BIN=/tools/cacheteria\n", env)
                self.assertIn(f"-Dmaven.ext.class.path={root}/extension.jar ", env)
                self.assertIn("-Dbootui.ci.freshLiveTests=true", env)
                with self.assertRaisesRegex(ValueError, "action store"):
                    CACHE.prepare_tools(root / "other", "Linux-X64", action=True)

    def test_host_and_buildkit_share_only_compatible_snapshots(self):
        def download(asset, expected, dest):
            dest.touch()

        with tempfile.TemporaryDirectory() as tmp, patch.object(CACHE, "download", download), patch.object(subprocess, "run") as run:
            run.return_value.stdout = b"source index"
            root = Path(tmp)
            (root / "release").write_text('JAVA_VERSION="21.0.13"\n')

            def setup(mode, platform="Linux", arch="X64", flavor="jdk21plus", event="push", ref="refs/heads/main"):
                path = Path(tempfile.mkdtemp(dir=root))
                with patch.dict(os.environ, MODE=mode, JAVA_HOME=tmp, RUNNER_OS=platform, RUNNER_ARCH=arch,
                                FLAVOR=flavor, GITHUB_OUTPUT=str(path / "output"), GITHUB_ENV=str(path / "env"),
                                GITHUB_EVENT_NAME=event, GITHUB_REF=ref, GITHUB_REPOSITORY="jdubois/boot-ui",
                                GITHUB_SHA="a" * 40, MAVEN_OPTS="-Daether.test=true"):
                    with redirect_stdout(io.StringIO()):
                        CACHE.setup(path / "tools")
                if mode.startswith("docker-"):
                    self.assertFalse((path / "env").exists())
                else:
                    env = (path / "env").read_text()
                    self.assertIn("MAVEN_OPTS=-Daether.test=true -Dmaven.ext.class.path=", env)
                    self.assertNotIn("-Dcacheteria.tests=", env)
                    self.assertNotIn("-Dcacheteria.testcontainers=", env)
                    self.assertNotIn("-Dcacheteria.extended=", env)
                    self.assertIn("-Dcacheteria.testEnv=BOOTUI_TEST_INPUTS", env)
                    self.assertIn("-Dbootui.ci.freshLiveTests=true", env)
                    self.assertIn("-Dcacheteria.checks=false", env)
                return dict(line.split("=", 1) for line in (path / "output").read_text().splitlines())

            writer = setup("write")
            self.assertEqual(writer["writer-key"], writer["prefix"] + "a" * 40)
            reader = {"prefix": writer["prefix"]}
            self.assertEqual(setup("read"), reader)
            self.assertEqual(setup("write", event="pull_request"), reader)
            self.assertEqual(setup("write", event="workflow_dispatch", ref="refs/heads/topic"), reader)
            self.assertEqual(setup("docker-21", flavor="jdk17"), reader)
            self.assertNotEqual(setup("docker-25")["prefix"], writer["prefix"])
            self.assertNotEqual(setup("read", "macOS", "ARM64")["prefix"], writer["prefix"])
            self.assertNotEqual(CACHE.namespace("Linux-X64", "17", "quarkus-lts"),
                                CACHE.namespace("Linux-X64", "17", "jdk17"))

    def test_rejects_unverified_tool(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(subprocess, "run"):
            path = Path(tmp) / "tool"
            path.write_bytes(b"wrong asset")
            with self.assertRaisesRegex(SystemExit, "Checksum mismatch"):
                CACHE.download("maven-extension.jar", CACHE.EXTENSION_SHA256, path)

    def test_limit_covers_metadata_not_just_gc_blobs(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(subprocess, "run"):
            root = Path(tmp)
            for name in ("ac", "cas", "jar"):
                (root / "store" / name).mkdir(parents=True)
            out = root / "out"
            with patch.dict(os.environ, CACHETERIA_BIN="cacheteria", GITHUB_OUTPUT=str(out)), redirect_stdout(io.StringIO()):
                CACHE.trim(root)
                self.assertFalse(out.exists())
                (root / "store/ac/entry.json").write_text("{}")
                metadata = root / "store/jar/metadata"
                with metadata.open("wb") as f:
                    f.truncate(CACHE.MAX_BYTES)
                CACHE.trim(root)
                self.assertFalse(out.exists())
                metadata.unlink()
                CACHE.trim(root)
                self.assertEqual(out.read_text().strip(), "save=true")

    def test_rejected_lts_store_leaves_no_paths_for_post_job_save(self):
        for oversized in (False, True):
            with (self.subTest(oversized=oversized), tempfile.TemporaryDirectory() as tmp,
                  patch.object(subprocess, "run") as run):
                root = Path(tmp)
                store = root / "store"
                for name in ("ac", "cas", "idx", "jar"):
                    (store / name).mkdir(parents=True)
                if oversized:
                    (store / "ac/entry.json").write_text("{}")
                    with (store / "jar/metadata").open("wb") as f:
                        f.truncate(CACHE.MAX_BYTES)
                with patch.dict(os.environ, CACHETERIA_BIN="cacheteria"), redirect_stdout(io.StringIO()):
                    CACHE.trim(root, auto_save=True)
                run.assert_called_once_with(["cacheteria", "gc", "--max-size", "48M", "--grace-secs", "0"], check=True)
                self.assertFalse(store.exists())

    def test_pruning_keeps_newest_of_each_compatible_group_and_ignores_unrelated_keys(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)

            def entry(i, prefix):
                return {"id": i, "createdAt": f"2026-12-{i:02}T00:00:00Z", "key": prefix + str(i) * 40,
                        "sizeInBytes": 120}

            jdk17 = CACHE.namespace("Linux-X64", "17", "jdk17")
            jdk21 = CACHE.namespace("Linux-X64", "21", "jdk21plus")
            lts = self.lts_plan()["restore"]
            outputs = [entry(3, jdk17), entry(4, jdk21), entry(5, jdk17), entry(6, "bootui-cacheteria-v1-other-"),
                       entry(7, "bootui-cacheteria-v1-other-"), entry(8, CACHE.namespace("Linux-X64", "17", "quarkus-lts"))]
            for i, key in ((9, lts + "123-1"), (10, lts + "123-2"), (11, lts + "invalid"),
                           (12, lts.replace("-main-", "-topic-") + "123-3")):
                outputs.append({**entry(i, ""), "key": key})
            (root / "outputs").write_text(json.dumps(outputs))
            (root / "maven").write_text(json.dumps([entry(1, "maven-v2-Linux-jdk17-202611-"),
                                                     entry(2, "maven-v2-Linux-jdk17-202612-")]))
            gh = root / "gh"
            gh.write_text("""#!/bin/sh
case "$*" in
  *'--key maven-v2-'*) cat maven ;;
  *'--ref refs/heads/main --key bootui-cacheteria-v1-'*) cat outputs ;;
  'cache delete '*) echo "$3" >> deleted ;;
  *) exit 1 ;;
esac
""")
            gh.chmod(0o755)
            subprocess.run(["bash", ROOT / ".github/scripts/prune-maven-caches.sh"], cwd=root, check=True, stdout=subprocess.PIPE,
                           env={**os.environ, "PATH": f"{tmp}:{os.environ['PATH']}", "GITHUB_REPOSITORY": "test/test"})
            self.assertCountEqual((root / "deleted").read_text().splitlines(), ["1", "3", "8", "9"])


class DockerSeedTests(unittest.TestCase):
    def prepare(self, root):
        env = root / "env"
        subprocess.run(
            ["bash", ROOT / ".github/actions/maven-cache/docker-seed.sh"],
            env={**os.environ, "HOME": str(root), "RUNNER_TEMP": str(root), "GITHUB_ENV": str(env)},
            check=True,
        )
        return Path(env.read_text().strip().split("=", 1)[1])

    def test_only_reusable_artifacts_and_wrapper_reach_the_builder(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            keep = {
                "wrapper/dists/maven/bin/mvn",
                "repository/org/example/1/example.jar",
                "repository/org/example/1/_remote.repositories",
            }
            exclude = {
                "settings.xml",
                "repository/com/julien-dubois/bootui/1/engine.jar",
                "repository/org/example/2-SNAPSHOT/example.jar",
                "repository/org/example/2/example.jar.lastUpdated",
                "repository/org/example/2/example.jar.part",
            }
            for name in keep | exclude:
                path = root / ".m2" / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("fixture")
            seed = self.prepare(root)
            self.assertEqual(keep, {str(p.relative_to(seed)) for p in seed.rglob("*") if p.is_file()})
            self.assertTrue(all((root / ".m2" / name).exists() for name in exclude))

    def test_cold_cache_still_provides_an_empty_context(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual([], list(self.prepare(Path(tmp)).iterdir()))


if __name__ == "__main__":
    unittest.main()
