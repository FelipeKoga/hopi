#!/bin/bash
# Run from a checkout on Apple silicon. No credentials, developer team or devices required.
set -euo pipefail
cd "$(dirname "$0")/../.."
probe=compat/dispatcher
artifacts="$probe/build"
mkdir -p "$artifacts"/{off,on}
gradle=(./gradlew --max-workers=1 --console=plain -Phopi.dispatchProbe=true "$@")
android=:compat:dispatcher:androidApp
shared=:compat:dispatcher:shared
debug="$shared:linkDebugFrameworkIosSimulatorArm64"
apk="$probe/androidApp/build/outputs/apk/debug/androidApp-debug.apk"

build_app() {
    local scheme=$1 mode=$2 destination="generic/platform=iOS"
    shift 2
    if [[ $mode == Debug || ${SIM_RELEASE:-} == true ]]; then destination+=" Simulator"; fi
    (cd "$probe/iosApp" && xcodebuild -quiet -jobs 1 -scheme "$scheme" -derivedDataPath build \
        -configuration "$mode" -destination "$destination" "$@" build)
}
save_app() {
    local app="$1.app"
    ditto "$probe/iosApp/build/Build/Products/Debug-iphonesimulator/$app" "$artifacts/$2/$app"
}

# Both builds use an identical SwiftUI host. Only the Kotlin source sets and tool settings change.
if grep -iEq 'hopi|analytics|#if' "$probe/iosApp/App.swift"; then
    echo 'The iOS host must not configure Hopi or switch behavior between variants' >&2
    exit 1
fi
(cd "$probe/iosApp" && xcodegen generate)
for mode in off on; do
    enabled=false
    if [[ $mode == on ]]; then enabled=true; fi
    "${gradle[@]}" -Phopi.enabled=true "-Pprobe.analytics=$enabled" "$debug" "$android:assembleDebug"
    cp "$apk" "$artifacts/$mode/dispatcher.apk"
    build_app KotlinProbe Debug
    save_app KotlinProbe "$mode"
done

# Switch to both Release targets without cleaning. Android builds without shrinking.
"${gradle[@]}" -Phopi.enabled=false "$shared:linkReleaseFrameworkIosSimulatorArm64" "$shared:linkReleaseFrameworkIosArm64" \
    "$android:assembleRelease" "$android:bundleRelease"
build_app KotlinProbe Release CODE_SIGNING_ALLOWED=NO
SIM_RELEASE=true build_app KotlinProbe Release
python3 compat/verify_artifacts.py dispatcher-android
python3 compat/verify_artifacts.py track-klibs
python3 compat/verify_artifacts.py dispatcher-ios "$probe/iosApp/build"

# The Debug host must still link when the whole iOS integration is opted out.
"${gradle[@]}" -Phopi.enabled=false "$debug"
build_app KotlinProbe Debug
python3 compat/verify_artifacts.py dispatcher-ios "$probe/iosApp/build" off
"${gradle[@]}" -Phopi.enabled=true "$debug"
build_app KotlinProbe Debug
python3 compat/verify_artifacts.py dispatcher-ios "$probe/iosApp/build"
echo "Kotlin track probes passed. Installable Debug controls and probes are in $artifacts/off and $artifacts/on."
