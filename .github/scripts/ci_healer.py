#!/usr/bin/env python3
"""Deterministic CI failure collector and fail-closed rerun validator for CI Healer."""

from __future__ import annotations

import argparse
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from typing import Any


ALLOWED_WORKFLOW_PATHS = frozenset(
    {
        ".github/workflows/build.yml",
        ".github/workflows/jdk-compatibility.yml",
        ".github/workflows/cross-platform.yml",
        ".github/workflows/docs-browser.yml",
        ".github/workflows/osv-live-smoke.yml",
        ".github/workflows/windows-installer.yml",
        ".github/workflows/dependency-submission.yml",
    }
)

ALLOWED_MAIN_EVENTS = frozenset({"push", "schedule", "workflow_dispatch"})
RESTARTABLE_CONCLUSIONS = frozenset({"failure", "timed_out"})

NON_BLOCKING_JOB_NAMES = frozenset(
    {
        "Focused compatibility (Java 27)",
    }
)

DETERMINISTIC_CODE_STEP_PREFIXES = (
    "Check GitHub Action references",
    "Test GitHub Action reference policy",
    "Check release workflow integrity",
    "Test release version policy and integrity guard",
    "Check CI documentation release metadata",
    "Check documentation release-status markers",
    "Check generated CI documentation and example guards",
    "Check Docker workflow expressions",
    "Check the CHANGELOG",
    "Test CI Healer triage and rerun guards",
)

MAX_RERUN_ATTEMPT = 3
MAX_RERUN_AGE_HOURS = 36
MAX_COLLECTION_DAYS = 7
MAX_RERUNS_PER_EXECUTION = 5
MAX_LOG_EXCERPT_CHARS = 3500
MAX_RUNS_TO_INSPECT_LOGS = 15
MAX_JOB_LOGS_PER_RUN = 25
GH_API_TIMEOUT_SECONDS = 30

ANSI_ESCAPE_RE = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
LOG_TIMESTAMP_RE = re.compile(r"^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z)\s?(.*)$")
WARNING_LINE_RE = re.compile(r"(?:^\s*\[WARNING\]|##\[warning\]|::warning(?:\s[^:]*)?::)", re.IGNORECASE)
RUN_ID_RE = re.compile(r"^[1-9][0-9]{0,18}$")
ATTEMPT_RE = re.compile(r"^[1-9][0-9]{0,2}$")
ERROR_LINE_RE = re.compile(
    r"(?:##\[error\]|\[ERROR\]|\bError:|\bFATAL:|\bHTTP(?:\s+Status)?[/0-9.]*:?\s*(?:429|50[0234])\b|"
    r"status code:\s*(?:429|50[0234])|Too Many Requests|timed out|ETIMEDOUT|ECONNRESET|EAI_AGAIN|"
    r"lost communication|shutdown signal|Could not transfer artifact|Failed to (?:fetch|download|upload|restore|save))",
    re.IGNORECASE,
)

CODE_FAILURE_PATTERNS = (
    re.compile(r"\[ERROR\]\s+COMPILATION ERROR\b", re.IGNORECASE),
    re.compile(r"Spotless.*following files had format violations|Run '\./mvnw spotless:apply'", re.IGNORECASE),
    re.compile(r"Code style issues found in the above file|Forgot to run Prettier", re.IGNORECASE),
    re.compile(r"(?:GitHub Action reference|Release integrity) policy (?:failed|check failed)|::error file=\.github/", re.IGNORECASE),
    re.compile(r"There are test failures\.|Tests run:\s*\d+,\s*Failures:\s*[1-9]\d*", re.IGNORECASE),
    re.compile(r"\b[1-9]\d*\s+failed\b.*playwright|Error:\s*expect\(", re.IGNORECASE),
    re.compile(r"Rule violated for bundle|Coverage checks have not been met", re.IGNORECASE),
    re.compile(r"overhead exceeds the 30\s*%\s*ceiling|cannot be checked:.*has no median", re.IGNORECASE),
    re.compile(r"^Usage:\s+", re.IGNORECASE | re.MULTILINE),
)

