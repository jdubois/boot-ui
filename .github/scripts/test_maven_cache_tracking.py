"""Offline tests for the Maven cache and its Docker build context."""

import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import textwrap
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "normalize_tracking", ROOT / ".github/actions/maven-cache/normalize_tracking.py"
)
MODULE = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = MODULE
SPEC.loader.exec_module(MODULE)
RESTORE = ROOT / ".github/actions/maven-cache/restore/action.yml"
SAVE = ROOT / ".github/actions/maven-cache/save/action.yml"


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
    def test_host_options_track_non_java_sources_and_preserve_resolver_options(self):
        script = RESTORE.read_text().split("    - name: Include BootUI test inputs", 1)[1]
        script = textwrap.dedent(script.split("      run: |\n", 1)[1].split("\n    - name:", 1)[0])
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            for name in ("Test.java", "Test.kt", "input file.md"):
                (root / name).write_text("fixture")
            subprocess.run(["git", "add", "."], cwd=root, check=True)
            opts = "-Daether.test=true -Daether.http.retry=3"
            env = {**os.environ, "GITHUB_ENV": str(root / "env"), "MAVEN_OPTS": opts}
            subprocess.run(["bash", "-ec", script], cwd=root, env=env, check=True)
            values = dict(line.split("=", 1) for line in (root / "env").read_text().splitlines())
            inputs = subprocess.check_output(["git", "ls-files", "--stage", "-z", "--", "input file.md"], cwd=root)
            self.assertEqual(hashlib.sha256(inputs).hexdigest(), values["BOOTUI_TEST_INPUTS"])
            self.assertEqual(opts, values["BOOTUI_RESOLVER_OPTS"])
            self.assertTrue(values["MAVEN_OPTS"].startswith(opts + " "))
            self.assertIn("-Dcacheteria.testEnv=BOOTUI_TEST_INPUTS", values["MAVEN_OPTS"])
            self.assertIn("-Dbootui.ci.freshLiveTests=true", values["MAVEN_OPTS"])
            self.assertNotRegex(values["MAVEN_OPTS"], r"-Dcacheteria\.(tests|testcontainers|extended)=")

    def test_managed_pair_and_dependency_saves_have_independent_guards(self):
        restore, save = RESTORE.read_text(), SAVE.read_text()
        setup = re.search(r"uses: (\S+)/setup-cacheteria(\S*)", restore)
        finish = re.search(r"uses: (\S+)/finish-cacheteria(\S*)", save)
        self.assertIsNotNone(setup)
        self.assertIsNotNone(finish)
        self.assertEqual(setup.groups(), finish.groups())
        self.assertIn("github.repository == 'jdubois/boot-ui' && github.ref == 'refs/heads/main'", restore)
        self.assertIn("if: always() && inputs.cacheteria == 'true'", save)
        self.assertIn("max-size: '48'", save)
        self.assertIn("max-bytes: '80000000'", save)
        dependency_steps = save.split("    - name: ")[1:-1]
        self.assertTrue(dependency_steps)
        for step in dependency_steps:
            self.assertIn("if: job.status == 'success' && inputs.save == 'true' && inputs.cache-hit != 'true'", step)

    def test_output_producers_are_separate_from_dependency_writers_and_docker(self):
        writers = {}
        for workflow in ("build", "cross-platform", "jdk-compatibility", "docker-publish"):
            source = (ROOT / f".github/workflows/{workflow}.yml").read_text().split("\njobs:\n", 1)[1]
            for job, body in re.findall(r"(?ms)^  ([\w-]+):\n(.*?)(?=^  [\w-]+:\n|\Z)", source):
                if "          cache-mode: write" in body:
                    writers[workflow, job] = re.search(r"(?m)^          workload: (.+)$", body)[1]
                if "          workload:" in body:
                    self.assertIn("id: maven-cache", body)
                    self.assertRegex(body, r"maven-cache/save|\*finish-maven")
        self.assertEqual(writers, {
            ("build", "build"): "coverage",
            ("build", "quarkus-4"): "coverage",
            ("build", "quarkus-lts"): "quarkus-lts",
            ("cross-platform", "build"): "reactor",
            ("jdk-compatibility", "compatibility"):
                "${{ matrix.distribution == 'temurin' && (matrix.java == '21' || matrix.java == '25') && 'reactor' || '' }}",
        })

    def test_pruning_keeps_newest_of_each_compatible_group_and_ignores_unrelated_keys(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)

            def entry(i, prefix):
                return {"id": i, "createdAt": f"2026-12-{i:02}T00:00:00Z", "key": prefix + f"{i:040x}",
                        "sizeInBytes": 120}

            jdk17 = "bootui-cacheteria:managed2:Linux:X64:temurin-17:reactor:" + "a" * 64 + ":"
            coverage = jdk17.replace(":reactor:", ":coverage:")
            lts = jdk17.replace(":reactor:", ":quarkus-lts:")
            mac = jdk17.replace("Linux:X64", "macOS:ARM64")
            jdk21 = jdk17.replace("temurin-17", "temurin-21")
            outputs = [entry(3, jdk17), entry(4, jdk21), entry(5, jdk17), entry(6, coverage),
                       entry(7, lts), entry(8, mac), entry(9, mac), entry(10, coverage), entry(11, lts),
                       entry(12, jdk17.replace("a" * 64, "b" * 64)), entry(13, jdk21)]
            for i, unrelated in enumerate((jdk17[:-2] + ":", jdk17.replace("reactor", "other"),
                                           jdk17.replace("Linux:X64", "Linux:ARM64"),
                                           "bootui-cacheteria-v1-0.1.0-Linux-X64-temurin17-")):
                outputs.extend([entry(14 + 2 * i, unrelated), entry(15 + 2 * i, unrelated)])
            (root / "outputs").write_text(json.dumps(outputs))
            (root / "maven").write_text(json.dumps([entry(1, "maven-v2-Linux-jdk17-202611-"),
                                                     entry(2, "maven-v2-Linux-jdk17-202612-")]))
            gh = root / "gh"
            gh.write_text("""#!/bin/sh
case "$*" in
  *'--key maven-v2-'*) cat maven ;;
  *'--ref refs/heads/main --key bootui-cacheteria:managed2: '*) cat outputs ;;
  'cache delete '*) echo "$3" >> deleted ;;
  *) exit 1 ;;
esac
""")
            gh.chmod(0o755)
            subprocess.run(["bash", ROOT / ".github/scripts/prune-maven-caches.sh"], cwd=root, check=True, stdout=subprocess.PIPE,
                           env={**os.environ, "PATH": f"{tmp}:{os.environ['PATH']}", "GITHUB_REPOSITORY": "test/test"})
            self.assertCountEqual((root / "deleted").read_text().splitlines(), ["1", "3", "4", "6", "7", "8"])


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
