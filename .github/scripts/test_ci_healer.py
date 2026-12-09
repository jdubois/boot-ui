import importlib.util
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import textwrap
import unittest


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / ".github/scripts/ci_healer.py"

spec = importlib.util.spec_from_file_location("ci_healer", SCRIPT)
ci_healer = importlib.util.module_from_spec(spec)
assert spec.loader is not None
spec.loader.exec_module(ci_healer)


NOW = datetime(2026, 12, 9, 10, 0, 0, tzinfo=timezone.utc)


def make_run(
    run_id: int,
    *,
    path: str = ".github/workflows/build.yml",
    name: str = "Build (Java 17 baseline)",
    repo: str = "jdubois/boot-ui",
    head_repo: str | None = "jdubois/boot-ui",
    workflow_id: int = 101,
    status: str = "completed",
    conclusion: str = "failure",
    event: str = "push",
    branch: str = "main",
    sha: str = "main-sha-current",
    created_at: str = "2026-12-09T08:00:00Z",
    attempt: int = 1,
    pull_requests: list[dict] | None = None,
) -> dict:
    return {
        "id": run_id,
        "repository": {"full_name": repo},
        "head_repository": {"full_name": head_repo} if head_repo is not None else None,
        "workflow_id": workflow_id,
        "path": path,
        "name": name,
        "status": status,
        "conclusion": conclusion,
        "event": event,
        "head_branch": branch,
        "head_sha": sha,
        "created_at": created_at,
        "run_attempt": attempt,
        "pull_requests": pull_requests or [],
        "html_url": f"https://github.com/jdubois/boot-ui/actions/runs/{run_id}",
    }


class FakeGitHubClient:
    def __init__(self, *, main_sha: str = "main-sha-current"):
        self.main_sha = main_sha
        self.runs: dict[int, dict] = {}
        self.workflow_runs: dict[tuple[int, str, str], list[dict]] = {}
        self.pulls: dict[tuple[str, str], list[dict]] = {}
        self.jobs: dict[tuple[int, int], list[dict]] = {}
        self.logs: dict[int, str] = {}
        self.fail_endpoints: set[str] = set()
        self.posts: list[str] = []
        self.list_runs_by_status: dict[str, list[dict]] = {"failure": [], "timed_out": []}

    def get_json(self, endpoint: str, params: dict | None = None):
        params = params or {}
        if endpoint in self.fail_endpoints:
            raise ci_healer.GitHubApiError(f"simulated error on {endpoint}")
        if endpoint == "repos/jdubois/boot-ui/git/ref/heads/main":
            return {"object": {"sha": self.main_sha}}
        if endpoint.startswith("repos/jdubois/boot-ui/actions/runs/") and endpoint.endswith("/jobs"):
            parts = endpoint.split("/")
            run_id = int(parts[5])
            attempt = int(parts[7])
            if int(params.get("page", 1)) > 1:
                return {"jobs": []}
            return {"jobs": self.jobs.get((run_id, attempt), [])}
        if endpoint.startswith("repos/jdubois/boot-ui/actions/runs/"):
            run_id = int(endpoint.rsplit("/", 1)[1])
            if run_id not in self.runs:
                raise ci_healer.GitHubApiError(f"404 run {run_id}")
            return self.runs[run_id]
        if endpoint == "repos/jdubois/boot-ui/actions/runs":
            if int(params.get("page", 1)) > 1:
                return {"workflow_runs": []}
            return {"workflow_runs": self.list_runs_by_status.get(str(params.get("status")), [])}
        if "/actions/workflows/" in endpoint and endpoint.endswith("/runs"):
            wf_id = int(endpoint.split("/")[5])
            key = (wf_id, str(params.get("branch", "")), str(params.get("head_sha", "")))
            if key in self.workflow_runs:
                return {"workflow_runs": self.workflow_runs[key]}
            return {"workflow_runs": [r for r in self.runs.values() if r["workflow_id"] == wf_id]}
        if endpoint == "repos/jdubois/boot-ui/pulls":
            key = (str(params.get("base", "")), str(params.get("head", "")))
            return self.pulls.get(key, [])
        raise AssertionError(f"Unhandled endpoint: {endpoint} {params}")

    def get_text(self, endpoint: str) -> str:
        if endpoint in self.fail_endpoints:
            raise ci_healer.GitHubApiError(f"simulated error on {endpoint}")
        job_id = int(endpoint.split("/")[5])
        return self.logs.get(job_id, "")

    def post(self, endpoint: str) -> None:
        if endpoint in self.fail_endpoints:
            raise ci_healer.GitHubApiError(f"simulated POST error on {endpoint}")
        self.posts.append(endpoint)