INFRA_SIGNATURES: tuple[tuple[str, re.Pattern[str]], ...] = (
    (
        "runner-lost-communication",
        re.compile(
            r"(?:The hosted runner:.*lost communication with the server|"
            r"The runner has received a shutdown signal|"
            r"Runner failed to allocate|runner provisioning)",
            re.IGNORECASE,
        ),
    ),
    (
        "maven-http-rate-limit",
        re.compile(
            r"(?:Could not transfer artifact|Failed to read artifact descriptor|"
            r"Non-resolvable (?:import|parent) POM|Plugin .* could not be resolved|"
            r"Failed to collect dependencies).*"
            r"(?:HTTP Status:\s*429|status code:\s*429|429\s+Too Many Requests)",
            re.IGNORECASE,
        ),
    ),
    (
        "maven-transfer-5xx-or-timeout",
        re.compile(
            r"(?:Could not transfer artifact|Failed to read artifact descriptor|"
            r"Non-resolvable (?:import|parent) POM|Plugin .* could not be resolved).*"
            r"(?:HTTP Status:\s*50[0234]|status code:\s*50[0234]|\b50[234]\s+(?:Bad Gateway|Service Unavailable|Gateway Time-?out)|"
            r"Read timed out|Connect timed out|Connection reset|Broken pipe|"
            r"Premature end of Content-Length|Temporary failure in name resolution)",
            re.IGNORECASE,
        ),
    ),
    (
        "npm-registry-transient",
        re.compile(
            r"npm (?:ERR!|error).*(?:E429|E50[0234]|ETIMEDOUT|ECONNRESET|EAI_AGAIN|"
            r"429\s+Too Many Requests|50[0234]\s+(?:Bad Gateway|Service Unavailable|Gateway Time-?out))|"
            r"registry\.npmjs\.org.*(?:\b429\b|\b50[0234]\b|ETIMEDOUT|ECONNRESET)",
            re.IGNORECASE,
        ),
    ),
    (
        "jdk-or-toolchain-download-transient",
        re.compile(
            r"(?:adoptium|foojay|azul|graalvm|playwright\.download|cdn\.playwright\.dev|ollama\.com).*"
            r"(?:\b429\b|\b50[0234]\b|timed out|ETIMEDOUT|ECONNRESET|Connection reset)",
            re.IGNORECASE,
        ),
    ),
    (
        "container-registry-transient",
        re.compile(
            r"(?:ghcr\.io|registry-1\.docker\.io|docker\.io).*"
            r"(?:\b50[0234]\b|\b429\b|TLS handshake timeout|i/o timeout|EOF|Connection reset)|"
            r"toomanyrequests:\s*You have reached your pull rate limit|"
            r"failed to copy:\s*httpReadSeeker",
            re.IGNORECASE,
        ),
    ),
    (
        "github-actions-plumbing",
        re.compile(
            r"(?:Failed to (?:save|restore) cache|Cache service responded with 5\d\d|"
            r"Unable to download artifact|Failed to upload artifact|"
            r"Snapshot submission failed|Failed to submit dependency snapshot|"
            r"Error:\s*Request timeout:\s*/repos/)",
            re.IGNORECASE,
        ),
    ),
    (
        "osv-upstream-transient",
        re.compile(
            r"api\.osv\.dev.*(?:\b50[0234]\b|\b429\b|timed out|timeout|Connection reset)",
            re.IGNORECASE,
        ),
    ),
    (
        "apt-mirror-transient",
        re.compile(
            r"(?:Failed to fetch https?://.*(?:ubuntu|debian|launchpad|microsoft)|"
            r"Hash Sum mismatch|Unable to connect to .*(?:archive|security)\.ubuntu\.com)",
            re.IGNORECASE,
        ),
    ),
    (
        "http-429-rate-limit",
        re.compile(
            r"(?:HTTP/[0-9.]+\s+429\b|HTTP Status:\s*429\b|status code:\s*429\b|"
            r"\b429\s+Too Many Requests\b|API rate limit exceeded|secondary rate limit)",
            re.IGNORECASE,
        ),
    ),
    (
        "upstream-http-5xx",
        re.compile(
            r"(?:HTTP/[0-9.]+\s+50[0234]\b|HTTP Status:\s*50[0234]\b|status code:\s*50[0234]\b|"
            r"\b50[234]\s+(?:Bad Gateway|Service Unavailable|Gateway Time-?out)\b)",
            re.IGNORECASE,
        ),
    ),
    (
        "network-timeout-or-reset",
        re.compile(
            r"\b(?:ETIMEDOUT|ECONNRESET|EAI_AGAIN|ENETUNREACH|"
            r"TLS handshake timeout|SSL_ERROR_SYSCALL)\b|"
            r"Connection reset by peer|Recv failure:\s*Connection was reset|"
            r"Read timed out|Connect timed out|Temporary failure in name resolution|"
            r"Could not resolve host",
            re.IGNORECASE,
        ),
    ),
)


class GitHubApiError(RuntimeError):
    """Raised when a GitHub API request fails or returns unexpected data."""


class GhCliClient:
    """Thin wrapper over `gh api` so all requests fail closed on non-zero exit."""

    def get_json(self, endpoint: str, params: dict[str, str | int] | None = None) -> Any:
        cmd = ["gh", "api", "-X", "GET", endpoint]
        for key, value in (params or {}).items():
            flag = "-F" if isinstance(value, int) else "-f"
            cmd.extend([flag, f"{key}={value}"])
        try:
            result = subprocess.run(
                cmd,
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=GH_API_TIMEOUT_SECONDS,
                check=False,
            )
        except subprocess.TimeoutExpired as exc:
            raise GitHubApiError(f"GET {endpoint} timed out after {GH_API_TIMEOUT_SECONDS}s") from exc
        if result.returncode != 0:
            raise GitHubApiError(
                f"GET {endpoint} failed (exit {result.returncode}): {result.stderr.strip()}"
            )
        try:
            return json.loads(result.stdout)
        except json.JSONDecodeError as exc:
            raise GitHubApiError(f"GET {endpoint} returned invalid JSON: {exc}") from exc

    def get_text(self, endpoint: str) -> str:
        try:
            result = subprocess.run(
                ["gh", "api", "--allow-escape-sequences", "-X", "GET", endpoint],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                timeout=GH_API_TIMEOUT_SECONDS,
                check=False,
            )
        except subprocess.TimeoutExpired as exc:
            raise GitHubApiError(f"GET {endpoint} timed out after {GH_API_TIMEOUT_SECONDS}s") from exc
        if result.returncode != 0:
            stderr = result.stderr.decode("utf-8", errors="replace").strip()
            raise GitHubApiError(
                f"GET {endpoint} failed (exit {result.returncode}): {stderr}"
            )
        return result.stdout.decode("utf-8", errors="replace")

    def post(self, endpoint: str) -> None:
        try:
            result = subprocess.run(
                ["gh", "api", "--method", "POST", endpoint],
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                timeout=GH_API_TIMEOUT_SECONDS,
                check=False,
            )
        except subprocess.TimeoutExpired as exc:
            raise GitHubApiError(f"POST {endpoint} timed out after {GH_API_TIMEOUT_SECONDS}s") from exc
        if result.returncode != 0:
            raise GitHubApiError(
                f"POST {endpoint} failed (exit {result.returncode}): {result.stderr.strip()}"
            )


def parse_iso_utc(value: str) -> datetime:
    if not value:
        raise ValueError("Empty timestamp")
    normalized = value[:-1] + "+00:00" if value.endswith("Z") else value
    parsed = datetime.fromisoformat(normalized)
    if parsed.tzinfo is None:
        return parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc)


def sanitize_markdown_cell(value: str, max_len: int = 160) -> str:
    cleaned = re.sub(r"[\x00-\x1f\x7f`|<>[\]()]", " ", value or "")
    cleaned = " ".join(cleaned.split())
    if len(cleaned) > max_len:
        return cleaned[: max_len - 1].rstrip() + "…"
    return cleaned or "—"


def strip_step_env_headers_and_post_cleanup(raw_log: str) -> list[str]:
    cleaned = ANSI_ESCAPE_RE.sub("", raw_log or "").replace("\r\n", "\n").replace("\r", "\n")
    raw_lines = cleaned.splitlines()
    if not raw_lines:
        return []

    filtered: list[str] = []
    in_run_header = False
    for line in raw_lines:
        match = LOG_TIMESTAMP_RE.match(line)
        body = match.group(2) if match else line
        if body.startswith("Post job cleanup.") and filtered:
            break
        if body.startswith("##[group]Run "):
            in_run_header = True
            continue
        if in_run_header:
            if body.startswith("##[endgroup]"):
                in_run_header = False
            continue
        filtered.append(line)
    return filtered


