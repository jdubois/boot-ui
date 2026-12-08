"""Regression tests for staging failures before the publication reactor runs."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import textwrap
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
STAGE = ROOT / ".github/scripts/stage-release-candidate.sh"
SMOKE = ROOT / ".github/scripts/consumer-smoke-tests.sh"
BUILD_WORKFLOW = ROOT / ".github/workflows/build.yml"
CROSS_PLATFORM_WORKFLOW = ROOT / ".github/workflows/cross-platform.yml"
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


class StageDiagnosticsTests(unittest.TestCase):
    def test_failed_maven_evaluation_keeps_diagnostics_and_exit_status(self):
        for expression in ("project.version", "settings.localRepository"):
            with self.subTest(expression=expression), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                script = root / ".github/scripts/stage-release-candidate.sh"
                script.parent.mkdir(parents=True)
                shutil.copyfile(STAGE, script)
                wrapper = root / "mvnw"
                wrapper.write_text(
                    "#!/bin/sh\n"
                    'case "$*" in\n'
                    '  *"-Dexpression=$FAIL_EXPRESSION"*)\n'
                    '    echo "[ERROR] evaluation failed for $FAIL_EXPRESSION"\n'
                    '    echo "resolver detail" >&2\n'
                    "    exit 7 ;;\n"
                    '  *"-Dexpression=project.version"*) echo "2.6.0" ;;\n'
                    '  *) echo "unexpected command" >&2; exit 99 ;;\n'
                    "esac\n",
                    encoding="utf-8",
                )
                wrapper.chmod(0o755)
                result = subprocess.run(
                    ["bash", str(script), str(root / "output")],
                    env={**os.environ, "FAIL_EXPRESSION": expression},
                    text=True,
                    capture_output=True,
                    check=False,
                )
                self.assertEqual(result.returncode, 7, result.stdout + result.stderr)
                self.assertIn(f"[ERROR] evaluation failed for {expression}", result.stderr)
                self.assertIn("resolver detail", result.stderr)

    def test_successful_evaluations_use_only_the_last_line(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            script = root / ".github/scripts/stage-release-candidate.sh"
            script.parent.mkdir(parents=True)
            shutil.copyfile(STAGE, script)
            repository = root / "repository"
            old_artifact = repository / "com/julien-dubois/bootui/test/2.6.0"
            old_artifact.mkdir(parents=True)
            wrapper = root / "mvnw"
            wrapper.write_text(
                "#!/bin/sh\n"
                'case "$*" in\n'
                '  *-Dexpression=project.version*) printf "Maven notice\\n2.6.0\\n" ;;\n'
                '  *-Dexpression=settings.localRepository*) printf "Maven notice\\n%s\\n" "$REPO" ;;\n'
                '  *"-Prelease clean install"*) echo "install reached" >&2; exit 42 ;;\n'
                '  *) echo "unexpected command" >&2; exit 99 ;;\n'
                "esac\n",
                encoding="utf-8",
            )
            wrapper.chmod(0o755)
            result = subprocess.run(
                ["bash", str(script), str(root / "output")],
                env={**os.environ, "REPO": str(repository)},
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertEqual(result.returncode, 42, result.stdout + result.stderr)
            self.assertIn("install reached", result.stderr)
            self.assertNotIn("Maven notice", result.stdout + result.stderr)
            self.assertFalse(old_artifact.exists())

    def test_consumer_smoke_property_evaluation_keeps_diagnostics_and_exit_status(self):
        match = re.search(r"(?ms)^project_property\(\) \{\n.*?\n\}", SMOKE.read_text(encoding="utf-8"))
        self.assertIsNotNone(match)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "pom.xml").write_text("<project/>", encoding="utf-8")
            wrapper = root / "mvnw"
            wrapper.write_text(
                "#!/bin/sh\n"
                'if [ "$FAIL" = "1" ]; then\n'
                '  echo "[ERROR] Plugin org.apache.maven.plugins:maven-help-plugin could not be resolved"\n'
                '  exit 9\n'
                "fi\n"
                'printf "Maven notice\\n4.2.0\\n"\n',
                encoding="utf-8",
            )
            wrapper.chmod(0o755)
            harness = root / "run.sh"
            harness.write_text(
                "set -euo pipefail\n"
                f'REPOSITORY_ROOT="{root}"\n'
                f'MVNW="{wrapper}"\n'
                f"{match[0]}\n"
                'VALUE="$(project_property spring-boot.version)"\n'
                'printf "VALUE=%s\\n" "$VALUE"\n',
                encoding="utf-8",
            )
            ok = subprocess.run(["bash", str(harness)], env={**os.environ, "FAIL": "0"}, text=True, capture_output=True)
            self.assertEqual(ok.returncode, 0, ok.stderr)
            self.assertEqual(ok.stdout, "VALUE=4.2.0\n")

            failed = subprocess.run(
                ["bash", str(harness)], env={**os.environ, "FAIL": "1"}, text=True, capture_output=True
            )
            self.assertEqual(failed.returncode, 9, failed.stdout + failed.stderr)
            self.assertIn("Maven help:evaluate failed for spring-boot.version:", failed.stderr)
            self.assertIn("maven-help-plugin could not be resolved", failed.stderr)
            self.assertEqual(failed.stdout, "")

    def test_maven_help_plugin_is_pinned_and_cached_and_never_piped_without_pipefail(self):
        pom = ET.parse(ROOT / "pom.xml").getroot()
        version_prop = pom.findtext("m:properties/m:maven-help-plugin.version", namespaces=NS)
        self.assertTrue(version_prop, "pom.xml must pin maven-help-plugin.version so help:evaluate does not query LATEST")
        managed = {
            plugin.findtext("m:artifactId", namespaces=NS): plugin.findtext("m:version", namespaces=NS)
            for plugin in pom.findall("m:build/m:pluginManagement/m:plugins/m:plugin", NS)
        }
        self.assertEqual(managed.get("maven-help-plugin"), "${maven-help-plugin.version}")

        build = BUILD_WORKFLOW.read_text(encoding="utf-8")
        self.assertEqual(
            build.count("help:evaluate -Dexpression=project.version >/dev/null"),
            2,
            "Both jdk17 (build) and jdk21plus (quarkus-4) Maven cache writers must warm maven-help-plugin",
        )
        self.assertIn(
            "help:evaluate -Dexpression=project.version >/dev/null",
            CROSS_PLATFORM_WORKFLOW.read_text(encoding="utf-8"),
        )
        for workflow in (ROOT / ".github/workflows").glob("*.yml"):
            if workflow.name == "release.yml":
                # release.yml sets `set -euo pipefail` at the top of every step under check-release-integrity.sh.
                continue
            text = workflow.read_text(encoding="utf-8")
            self.assertIsNone(
                re.search(r"help:evaluate[^\n]*\|[ \t]*tail", text),
                f"{workflow.name} must not pipe help:evaluate directly into tail, which hides resolution errors",
            )

    def test_published_cli_job_reuses_built_sample_artifact_without_invoking_maven(self):
        build = BUILD_WORKFLOW.read_text(encoding="utf-8")
        job = re.search(r"(?ms)^  published-cli:\n.*?(?=^  [a-z0-9-]+:\n|\Z)", build)[0]
        self.assertIn("    needs: build\n", job)
        self.assertIn("          name: bootui-spring-sample-app\n", job)
        self.assertNotIn("./mvnw", job)
        step = job.split("      - name: Run the published CLI against the Spring sample app\n", 1)[1].split(
            "\n      - name:", 1
        )[0]
        script = textwrap.dedent(step.split("        run: |\n", 1)[1])
        for sample_count in (0, 1, 2):
            with self.subTest(sample=sample_count), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                target = root / "bootui-spring-sample-app/target"
                target.mkdir(parents=True)
                for index in range(sample_count):
                    (target / f"bootui-spring-sample-app-{index}.jar").touch()
                smoke = root / ".github/scripts/published-cli-smoke.sh"
                smoke.parent.mkdir(parents=True)
                smoke.write_text('#!/bin/sh\nprintf "SMOKE_ARG=%s\\n" "$1"\n', encoding="utf-8")
                smoke.chmod(0o755)
                result = subprocess.run(
                    ["bash", "-e", "-c", script],
                    cwd=root,
                    env={**os.environ, "RUNNER_TEMP": str(root / "temp")},
                    capture_output=True,
                    text=True,
                )
                if sample_count == 1:
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(
                        result.stdout, "SMOKE_ARG=bootui-spring-sample-app/target/bootui-spring-sample-app-0.jar\n"
                    )
                else:
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn("::error::Expected exactly one Spring sample jar from this build.", result.stdout)


if __name__ == "__main__":
    unittest.main()
