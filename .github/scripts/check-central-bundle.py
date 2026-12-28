#!/usr/bin/env python3
"""Checks a staged BootUI Central bundle: the published coordinates and their consumer POMs.

Usage: check-central-bundle.py <bundle-repository-directory> <version>

The directory is the unzipped bundle assemble_central_bundle.py writes (a Maven repository layout): signed by
release.yml before it uploads it, unsigned by stage-release-candidate.sh. The check fails unless:

- the bundle holds exactly the published coordinates, each with its POM, jar, sources and javadoc jars and their
  md5, sha1 and sha256 checksums, plus the runnable bootui-cli "all" jar, and no other file but their .asc signatures:
  no resolver bookkeeping such as _remote.repositories or maven-metadata-local.xml, which Central rejects;
- every POM is flattened: no <parent>, explicit coordinates, no unresolved property, no dependency management,
  repositories, profiles or build, and the metadata Maven Central requires, identical to the root POM's;
- every dependency has a literal version, and no compile or runtime dependency points at an unpublished BootUI
  artifact (an optional one is never resolved transitively by a consumer);
- bootui-agent declares no dependency at all: it shades its bridge and Byte Buddy, and `dependency:get` resolves even
  an optional dependency of the artifact it fetches, so an unpublished one fails that command;
- bootui-spring-boot-starter brings no web stack: no servlet or reactive web-server artifact at compile or
  runtime scope, so the application's own web starter decides between Spring MVC and Spring WebFlux;
- the published files total less than 20 MB (20,000,000 bytes), including checksums and signatures, not
  the compressed upload ZIP. Unsigned candidates reserve 4 KiB per missing signature before tagging. Pull-request CI
  can set BOOTUI_SKIP_RELEASE_SIZE_CHECK=true to exercise the consumer bundle while the release path remains strict.
"""

import os
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

GROUP = "com.julien-dubois.bootui"
NS = {"m": "http://maven.apache.org/POM/4.0.0"}

# Prepared bundles always use this ten-coordinate inventory, even for a historical test version.
PUBLISHED = (
    "bootui-engine",
    "bootui-ui",
    "bootui-spring-boot-starter",
    "bootui-quarkus",
    "bootui-quarkus-deployment",
    "bootui-quarkus-4",
    "bootui-quarkus-4-deployment",
    "bootui-cli",
    "bootui-standalone",
    "bootui-agent",
)

# Inclusive boundaries for immutable Pages records, not for candidate staging or publication.
LAST_SEVEN_COORDINATE_RELEASE = (2, 6, 0)
LAST_NINE_COORDINATE_RELEASE = (2, 9, 0)


def published_for_version(version):
    """Select historical Pages probes, never the inventory for a newly prepared bundle."""
    release = tuple(map(int, version.split(".")))
    if release > LAST_NINE_COORDINATE_RELEASE:
        return PUBLISHED
    absent = {"bootui-standalone"}
    if release <= LAST_SEVEN_COORDINATE_RELEASE:
        absent.update(("bootui-quarkus-4", "bootui-quarkus-4-deployment"))
    return tuple(artifact for artifact in PUBLISHED if artifact not in absent)


EXTRA_FILES = {"bootui-cli": ("all",)}

MAX_RELEASE_BYTES = 20_000_000
SIGNATURE_RESERVE_BYTES = 4096

URL = "https://github.com/jdubois/boot-ui"
SCM = {
    "connection": "scm:git:https://github.com/jdubois/boot-ui.git",
    "developerConnection": "scm:git:ssh://git@github.com/jdubois/boot-ui.git",
    "url": URL,
}
LICENSE = ("Apache License, Version 2.0", "https://www.apache.org/licenses/LICENSE-2.0.txt")

FORBIDDEN_ELEMENTS = (
    "parent",
    "dependencyManagement",
    "repositories",
    "pluginRepositories",
    "profiles",
    "build",
    "modules",
    "distributionManagement",
)

# Artifacts that would choose the application's web stack (WebApplicationType) if the starter brought them.
WEB_STACK_GROUPS = ("org.apache.tomcat.embed", "org.eclipse.jetty", "org.eclipse.jetty.ee11", "io.undertow")
WEB_STACK_ARTIFACTS = {
    ("org.springframework.boot", artifact)
    for artifact in (
        "spring-boot-starter-web",
        "spring-boot-starter-webmvc",
        "spring-boot-starter-tomcat",
        "spring-boot-starter-tomcat-runtime",
        "spring-boot-starter-jetty",
        "spring-boot-starter-jetty-runtime",
        "spring-boot-starter-undertow",
        "spring-boot-starter-webflux",
        "spring-boot-starter-reactor-netty",
        "spring-boot-webmvc",
        "spring-boot-webflux",
        "spring-boot-tomcat",
        "spring-boot-jetty",
        "spring-boot-reactor-netty",
    )
} | {
    ("org.springframework", "spring-webmvc"),
    ("jakarta.servlet", "jakarta.servlet-api"),
    ("io.projectreactor.netty", "reactor-netty-http"),
}


def text(element, path):
    found = element.find(path, NS)
    return None if found is None or found.text is None else found.text.strip()