def slice_failed_step_lines(raw_log: str, steps: list[dict[str, Any]] | None) -> tuple[list[str], bool]:
    """Return (relevant_lines, deterministic_code_step)."""
    lines = strip_step_env_headers_and_post_cleanup(raw_log)
    if not lines or not steps:
        return (lines, False)

    failed_steps = [
        step
        for step in steps
        if isinstance(step, dict) and step.get("conclusion") in ("failure", "timed_out")
    ]
    if not failed_steps:
        return (lines, False)

    for step in failed_steps:
        step_name = str(step.get("name") or "")
        if step_name.startswith(DETERMINISTIC_CODE_STEP_PREFIXES):
            return (lines, True)

    windows: list[tuple[datetime, datetime]] = []
    for step in failed_steps:
        started_raw = str(step.get("started_at") or "")
        completed_raw = str(step.get("completed_at") or "")
        if not started_raw or not completed_raw:
            continue
        try:
            start_dt = parse_iso_utc(started_raw) - timedelta(seconds=1)
            end_dt = parse_iso_utc(completed_raw) + timedelta(seconds=2)
            windows.append((start_dt, end_dt))
        except ValueError:
            continue

    if not windows:
        return (lines, False)

    sliced: list[str] = []
    saw_timestamp = False
    runner_kill_re = INFRA_SIGNATURES[0][1]
    for line in lines:
        match = LOG_TIMESTAMP_RE.match(line)
        if not match:
            continue
        try:
            ts = parse_iso_utc(match.group(1))
        except ValueError:
            continue
        saw_timestamp = True
        if any(start_dt <= ts <= end_dt for start_dt, end_dt in windows) or runner_kill_re.search(match.group(2)):
            sliced.append(line)

    if saw_timestamp and sliced:
        return (sliced, False)
    return (lines, False)


def extract_log_excerpt(
    raw_log: str,
    steps: list[dict[str, Any]] | None = None,
    max_chars: int = MAX_LOG_EXCERPT_CHARS,
) -> str:
    lines, _ = slice_failed_step_lines(raw_log, steps)
    if not lines:
        return ""

    error_indices: set[int] = set()
    for idx, line in enumerate(lines):
        if ERROR_LINE_RE.search(line):
            for neighbor in range(max(0, idx - 1), min(len(lines), idx + 3)):
                error_indices.add(neighbor)

    error_block = "\n".join(lines[i] for i in sorted(error_indices))
    if len(error_block) >= max_chars:
        return error_block[-max_chars:]

    tail_indices = set(range(max(0, len(lines) - 60), len(lines)))
    combined = "\n".join(lines[i] for i in sorted(error_indices | tail_indices))
    if len(combined) <= max_chars:
        return combined
    if error_block:
        remaining = max_chars - len(error_block) - 5
        tail_only = "\n".join(lines[max(0, len(lines) - 40) :])
        if remaining > 200:
            return f"{error_block}\n...\n{tail_only[-remaining:]}"
        return error_block[-max_chars:]
    return combined[-max_chars:]


def classify_job_log(
    job_name: str,
    conclusion: str,
    log_text: str,
    steps: list[dict[str, Any]] | None = None,
) -> tuple[str, str | None]:
    """Return (kind, signature) where kind is 'infra', 'code', or 'non_infra'."""
    lines, is_deterministic_code_step = slice_failed_step_lines(log_text, steps)
    if is_deterministic_code_step:
        return ("code", None)

    bodies: list[str] = []
    non_warning_bodies: list[str] = []
    for line in lines:
        match = LOG_TIMESTAMP_RE.match(line)
        body = match.group(2) if match else line
        bodies.append(body)
        if not WARNING_LINE_RE.search(body):
            non_warning_bodies.append(body)

    full_text = "\n".join(bodies)
    for pattern in CODE_FAILURE_PATTERNS:
        if pattern.search(full_text):
            return ("code", None)

    fatal_text = "\n".join(non_warning_bodies)
    for signature, pattern in INFRA_SIGNATURES:
        if pattern.search(fatal_text):
            return ("infra", signature)

    return ("non_infra", None)


