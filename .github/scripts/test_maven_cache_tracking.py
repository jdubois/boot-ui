"""Offline tests for the Maven cache and its Docker build context."""

from contextlib import redirect_stdout
import importlib.util
import io
import json
import os
from pathlib import Path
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

    def test_pruning_keeps_newest_of_each_compatible_group_and_ignores_unrelated_keys(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)

            def entry(i, prefix):
                return {"id": i, "createdAt": f"2026-12-{i:02}T00:00:00Z", "key": prefix + str(i) * 40,
                        "sizeInBytes": 120}

            jdk17 = CACHE.namespace("Linux-X64", "17", "jdk17")
            jdk21 = CACHE.namespace("Linux-X64", "21", "jdk21plus")
            (root / "outputs").write_text(json.dumps([entry(3, jdk17), entry(4, jdk21), entry(5, jdk17),
                                                       entry(6, "bootui-cacheteria-v1-other-"),
                                                       entry(7, "bootui-cacheteria-v1-other-")]))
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
            self.assertCountEqual((root / "deleted").read_text().splitlines(), ["1", "3"])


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
