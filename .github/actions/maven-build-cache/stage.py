"""Stage complete library entries from this Maven invocation, not the runner's whole cache."""

import os
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET


MAX_BYTES = 48 * 1024 * 1024
GROUP = "com.julien-dubois.bootui"
LIBRARIES = (
    "bootui-engine", "bootui-agent-bridge", "bootui-agent", "bootui-spring-boot-starter",
    "bootui-quarkus", "bootui-quarkus-deployment", "bootui-quarkus-4", "bootui-quarkus-4-deployment",
)


def stage(reports, cache, destination):
    current = set()
    for report in reports.glob("cache-report.*.xml"):
        for project in ET.parse(report).findall("./{*}projects/{*}project"):
            if project.findtext("{*}groupId") == GROUP:
                current.add((project.findtext("{*}artifactId"), project.findtext("{*}checksum")))

    total = 0
    for module in LIBRARIES:
        for info in cache.glob(f"*/{GROUP}/{module}/*/local/buildinfo.xml"):
            if (module, info.parent.parent.name) not in current:
                continue
            entry = info.parent
            size = sum(p.stat().st_size for p in entry.rglob("*") if p.is_file())
            if total + size > MAX_BYTES:
                print(f"Skipping {module}: Maven output budget exceeded.")
                continue
            shutil.copytree(entry, destination / entry.relative_to(cache))
            total += size
    if not total:
        print("::warning::No reusable Maven library outputs found; not saving a snapshot.")
    print(f"Staged {total} bytes of Maven build outputs.")


if __name__ == "__main__":
    stage(Path("target/maven-incremental"), Path.home() / ".m2/build-cache",
          Path(os.environ["RUNNER_TEMP"]) / "bootui-maven-outputs")