def evaluate_run_jobs(
    client: Any,
    repo: str,
    run_id: int,
    run_attempt: int,
) -> dict[str, Any]:
    """Inspect all jobs for a specific run attempt and verify whether failure is infra-only."""
    jobs: list[dict[str, Any]] = []
    page = 1
    while True:
        payload = client.get_json(
            f"repos/{repo}/actions/runs/{run_id}/attempts/{run_attempt}/jobs",
            {"per_page": 100, "page": page},
        )
        batch = payload.get("jobs")
        if not isinstance(batch, list):
            raise GitHubApiError(f"Missing jobs list for run {run_id} attempt {run_attempt}")
        jobs.extend(batch)
        if len(batch) < 100:
            break
        page += 1
        if page > 5:
            raise GitHubApiError(f"Run {run_id} exceeded 500 jobs pagination guard")

    failed_blocking_jobs: list[dict[str, Any]] = []
    for job in jobs:
        name = str(job.get("name") or "")
        conclusion = str(job.get("conclusion") or "")
        if conclusion not in ("failure", "timed_out", "cancelled"):
            continue
        if name in NON_BLOCKING_JOB_NAMES:
            continue
        failed_blocking_jobs.append(job)

    if not failed_blocking_jobs:
        return {
            "infra_only": False,
            "reason": "no failed blocking jobs found",
            "signatures": [],
            "failed_jobs": [],
        }

    job_summaries: list[dict[str, Any]] = []
    upstream_overhead_infra = False
    deferred_overhead_aggregator: list[tuple[dict[str, Any], str, str]] = []
    logs_fetched = 0

    for job in failed_blocking_jobs:
        job_id = job.get("id")
        name = str(job.get("name") or "")
        conclusion = str(job.get("conclusion") or "")
        if conclusion == "cancelled":
            return {
                "infra_only": False,
                "reason": f"blocking job '{name}' was cancelled",
                "signatures": [],
                "failed_jobs": [],
            }
        if not isinstance(job_id, int):
            raise GitHubApiError(f"Missing numeric job id on run {run_id}")

        if logs_fetched >= MAX_JOB_LOGS_PER_RUN:
            return {
                "infra_only": False,
                "reason": f"run has more than {MAX_JOB_LOGS_PER_RUN} failed blocking jobs ({len(failed_blocking_jobs)} total)",
                "signatures": sorted({str(j["signature"]) for j in job_summaries if j["signature"]}),
                "failed_jobs": job_summaries,
            }

        steps = job.get("steps") if isinstance(job.get("steps"), list) else []
        raw_log = client.get_text(f"repos/{repo}/actions/jobs/{job_id}/logs")
        logs_fetched += 1
        excerpt = extract_log_excerpt(raw_log, steps)
        if name == "Agent overhead (Java 17)":
            deferred_overhead_aggregator.append((job, raw_log, excerpt))
            continue

        kind, signature = classify_job_log(name, conclusion, raw_log, steps)
        failed_steps = [
            str(step.get("name") or "")
            for step in steps
            if isinstance(step, dict) and step.get("conclusion") in ("failure", "timed_out")
        ]
        job_summaries.append(
            {
                "job_id": job_id,
                "name": name,
                "conclusion": conclusion,
                "classification": kind,
                "signature": signature,
                "failed_steps": failed_steps,
                "log_excerpt": excerpt,
            }
        )
        if name.startswith("Agent overhead leg, ") and kind == "infra":
            upstream_overhead_infra = True
        if kind != "infra":
            # Stop fetching remaining matrix logs once a blocking job is non-infra/code.
            break

    for job, raw_log, excerpt in deferred_overhead_aggregator:
        job_id = int(job["id"])
        name = str(job.get("name") or "")
        conclusion = str(job.get("conclusion") or "")
        steps = job.get("steps") if isinstance(job.get("steps"), list) else []
        kind, signature = classify_job_log(name, conclusion, raw_log, steps)
        if (
            kind != "code"
            and upstream_overhead_infra
            and re.search(r"is missing\.|Unable to download|failed", excerpt, re.IGNORECASE)
        ):
            kind = "infra"
            signature = "downstream-of-agent-overhead-leg"
        failed_steps = [
            str(step.get("name") or "")
            for step in steps
            if isinstance(step, dict) and step.get("conclusion") in ("failure", "timed_out")
        ]
        job_summaries.append(
            {
                "job_id": job_id,
                "name": name,
                "conclusion": conclusion,
                "classification": kind,
                "signature": signature,
                "failed_steps": failed_steps,
                "log_excerpt": excerpt,
            }
        )

    non_infra = [j for j in job_summaries if j["classification"] != "infra"]
    signatures = sorted(
        {
            str(j["signature"])
            for j in job_summaries
            if j["signature"] and j["signature"] != "downstream-of-agent-overhead-leg"
        }
    )
    if not signatures and not non_infra:
        signatures = ["transient-infrastructure-failure"]

    if non_infra:
        names = ", ".join(f"{j['name']} ({j['classification']})" for j in non_infra)
        return {
            "infra_only": False,
            "reason": f"non-infrastructure job failure(s): {names}",
            "signatures": signatures,
            "failed_jobs": job_summaries,
        }

    return {
        "infra_only": True,
        "reason": ", ".join(signatures),
        "signatures": signatures,
        "failed_jobs": job_summaries,
    }


def is_in_scope_run_metadata(run: dict[str, Any], repo: str) -> tuple[bool, str]:
    run_repo = ((run.get("repository") or {}).get("full_name")) or ""
    if run_repo != repo:
        return (False, f"repository '{run_repo}' != '{repo}'")

    workflow_path = str(run.get("path") or "")
    if workflow_path not in ALLOWED_WORKFLOW_PATHS:
        return (False, f"workflow '{workflow_path}' is not in the CI Healer allowlist")

    status = str(run.get("status") or "")
    conclusion = str(run.get("conclusion") or "")
    if status != "completed" or conclusion not in RESTARTABLE_CONCLUSIONS:
        return (False, f"status/conclusion is {status}/{conclusion}")

    head_repo_obj = run.get("head_repository")
    head_repo = (head_repo_obj.get("full_name") if isinstance(head_repo_obj, dict) else "") or ""
    event = str(run.get("event") or "")
    head_branch = str(run.get("head_branch") or "")

    if head_branch == "main" and event in ALLOWED_MAIN_EVENTS:
        if head_repo and head_repo != repo:
            return (False, f"fork head_repository '{head_repo}'")
        return (True, "main")

    if event == "pull_request":
        if head_repo != repo:
            return (False, f"fork or missing head_repository '{head_repo}'")
        if not head_branch or head_branch in ("main", "v2"):
            return (False, f"disallowed PR head_branch '{head_branch}'")
        prs = run.get("pull_requests") or []
        if prs and isinstance(prs, list):
            bases = {
                str(((pr.get("base") or {}).get("ref")) or "")
                for pr in prs
                if isinstance(pr, dict)
            }
            if bases and "main" not in bases:
                return (False, f"PR base ref {sorted(bases)} does not target main")
        return (True, "pull_request")

    return (False, f"out-of-scope event='{event}' branch='{head_branch}'")


