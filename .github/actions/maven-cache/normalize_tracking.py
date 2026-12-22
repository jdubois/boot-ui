#!/usr/bin/env python3
"""Ensure Maven Resolver 2.x _remote.repositories files also carry Resolver 1.x simple keys.

Maven 3.10 (Resolver 2.x) records `<artifact>><repoId>-<urlSha1>=` in `_remote.repositories`, whereas
Quarkus's embedded BootstrapMavenContext (Resolver 1.9.x) looks up `<artifact>><repoId>=`. When a file is
tracked only under the SHA-1-suffixed key, Resolver 1.9 treats the cached artifact as `(present, but
unavailable)` and re-requests it from Maven Central inside forked test JVMs. Adding the simple `<repoId>=`
counterpart alongside the SHA-1 key keeps both Resolver 1.x and Resolver 2.x offline against cached files.
"""

import os
from pathlib import Path
import re
import sys


TRACKING_KEY = re.compile(r"^([^#!\r\n]+?\\?>)([A-Za-z0-9_.-]+?)(?:-[0-9a-f]{40})?=(.*)$")


def normalize_tracking_file(path: Path) -> bool:
    text = path.read_text(encoding="latin-1")
    lines = text.splitlines()
    existing = set(lines)
    added: list[str] = []
    for line in lines:
        match = TRACKING_KEY.match(line)
        if match is None:
            continue
        artifact, origin, value = match.groups()
        # Pre-fallback caches used "central" for the same URL as ci-settings.xml's "central-direct".
        origins = ("central", "central-direct") if origin == "central" else (origin,)
        for key in origins:
            simple = f"{artifact}{key}={value}"
            if simple not in existing:
                existing.add(simple)
                added.append(simple)
    if not added:
        return False
    tmp = path.with_name(f"{path.name}.tmp.{os.getpid()}")
    tmp.write_text(text.rstrip("\r\n") + "\n" + "\n".join(added) + "\n", encoding="latin-1")
    os.replace(tmp, path)
    return True


def normalize_repository(repository: Path) -> int:
    if not repository.is_dir():
        return 0
    updated = 0
    for root, _, files in os.walk(repository):
        if "_remote.repositories" in files:
            if normalize_tracking_file(Path(root) / "_remote.repositories"):
                updated += 1
    return updated


def main() -> int:
    override = os.environ.get("MAVEN_TRACKING_REPO", "").strip()
    repository = Path(override) if override else Path.home() / ".m2" / "repository"
    updated = normalize_repository(repository)
    print(f"Normalized {updated} _remote.repositories file(s) in {repository}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
