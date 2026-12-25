#!/usr/bin/env python3
"""Package the two checked Maven repositories for an unsigned GitHub release."""

import argparse
import hashlib
import re
import tempfile
import zipfile
from pathlib import Path


GROUP = "io/github/felipekoga/hopi"
CHECKSUMS = ("md5", "sha1", "sha256", "sha512")


def repositories():
    # Match the full macOS publication, including both iOS targets of hopi-a11y.
    common = (".pom", ".module", "-sources.jar", "-javadoc.jar")
    jar = common + (".jar",)
    cinterops = {
        "analytics": ("firebase",),
        "core": ("hits", "oslog"),
        "network": ("urlsession",),
        "perf": ("perf",),
    }
    libraries = {}
    for name in ("a11y", "analytics", "api", "core", "ktor", "logs", "network", "perf", "start", "track"):
        module = f"hopi-{name}"
        libraries[module] = jar + ("-kotlin-tooling-metadata.json",)
        if name not in ("start", "track"):
            libraries[f"{module}-android"] = common + (".aar",)
        if name != "a11y":
            libraries[f"{module}-jvm"] = jar
        native = common + (".klib", "-metadata.jar")
        native += tuple(f"-cinterop-{lib}.klib" for lib in cinterops.get(name, ()))
        for target in ("iosarm64", "iossimulatorarm64"):
            libraries[f"{module}-{target}"] = native
    yield "build/publication-check", libraries
    yield "gradle-plugin/build/functional-repo", {
        "hopi-gradle-plugin": jar,
        "hopi-instrument": jar,
        "io.github.felipekoga.hopi.gradle.plugin": (".pom",),
    }


def check_names(directory, expected, actual):
    if expected - actual:
        raise ValueError(f"{directory} missing {', '.join(sorted(expected - actual))}")
    if actual - expected:
        raise ValueError(f"{directory} unexpected or duplicate entries: {', '.join(sorted(actual - expected))}")


def checked_files(root, version):
    for repo, artifacts in repositories():
        group = root / repo / GROUP
        actual = {p.name for p in group.iterdir() if (p / version).exists()}
        check_names(group, set(artifacts), actual)
        for artifact, suffixes in sorted(artifacts.items()):
            directory = group / artifact / version
            if directory.is_symlink() or directory.parent.is_symlink():
                raise ValueError(f"Unexpected symlink in {directory}")
            payloads = [f"{artifact}-{version}{suffix}" for suffix in suffixes]
            expected = set(payloads) | {f"{name}.{alg}" for name in payloads for alg in CHECKSUMS}
            actual = set()
            for path in directory.iterdir():
                if path.name.startswith("maven-metadata.xml") or ".asc" in path.suffixes:
                    continue
                if path.is_symlink() or not path.is_file():
                    raise ValueError(f"Expected a regular file at {path}")
                actual.add(path.name)
            check_names(directory, expected, actual)
            for name in sorted(payloads):
                data = (directory / name).read_bytes()
                relative = f"{GROUP}/{artifact}/{version}/{name}"
                yield relative, data
                for alg in CHECKSUMS:
                    checksum = directory / f"{name}.{alg}"
                    digest = checksum.read_bytes()
                    if digest.strip() != hashlib.new(alg, data).hexdigest().encode():
                        raise ValueError(f"Checksum mismatch in {checksum}")
                    yield f"{relative}.{alg}", digest


def package(root, output_dir):
    properties = Path(__file__).resolve().parents[1] / "gradle.properties"
    versions = re.findall(r"^hopi\.version=(.*)$", properties.read_text(), re.MULTILINE)
    if len(versions) != 1 or not re.fullmatch(r"[0-9][0-9A-Za-z.-]*", versions[0].strip()):
        raise ValueError(f"Expected a single valid hopi.version in {properties}")
    version = versions[0].strip()
    folder = f"hopi-maven-{version}"
    output_dir.mkdir(parents=True, exist_ok=True)
    destination = output_dir / f"{folder}.zip"
    with tempfile.TemporaryDirectory(dir=output_dir) as temp:
        staged = Path(temp) / destination.name
        with zipfile.ZipFile(staged, "w") as archive:
            for name, data in checked_files(root, version):
                # Fixed timestamps, permissions and stored bytes, independent of the CI extraction.
                entry = zipfile.ZipInfo(f"{folder}/{name}")
                entry.create_system = 3
                entry.external_attr = 0o100644 << 16
                archive.writestr(entry, data)
        staged.replace(destination)
    return destination


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="checkout or extracted publication-repos directory")
    parser.add_argument("--output-dir", type=Path, default=Path.cwd(), help="ZIP destination (default: current directory)")
    args = parser.parse_args()
    try:
        print(package(args.root, args.output_dir))
    except (OSError, ValueError) as error:
        parser.error(str(error))
