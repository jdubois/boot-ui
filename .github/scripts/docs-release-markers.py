#!/usr/bin/env python3
"""Report and lint the documentation's release-status markers.

Pages published from `main` label work that is not in the latest release with **Unreleased**,
**Unreleased change**, or a **Release status** note. Those labels compare against "the latest release"
instead of naming a version, so they stay correct until the release that ships the work, when they are
removed. `report` lists every marker to review before cutting a release; `check` fails when a marker
names a specific BootUI version, which would go stale at the next release.
"""

import argparse
from pathlib import Path
import re
import subprocess
import sys

ROOTS = ("README.md", "docs", "skills", "plugins")
MARKER = re.compile(r"\*\*(?:Unreleased(?: change)?|Release status)[.:]?\*\*")
PINNED = re.compile(r"\bBootUI\s+(?:>\s*)?\d+\.\d+(?:\.\d+)?\b")


def documents(root):
    listed = subprocess.run(
        ["git", "ls-files", "--", *ROOTS], cwd=root, check=True, capture_output=True, text=True
    ).stdout.splitlines()
    return sorted(path for path in listed if path.endswith(".md"))


def paragraphs(text):
    """Yield (first line number, paragraph text) for blank-line-separated blocks."""
    start, lines = None, []
    for number, line in enumerate(text.splitlines(), 1):
        if line.strip() in ("", ">"):
            if lines:
                yield start, "\n".join(lines)
            start, lines = None, []
            continue
        if start is None:
            start = number
        if line.lstrip().startswith("|"):
            if lines:
                yield start, "\n".join(lines)
            yield number, line
            start, lines = None, []
            continue
        lines.append(line)
    if lines:
        yield start, "\n".join(lines)


def markers(root):
    for relative in documents(root):
        text = (root / relative).read_text(encoding="utf-8")
        for number, block in paragraphs(text):
            if MARKER.search(block):
                yield relative, number, block


def report(root, out):
    count = 0
    for relative, number, block in markers(root):
        count += 1
        offset = block[: MARKER.search(block).start()].count("\n")
        out.write(f"{relative}:{number + offset}: {block.splitlines()[offset].strip()}\n")
    out.write(f"{count} release-status marker paragraph(s). Remove those shipped by this release.\n")
    return 0


def check(root, out):
    failures = 0
    for relative, number, block in markers(root):
        for match in PINNED.finditer(block):
            failures += 1
            line = number + block[: match.start()].count("\n")
            named = re.sub(r"\s+(?:>\s*)?", " ", match.group(0))
            out.write(
                f"{relative}:{line}: release-status marker names '{named}'; "
                "compare with 'the latest release' instead\n"
            )
    return 1 if failures else 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("report", "check"))
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    arguments = parser.parse_args(argv)
    command = report if arguments.command == "report" else check
    return command(arguments.root, sys.stdout)


if __name__ == "__main__":
    sys.exit(main())
