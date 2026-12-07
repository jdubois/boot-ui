"""Regression tests for staging failures before the publication reactor runs."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
STAGE = ROOT / ".github/scripts/stage-release-candidate.sh"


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


if __name__ == "__main__":
    unittest.main()