def check_pom(artifact, version, pom_path, errors):
    def error(message):
        errors.append(f"{artifact}: {message}")

    raw = pom_path.read_text(encoding="utf-8")
    if "${" in raw:
        error("the POM still contains an unresolved ${...} property")
    root = ET.fromstring(raw)
    for element in FORBIDDEN_ELEMENTS:
        if root.find(f"m:{element}", NS) is not None:
            error(f"the published POM must not declare <{element}>")
    for field, expected in (("groupId", GROUP), ("artifactId", artifact), ("version", version)):
        if text(root, f"m:{field}") != expected:
            error(f"<{field}> must be {expected!r}, found {text(root, f'm:{field}')!r}")
    for field in ("name", "description"):
        if not text(root, f"m:{field}"):
            error(f"Maven Central requires a non-empty <{field}>")
    if text(root, "m:url") != URL:
        error(f"<url> must be {URL!r}, found {text(root, 'm:url')!r}")
    licenses = root.findall("m:licenses/m:license", NS)
    if [(text(item, "m:name"), text(item, "m:url")) for item in licenses] != [LICENSE]:
        error("<licenses> must hold exactly the Apache License 2.0")
    developers = root.findall("m:developers/m:developer", NS)
    if not developers or not all(text(item, "m:name") for item in developers):
        error("Maven Central requires <developers> with a named developer")
    for field, expected in SCM.items():
        if text(root, f"m:scm/m:{field}") != expected:
            error(f"<scm><{field}> must be {expected!r}, found {text(root, f'm:scm/m:{field}')!r}")

    for dependency in root.findall("m:dependencies/m:dependency", NS):
        group = text(dependency, "m:groupId")
        name = text(dependency, "m:artifactId")
        dependency_version = text(dependency, "m:version")
        scope = text(dependency, "m:scope") or "compile"
        optional = text(dependency, "m:optional") == "true"
        coordinate = f"{group}:{name}"
        if artifact == "bootui-agent":
            error(f"the shaded agent must declare no dependency, found {coordinate}")
        if not group or not name or not dependency_version:
            error(f"dependency {coordinate} must declare groupId, artifactId and a literal version")
        if scope in ("test", "system", "import"):
            error(f"dependency {coordinate} has scope {scope}, which a published POM must not carry")
        transitive = scope in ("compile", "runtime") and not optional
        if group == GROUP and transitive:
            if name not in PUBLISHED:
                error(f"dependency {coordinate} is not published, so consumers cannot resolve it")
            elif dependency_version != version:
                error(f"dependency {coordinate} must be version {version}, found {dependency_version}")
        if artifact == "bootui-spring-boot-starter" and scope in ("compile", "runtime"):
            if (group, name) in WEB_STACK_ARTIFACTS or group in WEB_STACK_GROUPS:
                error(f"the starter must bring no web stack, but declares {coordinate} at {scope} scope")


def check_bundle(directory, version):
    errors = []
    base = Path(directory) / Path(*GROUP.split("."))
    if not base.is_dir():
        return [f"no {GROUP} artifacts under {directory}"]
    staged = sorted(path.name for path in base.iterdir() if path.is_dir())
    if staged != sorted(PUBLISHED):
        errors.append(f"the bundle must hold exactly {sorted(PUBLISHED)}, found {staged}")
    allowed = set()
    payloads = []
    for artifact in PUBLISHED:
        artifact_dir = base / artifact / version
        if not artifact_dir.is_dir():
            errors.append(f"{artifact}: missing version directory {version}")
            continue
        prefix = f"{artifact}-{version}"
        expected = [f"{prefix}.pom", f"{prefix}.jar", f"{prefix}-sources.jar", f"{prefix}-javadoc.jar"]
        expected += [f"{prefix}-{classifier}.jar" for classifier in EXTRA_FILES.get(artifact, ())]
        for name in expected:
            payloads.append(artifact_dir / name)
            for suffix in ("", ".md5", ".sha1", ".sha256"):
                if not (artifact_dir / (name + suffix)).is_file():
                    errors.append(f"{artifact}: missing {name + suffix}")
            allowed.update(artifact_dir / (name + suffix) for suffix in ("", ".md5", ".sha1", ".sha256", ".asc"))
        pom = artifact_dir / f"{prefix}.pom"
        if pom.is_file():
            check_pom(artifact, version, pom, errors)
    files = sorted(path for path in Path(directory).rglob("*") if path.is_file())
    for path in files:
        if path not in allowed:
            errors.append(f"unexpected file in the bundle: {path.relative_to(directory).as_posix()}")
    check_release_size(files, payloads, errors)
    return errors


def check_release_size(files, payloads, errors):
    if os.environ.get("BOOTUI_SKIP_RELEASE_SIZE_CHECK") == "true":
        return
    size = sum(path.stat().st_size for path in files)
    reserve = sum(
        SIGNATURE_RESERVE_BYTES
        for path in payloads
        if path.is_file() and not path.with_name(path.name + ".asc").is_file()
    )
    if size + reserve >= MAX_RELEASE_BYTES:
        errors.append(
            f"release payload is {size:,} bytes plus {reserve:,} bytes reserved for missing signatures; "
            f"must be below {MAX_RELEASE_BYTES:,} bytes (20 MB), regardless of upload ZIP compression"
        )


def main(argv):
    if len(argv) != 3:
        print(__doc__.strip().splitlines()[2], file=sys.stderr)
        return 2
    errors = check_bundle(argv[1], argv[2])
    for message in errors:
        print(f"::error::{message}", file=sys.stderr)
    if errors:
        print(f"The staged Central bundle failed {len(errors)} check(s).", file=sys.stderr)
        return 1
    print(f"The staged Central bundle holds exactly the {len(PUBLISHED)} published coordinates, with flattened POMs.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
