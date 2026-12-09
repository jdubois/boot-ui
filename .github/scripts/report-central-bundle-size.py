#!/usr/bin/env python3
"""Print a per-coordinate size summary for a staged BootUI Maven Central bundle.

Usage: report-central-bundle-size.py <bundle-repository-directory>

Uses the exact constants from check-central-bundle.py (MAX_RELEASE_BYTES and SIGNATURE_RESERVE_BYTES)
so pull-request builds, which stage unsigned candidates with BOOTUI_SKIP_RELEASE_SIZE_CHECK=true,
still surface exact per-artifact byte counts, headroom, and a GitHub Actions warning above 95%.
When GITHUB_STEP_SUMMARY is set in the environment, the Markdown report is appended there too.
"""

from __future__ import annotations

import importlib.util
import os
import sys
from collections import defaultdict
from pathlib import Path

CHECKSUM_AND_SIG_SUFFIXES = (".md5", ".sha1", ".sha256", ".asc")
WARNING_RATIO = 0.95


def _load_bundle_check():
    path = Path(__file__).resolve().with_name("check-central-bundle.py")
    spec = importlib.util.spec_from_file_location("check_central_bundle", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def summarize_bundle(directory: Path) -> tuple[str, int, int, list[str]]:
    checker = _load_bundle_check()
    base = directory / Path(*checker.GROUP.split("."))
    if not base.is_dir():
        raise FileNotFoundError(f"No {checker.GROUP} artifacts under {directory}")

    all_files = sorted(path for path in directory.rglob("*") if path.is_file())
    payloads = [path for path in all_files if not path.name.endswith(CHECKSUM_AND_SIG_SUFFIXES)]
    total_file_bytes = sum(path.stat().st_size for path in all_files)
    total_reserve_bytes = sum(
        checker.SIGNATURE_RESERVE_BYTES
        for path in payloads
        if not path.with_name(path.name + ".asc").is_file()
    )
    chargeable = total_file_bytes + total_reserve_bytes
    limit = checker.MAX_RELEASE_BYTES
    headroom = limit - chargeable
    ratio = chargeable / limit

    by_artifact: dict[str, list[Path]] = defaultdict(list)
    for payload in payloads:
        by_artifact[payload.parent.parent.name].append(payload)

    rows = []
    for artifact, artifact_payloads in by_artifact.items():
        version_dir = artifact_payloads[0].parent
        version = version_dir.name
        prefix = f"{artifact}-{version}"
        main_jar = next((p.stat().st_size for p in artifact_payloads if p.name == f"{prefix}.jar"), 0)
        sources_jar = next((p.stat().st_size for p in artifact_payloads if p.name == f"{prefix}-sources.jar"), 0)
        extra_jars = sum(
            p.stat().st_size
            for p in artifact_payloads
            if p.name.endswith(".jar")
            and p.name not in (f"{prefix}.jar", f"{prefix}-sources.jar", f"{prefix}-javadoc.jar")
        )
        dir_bytes = sum(f.stat().st_size for f in version_dir.iterdir() if f.is_file())
        dir_reserve = sum(
            checker.SIGNATURE_RESERVE_BYTES
            for p in artifact_payloads
            if not p.with_name(p.name + ".asc").is_file()
        )
        rows.append((artifact, main_jar, sources_jar, extra_jars, dir_bytes + dir_reserve))

    rows.sort(key=lambda item: -item[4])

    lines = [
        "### Maven Central Bundle Size",
        "",
        f"- **Chargeable total:** `{chargeable:,}` / `{limit:,}` bytes ({ratio * 100:.2f}%)",
        f"- **Actual files:** `{total_file_bytes:,}` bytes across `{len(all_files)}` files"
        + (
            f" + `{total_reserve_bytes:,}` bytes reserved for `{total_reserve_bytes // checker.SIGNATURE_RESERVE_BYTES}` unsigned payloads"
            if total_reserve_bytes
            else ""
        ),
        f"- **Remaining headroom:** `{headroom:,}` bytes",
        "",
        "| Artifact | Main JAR | Sources JAR | Extra JARs | Total (+ checksums & sigs) |",
        "|---|---:|---:|---:|---:|",
    ]
    for artifact, main_jar, sources_jar, extra_jars, total in rows:
        lines.append(
            f"| `{artifact}` | {main_jar:,} B | {sources_jar:,} B | {extra_jars:,} B | **{total:,} B** |"
        )
    lines.append("")

    warnings: list[str] = []
    if chargeable >= limit:
        warnings.append(
            f"Staged Central bundle is {chargeable:,} B (>= {limit:,} B release limit; over by {-headroom:,} B)."
        )
    elif ratio >= WARNING_RATIO:
        warnings.append(
            f"Staged Central bundle is at {ratio * 100:.2f}% of the {limit:,} B limit ({headroom:,} B headroom left)."
        )

    return "\n".join(lines), chargeable, limit, warnings


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print(__doc__.strip().splitlines()[2], file=sys.stderr)
        return 2
    try:
        markdown, _, _, warnings = summarize_bundle(Path(argv[1]))
    except FileNotFoundError as error:
        print(f"::error::{error}", file=sys.stderr)
        return 1

    print(markdown)
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with Path(summary_path).open("a", encoding="utf-8") as handle:
            handle.write(markdown + "\n")
    for warning in warnings:
        print(f"::warning::{warning}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