def check_live_rerun_eligibility(
    client: Any,
    repo: str,
    run: dict[str, Any],
    *,
    now: datetime,
    expected_attempt: int | None = None,
    cached_main_sha: str | None = None,
) -> tuple[bool, str]:
    ok, scope_or_reason = is_in_scope_run_metadata(run, repo)
    if not ok:
        return (False, scope_or_reason)

    run_id = int(run["id"])
    run_attempt = run.get("run_attempt")
    if not isinstance(run_attempt, int) or run_attempt < 1:
        return (False, f"invalid run_attempt '{run_attempt}'")
    if expected_attempt is not None and run_attempt != expected_attempt:
        return (
            False,
            f"run_attempt changed from observed {expected_attempt} to {run_attempt}",
        )
    if run_attempt >= MAX_RERUN_ATTEMPT:
        return (False, f"run_attempt {run_attempt} reached limit (< {MAX_RERUN_ATTEMPT})")

    created_raw = str(run.get("created_at") or "")
    try:
        created_at = parse_iso_utc(created_raw)
    except ValueError as exc:
        return (False, f"invalid created_at '{created_raw}': {exc}")

    if now - created_at > timedelta(hours=MAX_RERUN_AGE_HOURS):
        return (False, f"older than {MAX_RERUN_AGE_HOURS}h ({created_raw})")

    workflow_id = run.get("workflow_id")
    if not isinstance(workflow_id, int):
        return (False, "missing numeric workflow_id")

    head_sha = str(run.get("head_sha") or "")
    head_branch = str(run.get("head_branch") or "")
    if not head_sha:
        return (False, "missing head_sha")

    if scope_or_reason == "main":
        main_sha = cached_main_sha
        if not main_sha:
            ref_payload = client.get_json(f"repos/{repo}/git/ref/heads/main")
            main_sha = str(((ref_payload.get("object") or {}).get("sha")) or "")
            if not main_sha:
                raise GitHubApiError("Missing object.sha for refs/heads/main")
        if head_sha != main_sha:
            return (False, f"stale main commit {head_sha[:12]} (current main is {main_sha[:12]})")

        wf_runs_payload = client.get_json(
            f"repos/{repo}/actions/workflows/{workflow_id}/runs",
            {"branch": "main", "per_page": 30},
        )
        wf_runs = wf_runs_payload.get("workflow_runs")
        if not isinstance(wf_runs, list):
            raise GitHubApiError(f"Missing workflow_runs for workflow {workflow_id}")

        for candidate in wf_runs:
            cand_id = candidate.get("id")
            if not isinstance(cand_id, int) or cand_id == run_id:
                continue
            cand_event = str(candidate.get("event") or "")
            cand_head_repo = ((candidate.get("head_repository") or {}).get("full_name")) or ""
            if cand_event not in ALLOWED_MAIN_EVENTS or (cand_head_repo and cand_head_repo != repo):
                continue
            cand_created = parse_iso_utc(str(candidate.get("created_at") or ""))
            if (cand_created, cand_id) > (created_at, run_id):
                return (False, f"superseded by newer main run {cand_id}")
        return (True, "eligible main run")

    owner = repo.split("/", 1)[0]
    prs = client.get_json(
        f"repos/{repo}/pulls",
        {
            "state": "open",
            "base": "main",
            "head": f"{owner}:{head_branch}",
            "per_page": 10,
        },
    )
    if not isinstance(prs, list):
        raise GitHubApiError("Expected JSON list from pulls endpoint")

    run_pr_numbers = {
        int(pr["number"])
        for pr in (run.get("pull_requests") or [])
        if isinstance(pr, dict) and isinstance(pr.get("number"), int)
    }

    matching_prs = [
        pr
        for pr in prs
        if isinstance(pr, dict)
        and ((pr.get("base") or {}).get("ref") == "main")
        and (((pr.get("head") or {}).get("repo") or {}).get("full_name") in ("", repo))
        and ((pr.get("head") or {}).get("sha") == head_sha)
        and (not run_pr_numbers or pr.get("number") in run_pr_numbers)
    ]
    if not matching_prs:
        return (
            False,
            f"head_sha {head_sha[:12]} is not the current head of an open same-repo PR into main",
        )

    sha_runs_payload = client.get_json(
        f"repos/{repo}/actions/workflows/{workflow_id}/runs",
        {"head_sha": head_sha, "per_page": 30},
    )
    sha_runs = sha_runs_payload.get("workflow_runs")
    if not isinstance(sha_runs, list):
        raise GitHubApiError(f"Missing workflow_runs for head_sha {head_sha}")

    for candidate in sha_runs:
        cand_id = candidate.get("id")
        if not isinstance(cand_id, int) or cand_id == run_id:
            continue
        if str(candidate.get("event") or "") != "pull_request":
            continue
        cand_created = parse_iso_utc(str(candidate.get("created_at") or ""))
        if (cand_created, cand_id) > (created_at, run_id):
            return (False, f"superseded by newer PR run {cand_id} on {head_sha[:12]}")

    return (True, f"eligible PR #{matching_prs[0].get('number')} run")


