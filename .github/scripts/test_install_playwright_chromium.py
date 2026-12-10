"""Offline unit tests for .github/scripts/install-playwright-chromium.sh."""

import os
from pathlib import Path
import stat
import subprocess
import tempfile
import textwrap
import unittest


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / ".github/scripts/install-playwright-chromium.sh"


def write_executable(path: Path, body: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("#!/usr/bin/env bash\nset -euo pipefail\n" + textwrap.dedent(body), encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


class InstallPlaywrightChromiumTests(unittest.TestCase):
    def run_script(self, workspace: Path, extra_env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
        bin_dir = workspace / "fake-bin"
        archives = workspace / "archives"
        sources_dir = workspace / "sources.list.d"
        os_release = workspace / "os-release"
        keyring = workspace / "ubuntu-archive-keyring.gpg"
        env = {
            **os.environ,
            "PATH": f"{bin_dir}:{os.environ.get('PATH', '')}",
            "PLAYWRIGHT_BIN": str(workspace / "node_modules/.bin/playwright"),
            "PLAYWRIGHT_APT_ARCHIVES": str(archives),
            "PLAYWRIGHT_SUDO": "",
            "PLAYWRIGHT_OS_RELEASE": str(os_release),
            "PLAYWRIGHT_APT_SOURCES_DIR": str(sources_dir),
            "PLAYWRIGHT_UBUNTU_KEYRING": str(keyring),
            "FAKE_STATE_DIR": str(workspace / "state"),
        }
        if extra_env:
            env.update(extra_env)
        (workspace / "state").mkdir(parents=True, exist_ok=True)
        return subprocess.run(
            ["bash", str(SCRIPT)],
            cwd=workspace,
            env=env,
            capture_output=True,
            text=True,
        )

    def test_warm_cached_debs_succeed_offline_even_when_apt_lists_lack_ubuntu_universe(self):
        with tempfile.TemporaryDirectory() as tmp:
            ws = Path(tmp)
            archives = ws / "archives"
            archives.mkdir(parents=True)
            (archives / "fonts-unifont_1_all.deb").write_bytes(b"deb1")
            (archives / "fonts-freefont-ttf_1_all.deb").write_bytes(b"deb2")

            write_executable(
                ws / "fake-bin/dpkg",
                """
                if [[ "${1:-}" == "-i" ]]; then
                  shift
                  printf 'dpkg -i %s\\n' "$*" >> "$FAKE_STATE_DIR/calls.log"
                  touch "$FAKE_STATE_DIR/debs-installed"
                  exit 0
                fi
                exit 1
                """,
            )
            write_executable(
                ws / "fake-bin/apt-get",
                """
                printf 'apt-get %s\\n' "$*" >> "$FAKE_STATE_DIR/calls.log"
                exit 100
                """,
            )
            write_executable(
                ws / "node_modules/.bin/playwright",
                """
                printf 'playwright %s\\n' "$*" >> "$FAKE_STATE_DIR/calls.log"
                if [[ "$*" == "install chromium" ]]; then
                  exit 0
                fi
                if [[ "$*" == "install-deps --dry-run chromium" ]]; then
                  if [[ -f "$FAKE_STATE_DIR/debs-installed" ]]; then
                    exit 0
                  fi
                  echo "Failed to install browser dependencies" >&2
                  echo "Error: 'apt-get install -s' exited with code 100:" >&2
                  echo "E: Unable to locate package fonts-unifont" >&2
                  echo "E: Package 'fonts-freefont-ttf' has no installation candidate" >&2
                  exit 1
                fi
                exit 1
                """,
            )

            result = self.run_script(ws)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("installed from cached .deb packages", result.stdout)
            calls = (ws / "state/calls.log").read_text(encoding="utf-8")
            self.assertIn("dpkg -i", calls)
            self.assertNotIn("apt-get", calls)

    def test_cold_cache_with_missing_ubuntu_sources_adds_signed_fallback_caches_debs_and_cleans_up(self):
        with tempfile.TemporaryDirectory() as tmp:
            ws = Path(tmp)
            (ws / "os-release").write_text(
                'ID=ubuntu\nVERSION_ID="26.04"\nVERSION_CODENAME=resolute\n',
                encoding="utf-8",
            )
            (ws / "ubuntu-archive-keyring.gpg").write_bytes(b"gpg-keyring")

            write_executable(
                ws / "fake-bin/dpkg",
                """
                if [[ "${1:-}" == "--print-architecture" ]]; then
                  echo "amd64"
                  exit 0
                fi
                exit 1
                """,
            )
            write_executable(
                ws / "fake-bin/apt-get",
                """
                printf 'apt-get %s\\n' "$*" >> "$FAKE_STATE_DIR/calls.log"
                if [[ "${1:-}" == "update" ]]; then
                  if [[ -f "$PLAYWRIGHT_APT_SOURCES_DIR/playwright-ubuntu-archive.sources" ]]; then
                    cp "$PLAYWRIGHT_APT_SOURCES_DIR/playwright-ubuntu-archive.sources" "$FAKE_STATE_DIR/captured.sources"
                    touch "$FAKE_STATE_DIR/universe-indexed"
                  fi
                  exit 0
                fi
                if [[ "${1:-}" == "install" ]]; then
                  for arg in "$@"; do
                    if [[ "$arg" == Dir::Cache::Archives=* ]]; then
                      cache_dir="${arg#Dir::Cache::Archives=}"
                      touch "$cache_dir/fonts-unifont_1_all.deb"
                    fi
                  done
                  touch "$FAKE_STATE_DIR/pkgs-installed"
                  exit 0
                fi
                exit 1
                """,
            )
            write_executable(
                ws / "node_modules/.bin/playwright",
                """
                printf 'playwright %s\\n' "$*" >> "$FAKE_STATE_DIR/calls.log"
                if [[ "$*" == "install chromium" ]]; then
                  exit 0
                fi
                if [[ "$*" == "install-deps --dry-run chromium" ]]; then
                  if [[ -f "$FAKE_STATE_DIR/pkgs-installed" ]]; then
                    exit 0
                  fi
                  if [[ -f "$FAKE_STATE_DIR/universe-indexed" ]]; then
                    printf 'Missing system dependencies (2):\\n  fonts-freefont-ttf\\n  fonts-unifont\\n'
                    exit 1
                  fi
                  echo "E: Unable to locate package fonts-unifont" >&2
                  echo "E: Package 'fonts-freefont-ttf' has no installation candidate" >&2
                  exit 1
                fi
                exit 1
                """,
            )

            result = self.run_script(ws)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            captured = (ws / "state/captured.sources").read_text(encoding="utf-8")
            self.assertIn("URIs: http://archive.ubuntu.com/ubuntu/", captured)
            self.assertIn("Suites: resolute resolute-updates resolute-security", captured)
            self.assertIn("Components: main universe", captured)
            self.assertIn(f"Signed-By: {ws / 'ubuntu-archive-keyring.gpg'}", captured)
            self.assertTrue((ws / "archives/fonts-unifont_1_all.deb").is_file())
            self.assertFalse((ws / "sources.list.d/playwright-ubuntu-archive.sources").exists())

    def test_already_satisfied_dependencies_exit_without_invoking_dpkg_or_apt(self):
        with tempfile.TemporaryDirectory() as tmp:
            ws = Path(tmp)
            write_executable(
                ws / "node_modules/.bin/playwright",
                """
                printf 'playwright %s\\n' "$*" >> "$FAKE_STATE_DIR/calls.log"
                exit 0
                """,
            )

            result = self.run_script(ws)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("apt-get not needed", result.stdout)
            calls = (ws / "state/calls.log").read_text(encoding="utf-8").splitlines()
            self.assertEqual(["playwright install chromium", "playwright install-deps --dry-run chromium"], calls)


if __name__ == "__main__":
    unittest.main()
