import importlib.util
import io
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("docs-release-markers.py")
SPEC = importlib.util.spec_from_file_location("docs_release_markers", SCRIPT)
markers = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(markers)


class DocsReleaseMarkersTest(unittest.TestCase):
    def repository(self, text):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        (root / "docs").mkdir()
        (root / "docs" / "page.md").write_text(text, encoding="utf-8")
        subprocess.run(["git", "init", "-q"], cwd=root, check=True)
        subprocess.run(["git", "add", "."], cwd=root, check=True)
        return root

    def run_command(self, command, text):
        out = io.StringIO()
        code = command(self.repository(text), out)
        return code, out.getvalue()

    def test_check_rejects_marker_naming_a_version_across_wrapped_blockquote_lines(self):
        code, output = self.run_command(
            markers.check,
            "# Page\n\n> **Unreleased change:** renamed; BootUI\n> 2.6.0 calls it Vulnerabilities.\n",
        )
        self.assertEqual(1, code)
        self.assertIn("docs/page.md:3:", output)
        self.assertIn("'BootUI 2.6.0'", output)

    def test_check_accepts_version_free_markers_and_historical_versions_elsewhere(self):
        code, output = self.run_command(
            markers.check,
            "Available since BootUI 2.5.0.\n\n"
            "> **Unreleased:** added after the latest release.\n\n"
            "| Rule | Note |\n|---|---|\n| A | **Unreleased.** New. |\n| B | Since BootUI 2.4.0. |\n",
        )
        self.assertEqual(0, code, output)

    def test_report_lists_each_marker_with_its_line(self):
        code, output = self.run_command(
            markers.report,
            "Intro.\n\n> **Release status:** follows `main`.\n\n| A | **Unreleased.** New. |\n",
        )
        self.assertEqual(0, code)
        self.assertIn("docs/page.md:3: > **Release status:** follows `main`.", output)
        self.assertIn("docs/page.md:5: | A | **Unreleased.** New. |", output)
        self.assertIn("2 release-status marker paragraph(s)", output)


if __name__ == "__main__":
    unittest.main()