def collect_triage_report(
    client: Any,
    repo: str,
    *,
    now: datetime | None = None,
) -> dict[str, Any]:
    current_time = now or datetime.now(timezone.utc)
    cutoff_7d = current_time - timedelta(days=MAX_COLLECTION_DAYS)
    cutoff_iso = cutoff_7d.strftime("%Y-%m-%dT%H:%M:%SZ")

    ref_payload = client.get_json(f"repos/{repo}/git/ref/heads/main")
    main_sha = str(((ref_payload.get("object") or {}).get("sha")) or "")
    if not main_sha:
        raise GitHubApiError("Missing object.sha for refs/heads/main")

    candidate_runs: list[dict[str, Any]] = []
    for conclusion in sorted(RESTARTABLE_CONCLUSIONS):
        page = 1
        while page <= 3:
            payload = client.get_json(
                f"repos/{repo}/actions/runs",
                {"status": conclusion, "created": f">={cutoff_iso}", "per_page": 100, "page": page},
            )
            batch = payload.get("workflow_runs")
            if not isinstance(batch, list):
                raise GitHubApiError(f"Missing workflow_runs for status={conclusion}")
            for run in batch:
                ok, _ = is_in_scope_run_metadata(run, repo)
                if ok:
                    candidate_runs.append(run)
            if len(batch) < 100:
                break
            page += 1

    dedup_by_id: dict[int, dict[str, Any]] = {}
    for run in candidate_runs:
        run_id = run.get("id")
        if isinstance(run_id, int):
            dedup_by_id[run_id] = run

    ordered_runs = sorted(
        dedup_by_id.values(),
        key=lambda r: (str(r.get("created_at") or ""), int(r["id"])),
        reverse=True,
    )[:MAX_RUNS_TO_INSPECT_LOGS]

    inspected_runs: list[dict[str, Any]] = []
    eligible_reruns: list[dict[str, Any]] = []
    by_signature: dict[str, list[dict[str, Any]]] = {}

    for run in ordered_runs:
        run_id = int(run["id"])
        run_attempt = int(run.get("run_attempt") or 1)
        created_at = str(run.get("created_at") or "")
        try:
            rerun_ok, rerun_note = check_live_rerun_eligibility(
                client,
                repo,
                run,
                now=current_time,
                cached_main_sha=main_sha,
            )
            job_eval = evaluate_run_jobs(client, repo, run_id, run_attempt)
        except (GitHubApiError, ValueError) as exc:
            inspected_runs.append(
                {
                    "run_id": run_id,
                    "run_attempt": run_attempt,
                    "workflow_name": str(run.get("name") or ""),
                    "workflow_path": str(run.get("path") or ""),
                    "event": str(run.get("event") or ""),
                    "head_branch": str(run.get("head_branch") or ""),
                    "head_sha": str(run.get("head_sha") or ""),
                    "created_at": created_at,
                    "html_url": str(run.get("html_url") or ""),
                    "infra_only": False,
                    "classification_summary": f"inspection error: {exc}",
                    "signatures": [],
                    "rerun_eligible": False,
                    "rerun_eligibility_note": f"inspection error: {exc}",
                    "failed_jobs": [],
                }
            )
            continue

        record = {
            "run_id": run_id,
            "run_attempt": run_attempt,
            "workflow_name": str(run.get("name") or ""),
            "workflow_path": str(run.get("path") or ""),
            "event": str(run.get("event") or ""),
            "head_branch": str(run.get("head_branch") or ""),
            "head_sha": str(run.get("head_sha") or ""),
            "created_at": created_at,
            "html_url": str(run.get("html_url") or ""),
            "infra_only": job_eval["infra_only"],
            "classification_summary": job_eval["reason"],
            "signatures": job_eval["signatures"],
            "rerun_eligible": bool(rerun_ok and job_eval["infra_only"]),
            "rerun_eligibility_note": rerun_note if job_eval["infra_only"] else job_eval["reason"],
            "failed_jobs": job_eval["failed_jobs"],
        }
        inspected_runs.append(record)
        if record["rerun_eligible"]:
            eligible_reruns.append(
                {
                    "run_id": run_id,
                    "run_attempt": run_attempt,
                    "workflow_name": record["workflow_name"],
                    "head_branch": record["head_branch"],
                    "head_sha": record["head_sha"],
                    "signatures": record["signatures"],
                    "html_url": record["html_url"],
                }
            )
        for sig in job_eval["signatures"]:
            by_signature.setdefault(sig, []).append(
                {
                    "run_id": run_id,
                    "workflow_name": record["workflow_name"],
                    "workflow_path": record["workflow_path"],
                    "head_branch": record["head_branch"],
                    "head_sha": record["head_sha"],
                    "created_at": created_at,
                    "day": created_at[:10],
                    "html_url": record["html_url"],
                }
            )

    signature_clusters: list[dict[str, Any]] = []
    for sig, occurrences in sorted(by_signature.items()):
        distinct_runs = {item["run_id"] for item in occurrences}
        distinct_commits = {item["head_sha"] for item in occurrences if item["head_sha"]}
        distinct_days = {item["day"] for item in occurrences if item["day"]}
        recurring = len(distinct_runs) >= 3 and (
            len(distinct_commits) >= 2 or len(distinct_days) >= 2
        )
        signature_clusters.append(
            {
                "signature": sig,
                "total_runs": len(distinct_runs),
                "distinct_commits": len(distinct_commits),
                "distinct_days": len(distinct_days),
                "meets_fix_pr_threshold": recurring,
                "runs": occurrences,
            }
        )

    return {
        "generated_at": current_time.strftime("%Y-%m-%dT%H:%M:%SZ"),
        "repository": repo,
        "main_head_sha": main_sha,
        "window_days": MAX_COLLECTION_DAYS,
        "rerun_max_age_hours": MAX_RERUN_AGE_HOURS,
        "inspected_failed_run_count": len(inspected_runs),
        "eligible_reruns": eligible_reruns,
        "signature_clusters": signature_clusters,
        "inspected_runs": inspected_runs,
    }


