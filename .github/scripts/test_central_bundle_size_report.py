import importlib.util
import io
import os
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest import mock


def _load_reporter():
    path = Path(__file__).resolve().with_name("report-central-bundle-size.py")
    spec = importlib.util.spec_from_file_location("report_central_bundle_size", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


REPORTER = _load_reporter()


class CentralBundleSizeReportTests(unittest.TestCase):
    def test_reports_per_artifact_totals_signature_reserve_and_step_summary(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "bundle"
            eng = root / "com/julien-dubois/bootui/bootui-engine/2.7.0"
            cli = root / "com/julien-dubois/bootui/bootui-cli/2.7.0"
            standalone = root / "com/julien-dubois/bootui/bootui-standalone/2.7.0"
            eng.mkdir(parents=True)
            cli.mkdir(parents=True)
            standalone.mkdir(parents=True)

            (eng / "bootui-engine-2.7.0.pom").write_bytes(b"p" * 100)
            (eng / "bootui-engine-2.7.0.jar").write_bytes(b"j" * 1000)
            (eng / "bootui-engine-2.7.0-sources.jar").write_bytes(b"s" * 400)
            (eng / "bootui-engine-2.7.0.jar.sha256").write_bytes(b"h" * 64)

            (cli / "bootui-cli-2.7.0.jar").write_bytes(b"c" * 200)
            (cli / "bootui-cli-2.7.0-all.jar").write_bytes(b"a" * 800)
            (cli / "bootui-cli-2.7.0-all.jar.asc").write_bytes(b"g" * 500)
            (standalone / "bootui-standalone-2.7.0.jar").write_bytes(b"j" * 300)

            summary_file = Path(tmp) / "summary.md"
            stdout = io.StringIO()
            stderr = io.StringIO()
            with mock.patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(summary_file)}, clear=False):
                with redirect_stdout(stdout), redirect_stderr(stderr):
                    rc = REPORTER.main(["report-central-bundle-size.py", str(root)])

            self.assertEqual(rc, 0)
            self.assertEqual(stderr.getvalue(), "")
            output = stdout.getvalue()
            # 3364 actual bytes + 5 unsigned payloads * 4096 B = 23,844 chargeable bytes
            self.assertIn("`23,844` / `20,000,000` bytes", output)
            self.assertIn("| `bootui-engine` | 1,000 B | 400 B | 0 B | **13,852 B** |", output)
            self.assertIn("| `bootui-cli` | 200 B | 0 B | 800 B | **5,596 B** |", output)
            self.assertIn("| `bootui-standalone` | 300 B | 0 B | 0 B | **4,396 B** |", output)
            self.assertEqual(summary_file.read_text(encoding="utf-8").strip(), output.strip())

    def test_emits_warning_above_ninety_five_percent_threshold(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "bundle"
            eng = root / "com/julien-dubois/bootui/bootui-engine/2.7.0"
            eng.mkdir(parents=True)
            (eng / "bootui-engine-2.7.0.jar").write_bytes(b"x" * 19_100_000)

            stdout = io.StringIO()
            stderr = io.StringIO()
            with mock.patch.dict(os.environ, {}, clear=False):
                os.environ.pop("GITHUB_STEP_SUMMARY", None)
                with redirect_stdout(stdout), redirect_stderr(stderr):
                    rc = REPORTER.main(["report-central-bundle-size.py", str(root)])

            self.assertEqual(rc, 0)
            self.assertIn("::warning::Staged Central bundle is at", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
