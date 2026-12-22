"""Offline tests for the Maven cache and its Docker build context."""

import importlib.util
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
STAGE_SPEC = importlib.util.spec_from_file_location(
    "stage", ROOT / ".github/actions/maven-build-cache/stage.py"
)
STAGE = importlib.util.module_from_spec(STAGE_SPEC)
STAGE_SPEC.loader.exec_module(STAGE)


class MavenCacheTrackingTests(unittest.TestCase):
    def test_runner_settings_do_not_activate_consumer_profiles(self):
        settings = ET.parse(ROOT / ".github/actions/maven-cache/ci-settings.xml")
        active = {node.text for node in settings.findall("./{*}activeProfiles/{*}activeProfile")}
        fixtures = ROOT / ".github/scripts/fixtures/ci-consumer"
        for pom in (fixtures / "pom.xml.template", fixtures / "quarkus/pom.xml.template"):
            with self.subTest(pom=pom):
                profiles = {node.text for node in ET.parse(pom).findall("./{*}profiles/{*}profile/{*}id")}
                self.assertEqual(set(), active & profiles)

    def test_direct_goals_cannot_restore_an_earlier_validation_or_launch(self):
        options = (ROOT / ".mvn/jvm.config").read_text(encoding="utf-8").split()
        self.assertEqual(
            [option for option in options if option.startswith("-Dmaven.build.cache.cacheSingleGoal=")],
            ["-Dmaven.build.cache.cacheSingleGoal=false"],
        )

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
            self.assertIn("quarkus-bom-3.40.2.pom>central-direct=", lines)
            self.assertIn("quarkus-bom-3.40.2.pom\\>maven-central=", lines)

            # Second pass is a no-op.
            self.assertEqual(0, MODULE.normalize_repository(repo))

    def test_reuses_legacy_central_cache_without_relabeling_mirror_downloads(self):
        with tempfile.TemporaryDirectory() as tmp:
            tracking = Path(tmp) / "_remote.repositories"
            tracking.write_text("extension.jar>central=\nbom.pom>google-central=\nlocal.jar>=\n")
            self.assertTrue(MODULE.normalize_tracking_file(tracking))
            self.assertEqual(
                ["extension.jar>central=", "bom.pom>google-central=", "local.jar>=", "extension.jar>central-direct="],
                tracking.read_text().splitlines(),
            )
            self.assertFalse(MODULE.normalize_tracking_file(tracking))

    def test_missing_repository_returns_zero(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(0, MODULE.normalize_repository(Path(tmp) / "does-not-exist"))


class MavenBuildCacheTests(unittest.TestCase):
    def test_stages_only_current_library_entries_that_fit_in_full(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            reports, cache, destination = root / "reports", root / "cache", root / "outputs"
            reports.mkdir()
            modules = ["bootui-engine", "bootui-agent-bridge", "bootui-agent", "bootui-spring-sample-app"]
            projects = "".join(
                f"<project><groupId>{STAGE.GROUP}</groupId><artifactId>{module}</artifactId>"
                "<checksum>abc</checksum></project>" for module in modules
            )
            (reports / "cache-report.id.xml").write_text(
                f'<cacheReport xmlns="urn:maven"><projects>{projects}</projects></cacheReport>'
            )
            for module in modules:
                for checksum in ("abc", "old"):
                    entry = cache / "v1.2" / STAGE.GROUP / module / checksum / "local"
                    entry.mkdir(parents=True)
                    (entry / "buildinfo.xml").write_bytes(b"info")
                    (entry / "classes.zip").write_bytes(b"x" * (100 if module == "bootui-agent-bridge" else 6))
            with patch.object(STAGE, "MAX_BYTES", 30):
                STAGE.stage(reports, cache, destination)
            self.assertEqual(
                {f"v1.2/{STAGE.GROUP}/{module}/abc/local/{name}"
                 for module in ("bootui-engine", "bootui-agent") for name in ("buildinfo.xml", "classes.zip")},
                {str(p.relative_to(destination)) for p in destination.rglob("*") if p.is_file()},
            )


class MavenCachePruningTests(unittest.TestCase):
    def test_pruning_keeps_newest_per_os_and_flavor_and_ignores_unrelated_keys(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)

            def entry(i, group, month="202612"):
                return {
                    "id": i,
                    "createdAt": f"2026-12-{i:02}T00:00:00Z",
                    "key": f"maven-v2-{group}-{month}-{i:064x}",
                    "sizeInBytes": 120,
                }

            entries = [
                entry(1, "Linux-jdk17", "202611"),
                entry(2, "Linux-jdk17"),
                entry(3, "Linux-jdk21plus"),
                entry(4, "Windows-jdk17"),
                entry(5, "macOS-jdk17"),
                entry(6, "Linux-quarkus-lts"),
                entry(7, "Linux-quarkus-lts"),
                entry(8, "Linux-other"),
                entry(9, "Linux-other"),
            ]
            (root / "maven").write_text(json.dumps(entries))

            def output(i, lane):
                return {**entry(i, lane), "key": f"bootui-outputs-v1-Linux-X64-{lane}-{i:064x}-{i:040x}"}

            (root / "outputs").write_text(json.dumps([
                output(10, "coverage-17"), output(11, "coverage-21"), output(12, "coverage-17"),
                output(13, "spring-17"), output(14, "quarkus-17"), output(15, "quarkus-17"),
                output(16, "other-17"), output(17, "other-17"),
            ]))
            gh = root / "gh"
            gh.write_text("""#!/bin/sh
case "$*" in
  'cache list --repo test/test --key maven-v2- '*) cat maven ;;
  'cache list --repo test/test --ref refs/heads/main --key bootui-outputs-v1- '*) cat outputs ;;
  'cache delete '*) echo "$3" >> deleted ;;
  *) exit 1 ;;
esac
""")
            gh.chmod(0o755)
            subprocess.run(
                ["bash", ROOT / ".github/scripts/prune-maven-caches.sh"],
                cwd=root, check=True, stdout=subprocess.PIPE,
                env={**os.environ, "PATH": f"{tmp}:{os.environ['PATH']}", "GITHUB_REPOSITORY": "test/test"},
            )
            self.assertCountEqual((root / "deleted").read_text().splitlines(), ["1", "6", "10", "14"])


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
