"""Check the actual outputs of the neutral consumer fixtures, independently of the plugin."""

from pathlib import Path
import re
import sys
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parent
PACKAGE = (b"dev/koga/hopi/", b"dev.koga.hopi.")
IOS_MARKS = PACKAGE + (b"SharedHopi", b"_hopi_us_", b"_hopi_perf_", b"_hopi_hits_")


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def android_archive(path, debug):
    with ZipFile(path) as archive:
        names = archive.namelist()
        dex = [name for name in names if re.search(r"(^|/)classes\d*\.dex$", name)]
        require(dex, f"No DEX in {path}")
        require(any(Path(name).name == "AndroidManifest.xml" for name in names), f"No manifest in {path}")
        found = False
        for name in names:
            data = archive.read(name)
            if name in dex:
                require(data.startswith(b"dex\n"), f"Invalid DEX in {path}: {name}")
                found |= b"Ldev/koga/hopi/network/" in data
            if not debug:
                # DEX descriptors, manifest components, packaged resources and native libraries.
                require(not any(marker in data or marker.decode().encode("utf-16le") in data
                                for marker in PACKAGE) and "hopi" not in name.lower(),
                        f"Hopi code or resources in {path}: {name}")
        require(found == debug, f"Unexpected network runtime presence in {path}")


def android():
    outputs = ROOT / "android/app/build/outputs"
    android_archive(outputs / "apk/debug/app-debug.apk", True)
    android_archive(outputs / "apk/release/app-release-unsigned.apk", False)
    android_archive(outputs / "bundle/release/app-release.aab", False)
    # R8 can remove every original name in the DEX while retaining the corresponding code.
    mapping = (outputs / "mapping/release/mapping.txt").read_text()
    require(" -> " in mapping, "Missing R8 mapping entries")
    require("dev.koga.hopi." not in mapping, "Hopi in release R8 mapping")


def ios(build):
    require(build in ("Debug", "Release"), f"Unknown iOS configuration: {build}")
    framework = ROOT / f"kmp/shared/build/bin/iosSimulatorArm64/{build.lower()}Framework/Shared.framework"
    header = (framework / "Headers/Shared.h").read_bytes()
    binary = (framework / "Shared").read_bytes()
    require(b"@interface Shared" in header and len(binary) > 1024, f"Incomplete framework: {framework}")
    if build == "Debug":
        require(b"@interface SharedHopi " in header and b"SharedHopiRules" in binary,
                "Debug framework lacks Hopi startup or its API")
    else:
        for marker in IOS_MARKS:
            require(marker not in header and marker not in binary, f"Hopi in Release framework: {marker!r}")


if __name__ == "__main__":
    if sys.argv[1:] == ["android"]:
        android()
    elif len(sys.argv) == 3 and sys.argv[1] == "ios":
        ios(sys.argv[2])
    else:
        raise SystemExit("usage: verify_artifacts.py android | ios Debug|Release")
