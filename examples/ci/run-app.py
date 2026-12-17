#!/usr/bin/env python3
"""Run a foreground application command and assess it with the adjacent BootUI policy."""

from http.client import HTTPConnection, HTTPException
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import time

from ci_support import ATTACH_ERRORS, Recipe, require, terminate


HOST, PORT = "127.0.0.1", 18080


def wait_for_cli(process, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        require(process.poll() is None, "Application exited before BootUI was ready")
        connection = HTTPConnection(HOST, PORT, timeout=2)
        try:
            connection.request("GET", "/bootui/api/cli")
            response = connection.getresponse()
            if response.status == 200:
                document = json.loads(response.read(1024 * 1024))
                require(isinstance(document, dict) and document.get("enabled") is True,
                        "Enable the BootUI CLI endpoint in the diagnostic build")
                return
        except (OSError, HTTPException):
            pass  # The application may not be listening yet.
        finally:
            connection.close()
        time.sleep(1)
    raise ValueError(f"BootUI was not ready on {HOST}:{PORT} within {timeout} seconds")


def main(command):
    recipe = Recipe(Path.cwd())
    recipe.env.update(
        SERVER_ADDRESS=HOST, SERVER_PORT=str(PORT), QUARKUS_HTTP_HOST=HOST, QUARKUS_HTTP_PORT=str(PORT),
        QUARKUS_ANALYTICS_DISABLED="true", QUARKUS_CONSOLE_ENABLED="false", QUARKUS_TEST_CONTINUOUS_TESTING="disabled",
    )
    process = None
    failure = "SETUP_FAILED"
    attach_reason = None
    try:
        timeout = int(os.environ.get("BOOTUI_STARTUP_TIMEOUT", "120"))
        require(1 <= timeout <= 600, "startup-timeout must be between 1 and 600 seconds")
        if not recipe.policy.is_file() or not os.access(recipe.policy, os.R_OK):
            failure = "ATTACH_FAILED"
            attach_reason = "POLICY_READ_FAILED"
            raise ValueError("Check the policy path and read permissions")
        # Reject a live listener, not TIME_WAIT connections left by a previous run.
        with socket.socket() as probe:
            probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            probe.bind((HOST, PORT))
        with (recipe.root / "application.log").open("w", encoding="utf-8") as log:
            process = subprocess.Popen(
                command, cwd=recipe.project, env=recipe.env, stdin=subprocess.DEVNULL,
                stdout=log, stderr=subprocess.STDOUT, start_new_session=True,
            )
            wait_for_cli(process, timeout)
            target = ["--url", f"http://{HOST}:{PORT}", "--assessment-id", recipe.assessment_id,
                      "--policy", str(recipe.policy)]
            witness = recipe.root / "witness.json"
            failure = "ATTACH_FAILED"
            code, output = recipe.cli_run(["attach", *target, "--output", str(witness)])
            if code != 0:
                match = re.search(r"^BootUI attach failed: ([A-Z_]{1,64});", output, re.MULTILINE)
                if match and match[1] in ATTACH_ERRORS:
                    attach_reason = match[1]
                raise ValueError("Could not attach to the running application")
            failure = "ASSESSMENT_INCOMPLETE"
            reports = recipe.root / "reports"
            code, _ = recipe.cli_run(["assess", *target, "--witness", str(witness), "--output-dir", str(reports)])
            recipe.stage(reports, "assessment")
            print(f"BootUI assessment exited with {code}. See summary.md in the job artifacts.")
            return code
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        detail = f"{failure}: {attach_reason}" if attach_reason else failure
        print(f"{detail}: {error}", file=sys.stderr)
        recipe.failure_reports(failure, attach_reason=attach_reason)
        return 1
    finally:
        if process is not None:
            terminate(process)
        recipe.cleanup()


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("Usage: run-app.py COMMAND [ARG ...]")
    sys.exit(main(sys.argv[1:]))