class CiHealerTests(unittest.TestCase):
    def run_executor(self, client: FakeGitHubClient, items: list[dict], extra_env: dict[str, str] | None = None):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            agent_out = tmp_path / "agent_output.json"
            gh_out = tmp_path / "gh_output.txt"
            summary = tmp_path / "summary.md"
            agent_out.write_text(json.dumps({"items": items}), encoding="utf-8")
            env = {
                "GITHUB_REPOSITORY": "jdubois/boot-ui",
                "GITHUB_SERVER_URL": "https://github.com",
                "GITHUB_RUN_ID": "999",
                "GH_AW_AGENT_OUTPUT": str(agent_out),
                "GITHUB_OUTPUT": str(gh_out),
                "GITHUB_STEP_SUMMARY": str(summary),
                "GH_AW_RUN_DETECTION": "true",
                "GH_AW_DETECTION_CONCLUSION": "success",
            }
            if extra_env:
                env.update(extra_env)
            rc = ci_healer.execute_reruns(client, env=env, now=NOW)
            return (
                rc,
                gh_out.read_text(encoding="utf-8") if gh_out.exists() else "",
                summary.read_text(encoding="utf-8") if summary.exists() else "",
            )

    def test_reruns_eligible_main_and_open_same_repo_main_pr(self):
        client = FakeGitHubClient()
        client.runs[1001] = make_run(1001)
        client.jobs[(1001, 1)] = [
            {"id": 11, "name": "Build (Java 17)", "conclusion": "failure", "steps": [{"name": "Build", "conclusion": "failure"}]},
            {"id": 12, "name": "Focused compatibility (Java 27)", "conclusion": "failure", "steps": []},
        ]
        client.logs[11] = "[ERROR] Could not transfer artifact org.acme:foo:jar:1.0 from central (https://repo.maven.apache.org/maven2): status code: 429, reason phrase: Too Many Requests (429)"
        client.logs[12] = "[ERROR] COMPILATION ERROR on Java 27 early warning"

        client.runs[1002] = make_run(
            1002,
            event="pull_request",
            branch="feat-branch",
            sha="pr-sha-current",
            pull_requests=[{"number": 42, "base": {"ref": "main"}}],
        )
        client.pulls[("main", "jdubois:feat-branch")] = [
            {
                "number": 42,
                "base": {"ref": "main"},
                "head": {"sha": "pr-sha-current", "repo": {"full_name": "jdubois/boot-ui"}},
            }
        ]
        client.jobs[(1002, 1)] = [
            {"id": 21, "name": "Build", "conclusion": "timed_out", "steps": []}
        ]
        client.logs[21] = "ERROR: ETIMEDOUT connecting to archive.ubuntu.com"

        rc, gh_out, summary = self.run_executor(
            client,
            [
                {"type": "rerun_failed_jobs", "run_id": "1001", "run_attempt": "1", "reason": "Maven 429"},
                {"type": "rerun_failed_jobs", "run_id": "1002", "run_attempt": "1", "reason": "Runner timeout"},
            ],
        )
        self.assertEqual(rc, 0)
        self.assertEqual(
            client.posts,
            [
                "repos/jdubois/boot-ui/actions/runs/1001/rerun-failed-jobs",
                "repos/jdubois/boot-ui/actions/runs/1002/rerun-failed-jobs",
            ],
        )
        self.assertIn("status=success\n", gh_out)
        self.assertIn("url=https://github.com/jdubois/boot-ui/actions/runs/1002\n", gh_out)
        self.assertIn("Rerun triggered", summary)

    def test_rejects_disallowed_workflows_v2_forks_stale_attempts_and_superseded_failures(self):
        client = FakeGitHubClient()
        # 2001: release.yml
        client.runs[2001] = make_run(2001, path=".github/workflows/release.yml", name="Release")
        # 2002: pages.yml (retains upstream release-line-gate output)
        client.runs[2002] = make_run(2002, path=".github/workflows/pages.yml", name="Pages")
        # 2003: docker-publish.yml
        client.runs[2003] = make_run(2003, path=".github/workflows/docker-publish.yml", name="Publish Docker images")
        # 2004: PR targeting v2
        client.runs[2004] = make_run(
            2004,
            event="pull_request",
            branch="v2-feature",
            sha="v2-pr-sha",
            pull_requests=[{"number": 77, "base": {"ref": "v2"}}],
        )
        # 2005: fork PR whose branch is named main
        client.runs[2005] = make_run(
            2005,
            event="pull_request",
            head_repo="contributor/boot-ui",
            branch="main",
            sha="main-sha-current",
        )
        # 2006: stale main SHA
        client.runs[2006] = make_run(2006, sha="older-main-sha")
        # 2007: superseded by a newer FAILED run on main
        client.runs[2007] = make_run(2007, workflow_id=303, created_at="2026-12-09T07:00:00Z")
        client.runs[2008] = make_run(2008, workflow_id=303, created_at="2026-12-09T09:00:00Z")
        # Make 2008 fail on test assertion so neither 2007 nor 2008 reruns!
        client.jobs[(2008, 1)] = [{"id": 81, "name": "Build", "conclusion": "failure", "steps": []}]
        client.logs[81] = "[ERROR] Tests run: 12, Failures: 1, Errors: 0"
        # 2009: observed attempt 1, but live attempt is already 2
        client.runs[2009] = make_run(2009, workflow_id=404, attempt=2)
        # 2010: older than 36h
        client.runs[2010] = make_run(2010, workflow_id=505, created_at="2026-12-07T00:00:00Z")

        items = [
            {"type": "rerun_failed_jobs", "run_id": str(rid), "run_attempt": "1", "reason": "infra"}
            for rid in range(2001, 2011)
        ]
        rc, gh_out, _ = self.run_executor(client, items)
        self.assertEqual(rc, 0)
        self.assertEqual(client.posts, [])
        self.assertEqual(gh_out, "status=skipped\n")

    def test_rejects_mixed_infra_and_code_failures_and_fails_closed_on_api_error(self):
        client = FakeGitHubClient()
        # 3001: one job Maven 429, one job unit test assertion failure -> must NOT rerun
        client.runs[3001] = make_run(3001, workflow_id=601)
        client.jobs[(3001, 1)] = [
            {"id": 31, "name": "Leg A", "conclusion": "failure", "steps": []},
            {"id": 32, "name": "Leg B", "conclusion": "failure", "steps": []},
        ]
        client.logs[31] = "Could not transfer artifact x:y:1.0 from central: status code: 429"
        client.logs[32] = "[ERROR] There are test failures."

        # 3002: workflow_runs lookup raises API error -> must fail closed (skip), never fail open!
        client.runs[3002] = make_run(3002, workflow_id=602)
        client.fail_endpoints.add("repos/jdubois/boot-ui/actions/workflows/602/runs")

        rc, gh_out, _ = self.run_executor(
            client,
            [
                {"type": "rerun_failed_jobs", "run_id": "3001", "run_attempt": "1", "reason": "mixed"},
                {"type": "rerun_failed_jobs", "run_id": "3002", "run_attempt": "1", "reason": "api err"},
            ],
        )
        self.assertEqual(rc, 0)
        self.assertEqual(client.posts, [])
        self.assertEqual(gh_out, "status=skipped\n")

    def test_allows_downstream_agent_overhead_aggregator_when_upstream_leg_failed_on_infra(self):
        client = FakeGitHubClient()
        client.runs[3500] = make_run(3500, workflow_id=650)
        client.jobs[(3500, 1)] = [
            {"id": 51, "name": "Agent overhead leg, Spring MVC (Java 17)", "conclusion": "failure", "steps": []},
            {"id": 52, "name": "Agent overhead (Java 17)", "conclusion": "failure", "steps": []},
        ]
        client.logs[51] = "Could not transfer artifact a:b:1.0: Read timed out"
        client.logs[52] = "::error::The blocking sensor's default cannot be checked: summary.properties is missing."

        rc, gh_out, _ = self.run_executor(
            client,
            [{"type": "rerun_failed_jobs", "run_id": "3500", "run_attempt": "1", "reason": "Read timed out"}],
        )
        self.assertEqual(rc, 0)
        self.assertEqual(client.posts, ["repos/jdubois/boot-ui/actions/runs/3500/rerun-failed-jobs"])
        self.assertIn("status=success\n", gh_out)

    def test_detection_warning_and_staged_mode_suppress_writes_and_sanitize_markdown(self):
        client = FakeGitHubClient()
        client.runs[4001] = make_run(4001, event="pull_request", branch="bad|branch`[x](y)")
        rc, gh_out, _ = self.run_executor(
            client,
            [{"type": "rerun_failed_jobs", "run_id": "4001", "run_attempt": "1", "reason": "429|[inject]"}],
            extra_env={"GH_AW_DETECTION_CONCLUSION": "warning"},
        )
        self.assertEqual(rc, 0)
        self.assertEqual(client.posts, [])
        self.assertEqual(gh_out, "status=skipped\n")

        rc, gh_out, summary = self.run_executor(
            client,
            [{"type": "rerun_failed_jobs", "run_id": "4001", "run_attempt": "1", "reason": "429|[inject](http://evil)"}],
            extra_env={"GH_AW_SAFE_OUTPUTS_STAGED": "true"},
        )
        self.assertEqual(rc, 0)
        self.assertEqual(client.posts, [])
        self.assertEqual(gh_out, "status=skipped\n")
        self.assertNotIn("[inject](http://evil)", summary)

    def test_collect_requires_multiple_commits_or_days_for_fix_pr_threshold(self):
        client = FakeGitHubClient()
        # Same commit bursting across 3 workflows on the same day -> NOT recurring yet!
        burst_runs = [
            make_run(5001, workflow_id=1, path=".github/workflows/build.yml", sha="same-sha", created_at="2026-12-09T08:00:00Z"),
            make_run(5002, workflow_id=2, path=".github/workflows/jdk-compatibility.yml", sha="same-sha", created_at="2026-12-09T08:01:00Z"),
            make_run(5003, workflow_id=3, path=".github/workflows/dependency-submission.yml", sha="same-sha", created_at="2026-12-09T08:02:00Z"),
        ]
        # Distinct signature across 3 runs and 2 commits -> recurring!
        recurring_runs = [
            make_run(6001, workflow_id=4, path=".github/workflows/osv-live-smoke.yml", sha="sha-a", created_at="2026-12-07T08:00:00Z"),
            make_run(6002, workflow_id=4, path=".github/workflows/osv-live-smoke.yml", sha="sha-b", created_at="2026-12-08T08:00:00Z"),
            make_run(6003, workflow_id=4, path=".github/workflows/osv-live-smoke.yml", sha="main-sha-current", created_at="2026-12-09T08:00:00Z"),
        ]
        all_runs = burst_runs + recurring_runs
        client.list_runs_by_status["failure"] = all_runs
        for idx, run in enumerate(burst_runs, start=1):
            client.runs[run["id"]] = run
            client.jobs[(run["id"], 1)] = [{"id": 500 + idx, "name": "Build", "conclusion": "failure", "steps": []}]
            client.logs[500 + idx] = "Could not transfer artifact a:b:1 from central: status code: 429, Too Many Requests"
        for idx, run in enumerate(recurring_runs, start=1):
            client.runs[run["id"]] = run
            client.jobs[(run["id"], 1)] = [{"id": 600 + idx, "name": "OSV", "conclusion": "failure", "steps": []}]
            client.logs[600 + idx] = "GET https://api.osv.dev/v1/querybatch returned HTTP/1.1 503 Service Unavailable"

        report = ci_healer.collect_triage_report(client, "jdubois/boot-ui", now=NOW)
        clusters = {c["signature"]: c for c in report["signature_clusters"]}
        self.assertFalse(clusters["maven-http-rate-limit"]["meets_fix_pr_threshold"])
        self.assertTrue(clusters["osv-upstream-transient"]["meets_fix_pr_threshold"])
        # Only 6003 has current main_head_sha among osv runs (5001..5003 have 'same-sha' != 'main-sha-current')
        self.assertEqual([r["run_id"] for r in report["eligible_reruns"]], [6003])

    def test_cli_subprocess_with_fake_gh_binary(self):
        fake_gh = textwrap.dedent(
            """\
            #!/usr/bin/env python3
            import json, os, sys
            args = sys.argv[1:]
            method = "GET"
            endpoint = None
            i = 1
            allow_esc = False
            while i < len(args):
                if args[i] == "--allow-escape-sequences":
                    allow_esc = True
                    i += 1
                elif args[i] in ("-X", "--method"):
                    method = args[i + 1]
                    i += 2
                elif args[i] in ("-f", "-F"):
                    i += 2
                else:
                    endpoint = args[i]
                    i += 1
            if endpoint and endpoint.endswith("/logs") and not allow_esc:
                sys.stderr.write("the response contains terminal escape sequences; pass --allow-escape-sequences\\n")
                sys.exit(1)
            if method == "POST":
                with open(os.environ["FAKE_POSTS"], "a", encoding="utf-8") as f:
                    f.write(endpoint + "\\n")
                sys.exit(0)
            if endpoint == "repos/jdubois/boot-ui/git/ref/heads/main":
                print(json.dumps({"object": {"sha": "abc123"}}))
            elif endpoint == "repos/jdubois/boot-ui/actions/runs/777":
                from datetime import datetime, timezone
                now_iso = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
                print(json.dumps({
                    "id": 777, "repository": {"full_name": "jdubois/boot-ui"},
                    "head_repository": {"full_name": "jdubois/boot-ui"},
                    "workflow_id": 9, "path": ".github/workflows/build.yml",
                    "name": "Build", "status": "completed", "conclusion": "failure",
                    "event": "push", "head_branch": "main", "head_sha": "abc123",
                    "created_at": now_iso, "run_attempt": 1,
                    "html_url": "https://github.com/jdubois/boot-ui/actions/runs/777"
                }))
            elif endpoint == "repos/jdubois/boot-ui/actions/workflows/9/runs":
                print(json.dumps({"workflow_runs": []}))
            elif endpoint == "repos/jdubois/boot-ui/actions/runs/777/attempts/1/jobs":
                print(json.dumps({"jobs": [{"id": 88, "name": "Build", "conclusion": "failure", "steps": []}]}))
            elif endpoint == "repos/jdubois/boot-ui/actions/jobs/88/logs":
                sys.stdout.write("The hosted runner: ubuntu-latest lost communication with the server\\n")
            else:
                sys.exit(1)
            """
        )
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            gh_bin = tmp_path / "gh"
            gh_bin.write_text(fake_gh, encoding="utf-8")
            gh_bin.chmod(0o755)
            posts = tmp_path / "posts.txt"
            posts.write_text("", encoding="utf-8")
            agent_out = tmp_path / "agent_out.json"
            agent_out.write_text(
                json.dumps(
                    {
                        "items": [
                            {
                                "type": "rerun_failed_jobs",
                                "run_id": "777",
                                "run_attempt": "1",
                                "reason": "runner lost communication",
                            }
                        ]
                    }
                ),
                encoding="utf-8",
            )
            gh_out = tmp_path / "out.txt"
            env = os.environ.copy()
            env.update(
                {
                    "PATH": f"{tmp_path}:{env['PATH']}",
                    "FAKE_POSTS": str(posts),
                    "GITHUB_REPOSITORY": "jdubois/boot-ui",
                    "GH_AW_AGENT_OUTPUT": str(agent_out),
                    "GITHUB_OUTPUT": str(gh_out),
                    "GH_AW_RUN_DETECTION": "true",
                    "GH_AW_DETECTION_CONCLUSION": "success",
                }
            )
            res = subprocess.run(
                [sys.executable, str(SCRIPT), "rerun"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(res.returncode, 0, res.stderr + res.stdout)
            self.assertEqual(
                posts.read_text(encoding="utf-8").splitlines(),
                ["repos/jdubois/boot-ui/actions/runs/777/rerun-failed-jobs"],
            )

    def test_post_job_cleanup_noise_does_not_mask_maven_http_429(self):
        noisy_log = (
            "[ERROR] The following artifacts could not be resolved: "
            "Could not transfer artifact com.github.ferstl:depgraph-maven-plugin:pom:4.0.3 "
            "from/to central (https://repo.maven.apache.org/maven2): HTTP Status: 429\n"
            "Post job cleanup.\n"
            + ("Removing includeIf git-credentials line " + ("x" * 80) + "\n") * 80
        )
        kind, sig = ci_healer.classify_job_log("Submit Maven dependencies", "failure", noisy_log)
        self.assertEqual((kind, sig), ("infra", "maven-http-rate-limit"))
        excerpt = ci_healer.extract_log_excerpt(noisy_log)
        self.assertIn("HTTP Status: 429", excerpt)
        self.assertNotIn("Post job cleanup.", excerpt)

    def test_step_env_headers_and_passing_guards_do_not_misclassify_real_logs(self):
        step_env_header = (
            "2026-12-09T08:00:01.0000000Z ##[group]Run npm test\n"
            "2026-12-09T08:00:01.0000001Z env:\n"
            "2026-12-09T08:00:01.0000002Z   MAVEN_OPTS: -Daether.transport.http.retryHandler.serviceUnavailable=429,500,502,503,504\n"
            "2026-12-09T08:00:01.0000003Z ##[endgroup]\n"
        )
        # 1. Playwright assertion failure with workflow MAVEN_OPTS header -> code, NOT maven-http-rate-limit!
        pw_log = step_env_header + "2026-12-09T08:05:00.0000000Z   1 failed [chromium] › playwright test\n"
        self.assertEqual(
            ci_healer.classify_job_log("Quarkus 3 end-to-end", "failure", pw_log),
            ("code", None),
        )

        # 2. Runner shutdown with workflow MAVEN_OPTS header -> runner-lost-communication, NOT maven-http-rate-limit!
        shutdown_log = step_env_header + "2026-12-09T08:05:00.0000000Z ##[error]The runner has received a shutdown signal.\n"
        self.assertEqual(
            ci_healer.classify_job_log("Focused compatibility (Java 21)", "failure", shutdown_log),
            ("infra", "runner-lost-communication"),
        )

        # 3. Passing action-reference & release-integrity guards followed by Maven 429 in failed build step -> infra!
        build_steps = [
            {
                "name": "Check GitHub Action references",
                "conclusion": "success",
                "started_at": "2026-12-09T08:00:00Z",
                "completed_at": "2026-12-09T08:00:05Z",
            },
            {
                "name": "Build and test with coverage",
                "conclusion": "failure",
                "started_at": "2026-12-09T08:01:00Z",
                "completed_at": "2026-12-09T08:02:00Z",
            },
        ]
        build_log = (
            "2026-12-09T08:00:02.0000000Z GitHub Action reference policy passed for 237 reference(s).\n"
            "2026-12-09T08:00:03.0000000Z Release integrity policy passed for .github/workflows/release.yml.\n"
            "2026-12-09T08:01:30.0000000Z [ERROR] Could not transfer artifact a:b:pom:1.0 from/to central: HTTP Status: 429\n"
        )
        self.assertEqual(
            ci_healer.classify_job_log("Build (Java 17)", "failure", build_log, build_steps),
            ("infra", "maven-http-rate-limit"),
        )

        # 4. Recovered 503 warning in earlier step + bare timeout in later step -> non_infra!
        timeout_steps = [
            {
                "name": "Warm cache",
                "conclusion": "success",
                "started_at": "2026-12-09T08:00:00Z",
                "completed_at": "2026-12-09T08:00:10Z",
            },
            {
                "name": "Run browser suite",
                "conclusion": "timed_out",
                "started_at": "2026-12-09T08:01:00Z",
                "completed_at": "2026-12-09T08:46:00Z",
            },
        ]
        timeout_log = (
            "2026-12-09T08:00:05.0000000Z [WARNING] HTTP/1.1 503 Service Unavailable, retrying...\n"
            "2026-12-09T08:45:59.0000000Z Waiting for selector .never-appears\n"
        )
        self.assertEqual(
            ci_healer.classify_job_log("Spring MVC e2e", "timed_out", timeout_log, timeout_steps),
            ("non_infra", None),
        )

    def test_multi_job_maven_outage_pr_number_match_and_pre_post_attempt_recheck(self):
        client = FakeGitHubClient()
        # 6 parallel jobs failing on Maven 429 in build.yml -> must still be infra_only!
        client.runs[7001] = make_run(7001, workflow_id=701)
        client.jobs[(7001, 1)] = [
            {"id": 700 + i, "name": f"Matrix leg {i}", "conclusion": "failure", "steps": []}
            for i in range(6)
        ]
        for i in range(6):
            client.logs[700 + i] = "[ERROR] Could not transfer artifact x:y:1.0 from central: status code: 429"
        eval_res = ci_healer.evaluate_run_jobs(client, "jdubois/boot-ui", 7001, 1)
        self.assertTrue(eval_res["infra_only"])

        # Run belonged to closed PR #42, while open PR on same branch/SHA is #43 -> must reject!
        client.runs[7002] = make_run(
            7002,
            event="pull_request",
            branch="reused-branch",
            sha="same-sha",
            pull_requests=[{"number": 42, "base": {"ref": "main"}}],
        )
        client.pulls[("main", "jdubois:reused-branch")] = [
            {
                "number": 43,
                "base": {"ref": "main"},
                "head": {"sha": "same-sha", "repo": {"full_name": "jdubois/boot-ui"}},
            }
        ]
        ok, reason = ci_healer.check_live_rerun_eligibility(
            client, "jdubois/boot-ui", client.runs[7002], now=NOW, expected_attempt=1
        )
        self.assertFalse(ok)
        self.assertIn("not the current head", reason)

        # Simulate run_attempt advancing during log inspection (between 1st and 2nd run GET) -> must block POST!
        class RacingClient(FakeGitHubClient):
            def __init__(self):
                super().__init__()
                self.run_fetches = 0

            def get_json(self, endpoint: str, params: dict | None = None):
                if endpoint == "repos/jdubois/boot-ui/actions/runs/7003":
                    self.run_fetches += 1
                    attempt = 1 if self.run_fetches == 1 else 2
                    return make_run(7003, workflow_id=703, attempt=attempt)
                return super().get_json(endpoint, params)

        racing = RacingClient()
        racing.runs[7003] = make_run(7003, workflow_id=703, attempt=1)
        racing.jobs[(7003, 1)] = [{"id": 731, "name": "Build", "conclusion": "failure", "steps": []}]
        racing.logs[731] = "[ERROR] Could not transfer artifact x:y:1.0 from central: status code: 429"
        rc, gh_out, _ = self.run_executor(
            racing,
            [{"type": "rerun_failed_jobs", "run_id": "7003", "run_attempt": "1", "reason": "Maven 429"}],
        )
        self.assertEqual(rc, 0)
        self.assertEqual(racing.posts, [])
        self.assertEqual(gh_out, "status=skipped\n")

    def test_per_run_error_isolation_and_state_json_normalization(self):
        client = FakeGitHubClient()
        broken = make_run(8001, workflow_id=801, sha="old-sha", created_at="2026-12-09T07:00:00Z")
        healthy = make_run(8002, workflow_id=802, sha="main-sha-current", created_at="2026-12-09T08:00:00Z")
        client.list_runs_by_status["failure"] = [broken, healthy]
        client.runs[8001] = broken
        client.runs[8002] = healthy
        client.jobs[(8001, 1)] = [{"id": 811, "name": "Build", "conclusion": "failure", "steps": []}]
        client.fail_endpoints.add("repos/jdubois/boot-ui/actions/jobs/811/logs")
        client.jobs[(8002, 1)] = [{"id": 812, "name": "Build", "conclusion": "failure", "steps": []}]
        client.logs[812] = "[ERROR] Could not transfer artifact a:b:1.0 from central: HTTP Status: 429"

        report = ci_healer.collect_triage_report(client, "jdubois/boot-ui", now=NOW)
        self.assertEqual([r["run_id"] for r in report["eligible_reruns"]], [8002])

        with tempfile.TemporaryDirectory() as tmp:
            state_path = Path(tmp) / "state.json"
            state_path.write_text(
                json.dumps(
                    {
                        "version": 1,
                        "extra_top_key": "dropped",
                        "incidents": [
                            {
                                "signature": "maven-http-rate-limit",
                                "run_id": 7999,
                                "head_sha": "sha1",
                                "created_at": "2026-12-08T08:00:00Z",
                                "extra_field": "dropped",
                            },
                            {
                                "signature": "expired-sig",
                                "run_id": 7000,
                                "head_sha": "sha0",
                                "created_at": "2026-11-01T00:00:00Z",
                            },
                        ],
                        "requested_reruns": [
                            {"run_id": 8002, "requested_attempt": 1, "requested_at": "2026-12-09T05:00:00Z"},
                            {"run_id": 9000, "requested_attempt": 1, "requested_at": "2026-12-09T09:30:00Z"},
                        ],
                        "proposed_signatures": [
                            {"signature": "osv-upstream-transient", "proposed_at": "2026-12-08T10:00:00Z", "extra": 1}
                        ],
                    }
                ),
                encoding="utf-8",
            )
            state = ci_healer.sync_cache_memory_state(state_path, report, now=NOW)
            self.assertEqual(
                set(state.keys()),
                {"version", "last_checked_at", "incidents", "requested_reruns", "proposed_signatures"},
            )
            self.assertEqual([i["run_id"] for i in state["incidents"]], [7999, 8002])
            self.assertNotIn("extra_field", state["incidents"][0])
            # 8002 stayed at attempt 1 for 5 hours (>2h), so its stale unadvanced request expired!
            self.assertEqual([r["run_id"] for r in state["requested_reruns"]], [9000])
            self.assertNotIn("extra", state["proposed_signatures"][0])

    def test_workflow_source_enforces_release_and_token_boundaries(self):
        self.assertFalse((ROOT / ".github/workflows/code-simplifier.md").exists())
        self.assertFalse((ROOT / ".github/workflows/code-simplifier.lock.yml").exists())
        md = (ROOT / ".github/workflows/ci-healer.md").read_text(encoding="utf-8")
        self.assertIn("continue-on-error: false", md)
        self.assertIn("fallback-as-issue: false", md)
        allowed_block = md.split("allowed-files:", 1)[1].split("noop:", 1)[0]
        for forbidden in (
            ".github/workflows/*.yml",
            ".github/actions/**",
            ".github/scripts/**",
            "release.yml",
            "check-release-integrity.sh",
            "release-line-gate.sh",
            "retry.sh",
            "published-cli-smoke.sh",
            "setup-quarkus-4-graalvm.sh",
            "ci_healer.py",
            "pom.xml",
        ):
            self.assertNotIn(forbidden, allowed_block)


if __name__ == "__main__":
    unittest.main()