def sync_cache_memory_state(
    state_path: Path,
    report: dict[str, Any] | None,
    *,
    now: datetime | None = None,
) -> dict[str, Any]:
    """Load, normalize, prune (14d), and persist schema-valid cache-memory state.json."""
    current_time = now or datetime.now(timezone.utc)
    cutoff_14d = current_time - timedelta(days=14)
    now_iso = current_time.strftime("%Y-%m-%dT%H:%M:%SZ")

    raw: Any = None
    if state_path.is_file():
        try:
            raw = json.loads(state_path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            raw = None

    if not isinstance(raw, dict):
        raw = {}

    def within_14d(ts_str: str) -> bool:
        try:
            return parse_iso_utc(ts_str) >= cutoff_14d
        except ValueError:
            return False

    incident_map: dict[tuple[str, int], dict[str, Any]] = {}
    for item in raw.get("incidents") if isinstance(raw.get("incidents"), list) else []:
        if not isinstance(item, dict):
            continue
        sig = str(item.get("signature") or "").strip()
        run_id = item.get("run_id")
        head_sha = str(item.get("head_sha") or "").strip()
        created_at = str(item.get("created_at") or "").strip()
        if (
            not sig
            or isinstance(run_id, bool)
            or not isinstance(run_id, int)
            or run_id < 1
            or not head_sha
            or not within_14d(created_at)
        ):
            continue
        normalized_inc: dict[str, Any] = {
            "signature": sig,
            "run_id": run_id,
            "head_sha": head_sha,
            "created_at": created_at,
        }
        if isinstance(item.get("workflow_path"), str) and item["workflow_path"]:
            normalized_inc["workflow_path"] = item["workflow_path"]
        if isinstance(item.get("head_branch"), str) and item["head_branch"]:
            normalized_inc["head_branch"] = item["head_branch"]
        incident_map[(sig, run_id)] = normalized_inc

    if isinstance(report, dict):
        for cluster in report.get("signature_clusters") or []:
            sig = str(cluster.get("signature") or "").strip()
            for occ in cluster.get("runs") or []:
                run_id = occ.get("run_id")
                head_sha = str(occ.get("head_sha") or "").strip()
                created_at = str(occ.get("created_at") or "").strip()
                if not sig or not isinstance(run_id, int) or not head_sha or not within_14d(created_at):
                    continue
                entry: dict[str, Any] = {
                    "signature": sig,
                    "run_id": run_id,
                    "head_sha": head_sha,
                    "created_at": created_at,
                }
                if occ.get("workflow_path"):
                    entry["workflow_path"] = str(occ["workflow_path"])
                if occ.get("head_branch"):
                    entry["head_branch"] = str(occ["head_branch"])
                incident_map[(sig, run_id)] = entry

    live_attempts: dict[int, int] = {}
    if isinstance(report, dict):
        for run in report.get("inspected_runs") or []:
            if isinstance(run.get("run_id"), int) and isinstance(run.get("run_attempt"), int):
                live_attempts[run["run_id"]] = run["run_attempt"]

    requested_reruns: list[dict[str, Any]] = []
    seen_req: set[tuple[int, int]] = set()
    for item in raw.get("requested_reruns") if isinstance(raw.get("requested_reruns"), list) else []:
        if not isinstance(item, dict):
            continue
        run_id = item.get("run_id")
        req_attempt = item.get("requested_attempt")
        req_at = str(item.get("requested_at") or "").strip()
        if (
            isinstance(run_id, bool)
            or not isinstance(run_id, int)
            or isinstance(req_attempt, bool)
            or not isinstance(req_attempt, int)
            or run_id < 1
            or req_attempt < 1
            or not within_14d(req_at)
        ):
            continue
        # If the run is still at the same attempt > 2 hours after request, the previous POST skipped/failed; expire it so a retry is allowed.
        try:
            age = current_time - parse_iso_utc(req_at)
        except ValueError:
            continue
        if live_attempts.get(run_id) == req_attempt and age > timedelta(hours=2):
            continue
        key = (run_id, req_attempt)
        if key in seen_req:
            continue
        seen_req.add(key)
        requested_reruns.append(
            {
                "run_id": run_id,
                "requested_attempt": req_attempt,
                "requested_at": req_at,
            }
        )

    proposed_signatures: list[dict[str, Any]] = []
    seen_prop: set[str] = set()
    for item in raw.get("proposed_signatures") if isinstance(raw.get("proposed_signatures"), list) else []:
        if not isinstance(item, dict):
            continue
        sig = str(item.get("signature") or "").strip()
        prop_at = str(item.get("proposed_at") or "").strip()
        if not sig or not within_14d(prop_at) or sig in seen_prop:
            continue
        seen_prop.add(sig)
        prop_entry: dict[str, Any] = {
            "signature": sig,
            "proposed_at": prop_at,
        }
        if isinstance(item.get("branch"), str) and item["branch"]:
            prop_entry["branch"] = item["branch"]
        proposed_signatures.append(prop_entry)

    state = {
        "version": 1,
        "last_checked_at": now_iso,
        "incidents": sorted(incident_map.values(), key=lambda x: (x["created_at"], x["run_id"])),
        "requested_reruns": requested_reruns,
        "proposed_signatures": proposed_signatures,
    }
    state_path.parent.mkdir(parents=True, exist_ok=True)
    state_path.write_text(json.dumps(state, indent=2) + "\n", encoding="utf-8")
    return state


def write_github_outputs(output_path: str | None, status: str, url: str = "") -> None:
    if not output_path:
        return
    with open(output_path, "a", encoding="utf-8") as handle:
        handle.write(f"status={status}\n")
        if url:
            handle.write(f"url={url}\n")


def append_step_summary(summary_path: str | None, rows: list[str], server_url: str, repo: str, run_id: str) -> None:
    if not summary_path:
        return
    lines = [
        "### CI Healer — Failed-Job Reruns",
        "",
        "| Run | Workflow | Branch | Outcome | Reason |",
        "|---|---|---|---|---|",
        *rows,
        "",
        "<!-- gh-aw-workflow-id: ci-healer -->",
        f"> Generated by [CI Healer]({server_url}/{repo}/actions/runs/{run_id})",
        "",
    ]
    with open(summary_path, "a", encoding="utf-8") as handle:
        handle.write("\n".join(lines))


def execute_reruns(
    client: Any,
    *,
    env: dict[str, str],
    now: datetime | None = None,
) -> int:
    current_time = now or datetime.now(timezone.utc)
    gh_output = env.get("GITHUB_OUTPUT")
    step_summary = env.get("GITHUB_STEP_SUMMARY")
    repo = env.get("GITHUB_REPOSITORY", "")
    server_url = env.get("GITHUB_SERVER_URL", "https://github.com")
    caller_run_id = env.get("GITHUB_RUN_ID", "0")
    staged = env.get("GH_AW_SAFE_OUTPUTS_STAGED", "false").lower() == "true"

    if not repo or "/" not in repo:
        print("::error::GITHUB_REPOSITORY is missing or invalid.", file=sys.stderr)
        write_github_outputs(gh_output, "failure")
        return 1

    if env.get("GH_AW_RUN_DETECTION") == "true" and env.get("GH_AW_DETECTION_CONCLUSION") != "success":
        conclusion = env.get("GH_AW_DETECTION_CONCLUSION", "")
        print(f"::warning::Skipping rerun_failed_jobs: threat detection conclusion is '{conclusion}'.")
        write_github_outputs(gh_output, "skipped")
        return 0

    agent_output_path = env.get("GH_AW_AGENT_OUTPUT", "")
    if not agent_output_path or not Path(agent_output_path).is_file():
        print("No agent output file present; nothing to rerun.")
        write_github_outputs(gh_output, "skipped")
        return 0

    try:
        payload = json.loads(Path(agent_output_path).read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        print(f"::error::Failed to parse GH_AW_AGENT_OUTPUT: {exc}", file=sys.stderr)
        write_github_outputs(gh_output, "failure")
        return 1

    raw_items = payload.get("items") if isinstance(payload, dict) else []
    items = [
        item
        for item in (raw_items or [])
        if isinstance(item, dict) and item.get("type") == "rerun_failed_jobs"
    ]
    if not items:
        print("No rerun_failed_jobs items emitted.")
        write_github_outputs(gh_output, "skipped")
        return 0

    seen_runs: set[int] = set()
    processed = 0
    failures = 0
    last_url = ""
    rows: list[str] = []

    for item in items:
        raw_run_id = str(item.get("run_id") or "").strip()
        raw_attempt = str(item.get("run_attempt") or "").strip()
        safe_reason = sanitize_markdown_cell(str(item.get("reason") or ""))

        if not RUN_ID_RE.match(raw_run_id):
            print(f"::warning::Skipping invalid run_id '{raw_run_id}'.")
            continue
        if not ATTEMPT_RE.match(raw_attempt):
            print(f"::warning::Skipping run {raw_run_id}: invalid or missing run_attempt '{raw_attempt}'.")
            rows.append(f"| `{raw_run_id}` | — | — | Skipped (invalid attempt) | {safe_reason} |")
            continue

        run_id = int(raw_run_id)
        expected_attempt = int(raw_attempt)
        if run_id in seen_runs:
            continue
        seen_runs.add(run_id)

        if processed >= MAX_RERUNS_PER_EXECUTION:
            print(f"::warning::Reached per-run cap of {MAX_RERUNS_PER_EXECUTION}; skipping run {run_id}.")
            rows.append(
                f"| `{run_id}` | — | — | Skipped (cap {MAX_RERUNS_PER_EXECUTION} reached) | {safe_reason} |"
            )
            continue

        if staged:
            print(f"[staged] Would validate and rerun failed jobs for run {run_id} (attempt {expected_attempt}).")
            rows.append(f"| `{run_id}` | — | — | Staged preview | {safe_reason} |")
            continue

        try:
            run = client.get_json(f"repos/{repo}/actions/runs/{run_id}")
            html_url = str(run.get("html_url") or f"{server_url}/{repo}/actions/runs/{run_id}")
            wf_cell = sanitize_markdown_cell(str(run.get("name") or ""), max_len=60)
            branch_cell = sanitize_markdown_cell(str(run.get("head_branch") or ""), max_len=60)

            eligible, eligibility_reason = check_live_rerun_eligibility(
                client,
                repo,
                run,
                now=current_time,
                expected_attempt=expected_attempt,
            )
            if not eligible:
                note = sanitize_markdown_cell(eligibility_reason, max_len=100)
                print(f"::warning::Skipping run {run_id}: {eligibility_reason}.")
                rows.append(f"| [`{run_id}`]({html_url}) | {wf_cell} | `{branch_cell}` | Skipped ({note}) | {safe_reason} |")
                continue

            job_eval = evaluate_run_jobs(client, repo, run_id, expected_attempt)
            if not job_eval["infra_only"]:
                note = sanitize_markdown_cell(job_eval["reason"], max_len=100)
                print(f"::warning::Skipping run {run_id}: {job_eval['reason']}.")
                rows.append(f"| [`{run_id}`]({html_url}) | {wf_cell} | `{branch_cell}` | Skipped ({note}) | {safe_reason} |")
                continue

            # Re-verify live attempt and branch/PR head right before POST in case state changed during log inspection.
            refreshed_run = client.get_json(f"repos/{repo}/actions/runs/{run_id}")
            still_eligible, refresh_reason = check_live_rerun_eligibility(
                client,
                repo,
                refreshed_run,
                now=current_time,
                expected_attempt=expected_attempt,
            )
            if not still_eligible:
                note = sanitize_markdown_cell(refresh_reason, max_len=100)
                print(f"::warning::Skipping run {run_id} on pre-POST recheck: {refresh_reason}.")
                rows.append(f"| [`{run_id}`]({html_url}) | {wf_cell} | `{branch_cell}` | Skipped ({note}) | {safe_reason} |")
                continue
        except GitHubApiError as exc:
            note = sanitize_markdown_cell(str(exc), max_len=100)
            print(f"::warning::Skipping run {run_id} (fail-closed API lookup error): {exc}")
            rows.append(f"| `{run_id}` | — | — | Skipped (API lookup error: {note}) | {safe_reason} |")
            continue

        try:
            client.post(f"repos/{repo}/actions/runs/{run_id}/rerun-failed-jobs")
            processed += 1
            last_url = html_url
            verified_sigs = sanitize_markdown_cell(", ".join(job_eval["signatures"]), max_len=100)
            print(f"Triggered rerun-failed-jobs for run {run_id} ({wf_cell} on {branch_cell}): {html_url}")
            rows.append(
                f"| [`{run_id}`]({html_url}) | {wf_cell} | `{branch_cell}` | Rerun triggered ({verified_sigs}) | {safe_reason} |"
            )
        except GitHubApiError as exc:
            failures += 1
            print(f"::error::Failed to rerun failed jobs for run {run_id}: {exc}", file=sys.stderr)
            rows.append(f"| [`{run_id}`]({html_url}) | {wf_cell} | `{branch_cell}` | POST error | {safe_reason} |")

    append_step_summary(step_summary, rows, server_url, repo, caller_run_id)
    if failures > 0:
        write_github_outputs(gh_output, "failure")
        return 1
    if processed > 0:
        write_github_outputs(gh_output, "success", last_url)
        return 0
    write_github_outputs(gh_output, "skipped")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)

    collect_parser = subparsers.add_parser("collect", help="Collect 7-day CI failure triage JSON.")
    collect_parser.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", ""), help="owner/repo")
    collect_parser.add_argument("--output", required=True, help="Output JSON path")
    collect_parser.add_argument(
        "--state-file",
        default="/tmp/gh-aw/cache-memory/state.json",
        help="Path to cache-memory state.json to initialize and normalize",
    )

    subparsers.add_parser("rerun", help="Validate and execute rerun_failed_jobs safe outputs.")

    args = parser.parse_args(argv)
    client = GhCliClient()

    if args.command == "collect":
        if not args.repo or "/" not in args.repo:
            print("Missing or invalid --repo / GITHUB_REPOSITORY.", file=sys.stderr)
            return 2
        output_path = Path(args.output)
        output_path.parent.mkdir(parents=True, exist_ok=True)
        state_path = Path(args.state_file) if args.state_file else None
        try:
            report = collect_triage_report(client, args.repo)
        except GitHubApiError as exc:
            report = {
                "generated_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "repository": args.repo,
                "collection_error": str(exc),
                "inspected_failed_run_count": 0,
                "eligible_reruns": [],
                "signature_clusters": [],
                "inspected_runs": [],
            }
            if state_path is not None:
                sync_cache_memory_state(state_path, None)
            output_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
            print(f"::warning::CI Healer triage collection failed: {exc}", file=sys.stderr)
            return 0
        if state_path is not None:
            sync_cache_memory_state(state_path, report)
        output_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print(
            f"Wrote CI triage report to {output_path}: "
            f"{report['inspected_failed_run_count']} in-scope failed run(s), "
            f"{len(report['eligible_reruns'])} eligible rerun(s)."
        )
        return 0

    return execute_reruns(client, env=dict(os.environ))


if __name__ == "__main__":
    sys.exit(main())
