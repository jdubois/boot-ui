"""Offline tests for the Maven cache and its Docker build context."""

import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "normalize_tracking", ROOT / ".github/actions/maven-cache/normalize_tracking.py"
)
MODULE = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = MODULE
SPEC.loader.exec_module(MODULE)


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
