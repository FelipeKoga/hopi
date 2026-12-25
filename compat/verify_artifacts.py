"""Check the actual outputs of the neutral consumer fixtures, independently of the plugin."""

from pathlib import Path
import json
import os
import re
import subprocess
import sys
import tempfile
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parent
PACKAGE = (b"dev/koga/hopi/", b"dev.koga.hopi.")
IOS_MARKS = PACKAGE + (b"SharedHopi", b"_hopi_us_", b"_hopi_perf_", b"_hopi_hits_", b"_hopi_fa_")


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def android_archive(path, debug, *, allow_track=False):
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
                if allow_track and name in dex:
                    # Only the exact class descriptor of the standalone track API is expected.
                    data = data.replace(b"Ldev/koga/hopi/analytics/HopiAnalytics;", b"")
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


def firebase_android():
    outputs = ROOT / "firebase/androidApp/build/outputs"
    for name, debug in (("apk/debug/androidApp-debug.apk", True),
                        ("apk/release/androidApp-release-unsigned.apk", False),
                        ("bundle/release/androidApp-release.aab", False)):
        path = outputs / name
        if not debug:
            android_archive(path, False)
        with ZipFile(path) as archive:
            dex = b"".join(archive.read(n) for n in archive.namelist() if n.endswith(".dex"))
        for marker in (b"Lcom/google/firebase/analytics/FirebaseAnalytics;", b"checkout_started"):
            require(marker in dex, f"Missing Firebase probe in {path}")
        for marker in (b"hopi$firebase$logEvent", b"HopiFirebaseHooks"):
            require((marker in dex) == debug, f"Unexpected {marker!r} presence in {path}")


def firebase_ios(derived):
    products = derived / "Build/Products"
    debug = products / "Debug-iphonesimulator/AnalyticsProbe.app"
    debug_bytes = (debug / "AnalyticsProbe").read_bytes()
    dylib = debug / "AnalyticsProbe.debug.dylib"
    if dylib.exists():
        debug_bytes += dylib.read_bytes()
    for marker in (b"SharedHopi", b"_hopi_fa_install", b"FIRAnalytics"):
        require(marker in debug_bytes, f"Missing {marker!r} in iOS Debug app")

    framework = ROOT / "firebase/shared/build/bin/iosArm64/releaseFramework/ProbeShared.framework"
    release = products / "Release-iphoneos/AnalyticsProbe.app/AnalyticsProbe"
    maps = derived / "Build/Intermediates.noindex/AnalyticsProbe.build/Release-iphoneos/AnalyticsProbe.build"
    link_map = maps / "AnalyticsProbe-LinkMap-normal-arm64.txt"
    require(b"FIRAnalytics logEventWithName:parameters:" in link_map.read_bytes(), "Missing Firebase in Release")
    for path in (framework / "Headers/ProbeShared.h", framework / "ProbeShared", release, link_map):
        data = path.read_bytes()
        require(len(data) > 1024, f"Empty Release artifact: {path}")
        for marker in IOS_MARKS:
            require(marker not in data, f"Found {marker!r} in {path}")


def check_track_dex(archive, path):
    """Prove the release methods are empty in the final DEX, independently of the Gradle graph."""
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Library/Android/sdk")
    tools = sorted((sdk / "build-tools").glob("*/dexdump"))
    require(tools, "Set ANDROID_HOME to an SDK with dexdump in build-tools")
    signatures = []
    with tempfile.TemporaryDirectory() as directory:
        for name in archive.namelist():
            if not name.endswith(".dex"):
                continue
            data = archive.read(name)
            if b"Ldev/koga/hopi/analytics/HopiAnalytics;" not in data:
                continue
            dex = Path(directory) / "classes.dex"
            dex.write_bytes(data)
            dump = subprocess.check_output([tools[-1], "-d", dex], text=True, errors="replace")
            lines = dump.splitlines()
            for index, line in enumerate(lines):
                if "] dev.koga.hopi.analytics.HopiAnalytics.track:" in line:
                    signatures.append(line.split("track:", 1)[1].strip())
                    require("1 16-bit code units" in lines[index - 1] and
                            re.search(r"\|0000: return-void\s*$", lines[index + 1]), f"Nonempty track in {path}")
    require(sorted(signatures) == ["(Ljava/lang/String;)V", "(Ljava/lang/String;Ljava/util/Map;)V"],
            f"Unexpected track methods in {path}: {signatures}")


def dispatcher_android():
    outputs = ROOT / "dispatcher/androidApp/build/outputs"
    for name, debug in (("apk/debug/androidApp-debug.apk", True),
                        ("apk/release/androidApp-release-unsigned.apk", False),
                        ("bundle/release/androidApp-release.aab", False)):
        path = outputs / name
        if not debug:
            android_archive(path, False, allow_track=True)
        with ZipFile(path) as archive:
            dex = b"".join(archive.read(n) for n in archive.namelist() if n.endswith(".dex"))
            require(b"Ldev/example/flow/Checkout;" in dex, f"Dispatcher is missing in {path}")
            require(b"Ldev/koga/hopi/analytics/HopiAnalytics;" in dex, f"Missing track API in {path}")
            if not debug:
                check_track_dex(archive, path)
            for marker in (b"Ldev/koga/hopi/analytics/HopiAnalyticsRuntime;", b"Ldev/koga/hopi/analytics/internal/AnalyticsEntry;"):
                require((marker in dex) == debug, f"Unexpected {marker!r} presence in {path}")


def check_track_klibs():
    """Check the bodies built by this repo. The consumer's guard only checks KLIB structure."""
    catalog = (ROOT.parent / "gradle/libs.versions.toml").read_text()
    version = re.search(r'^kotlin = "([^"]+)"', catalog, re.MULTILINE).group(1)
    konan = Path(os.environ.get("KONAN_DATA_DIR", Path.home() / ".konan"))
    klib = os.environ.get("KLIB") or konan / f"kotlin-native-prebuilt-macos-aarch64-{version}/bin/klib"
    for target in ("iosArm64", "iosSimulatorArm64"):
        module = ROOT.parent / f"hopi-track/build/classes/kotlin/{target}/main/klib/hopi-track"
        ir = subprocess.check_output([klib, "dump-ir", module], text=True)
        functions = re.split(r"^ +FUN name:", ir, flags=re.MULTILINE)
        require(len(functions) == 3 and "FIELD " not in ir and "ANONYMOUS_INITIALIZER" not in ir,
                f"Unexpected declarations in {module}")
        for function in functions[1:]:
            body = function.partition("BLOCK_BODY")[2].strip().splitlines()
            require(function.startswith("track ") and len(body) == 2 and body[0].startswith("RETURN ") and
                    body[1].strip().startswith("GET_OBJECT 'kotlin/Unit|"), f"Nonempty track in {module}")


def dispatcher_ios(derived, enabled=True):
    products = derived / "Build/Products"
    markers = IOS_MARKS + (b"CheckoutKitHopi", b"HopiAnalyticsRuntime", b"AnalyticsEntry", b"AnalyticsPipeline")

    def clean(path):
        data = path.read_bytes()
        require(len(data) > 1024, f"Incomplete Release artifact: {path}")
        for marker in markers:
            require(marker not in data, f"Found {marker!r} in {path}")

    for target in ("iosArm64", "iosSimulatorArm64"):
        folder = ROOT / f"dispatcher/shared/build/bin/{target}/releaseFramework/CheckoutKit.framework"
        clean(folder / "CheckoutKit")
        clean(folder / "Headers/CheckoutKit.h")
    app = "KotlinProbe"
    debug = products / f"Debug-iphonesimulator/{app}.app"
    binary = (debug / app).read_bytes()
    dylib = debug / f"{app}.debug.dylib"
    if dylib.is_file():
        binary += dylib.read_bytes()
    for marker in (b"CheckoutKitHopi", b"HopiAnalyticsRuntime", b"AnalyticsEntry"):
        require((marker in binary) == enabled, f"Unexpected {marker!r} in Debug, enabled={enabled}")
    require(b"Checkout" in binary, "Missing checkout code in Debug")
    for sdk in ("iphoneos", "iphonesimulator"):
        release = products / f"Release-{sdk}/{app}.app"
        require((release / app).is_file(), f"Missing {sdk} Release executable for {app}")
        for file in release.rglob("*"):
            if file.is_file():
                data = file.read_bytes()
                require(not any(m in data for m in markers), f"Hopi in Release file {file}")
    folder = derived / f"Build/Intermediates.noindex/DispatchProbes.build/Release-iphoneos/{app}.build"
    link_map = folder / f"{app}-LinkMap-normal-arm64.txt"
    clean(link_map)
    require(b"Checkout" in link_map.read_bytes(), f"Missing checkout code for {app}")


def dispatcher_events():
    events = [json.loads(line) for line in sys.stdin]
    require(len(events) == 2, "Expected exactly two purchases and no denied or revoked event")
    for event in events:
        require(event["provider"] == "app" and event["name"] == "purchase", "Wrong analytics source")
        require(not event["extras"] and not event.get("partial"), "Unexpected extras or dropped fields")
        require(event["params"] == {"currency": "BRL", "value": 42, "token": "<redacted>", "internalId": "<redacted>",
                                    "X-Api-Key": "<redacted>", "clientRef": "<redacted>", "email": "<redacted>"},
                "Unapproved, missing or unredacted parameters")


def firebase_events():
    events = [json.loads(line) for line in sys.stdin]
    require([e["name"] for e in events] == ["checkout_started", "checkout_finished"],
            "Expected each checkout event exactly once, in order")
    require(all(e["provider"] == "firebase" for e in events), "Wrong provider")
    require(events[0]["params"] == {"currency": "BRL", "value": 42, "token": "<redacted>",
                                    "items": [{"item_id": "item_1"}]}, "Unexpected or unredacted parameters")
    require(events[1]["params"] == {}, "Expected empty parameters on the second event")
    require("synthetic_secret" not in json.dumps(events), "Credential leaked")


if __name__ == "__main__":
    if sys.argv[1:] == ["android"]:
        android()
    elif len(sys.argv) == 3 and sys.argv[1] == "ios":
        ios(sys.argv[2])
    elif sys.argv[1:] == ["firebase-android"]:
        firebase_android()
    elif len(sys.argv) == 3 and sys.argv[1] == "firebase-ios":
        firebase_ios(Path(sys.argv[2]))
    elif sys.argv[1:] == ["firebase-events"]:
        firebase_events()
    elif sys.argv[1:] == ["dispatcher-android"]:
        dispatcher_android()
    elif sys.argv[1:] == ["track-klibs"]:
        check_track_klibs()
    elif len(sys.argv) == 3 and sys.argv[1] == "dispatcher-ios":
        dispatcher_ios(Path(sys.argv[2]))
    elif len(sys.argv) == 4 and sys.argv[1] == "dispatcher-ios" and sys.argv[3] == "off":
        dispatcher_ios(Path(sys.argv[2]), enabled=False)
    elif sys.argv[1:] == ["dispatcher-events"]:
        dispatcher_events()
    else:
        raise SystemExit("usage: verify_artifacts.py android | ios Debug|Release | "
                         "firebase-android | firebase-ios DERIVED_DATA | firebase-events | "
                         "dispatcher-android | dispatcher-ios DERIVED_DATA [off] | dispatcher-events")
