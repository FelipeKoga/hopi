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
generated="$probe/shared/build/generated/hopi/swift/ObservedDispatcher.swift"

build_app() {
    local scheme=$1 mode=$2 destination="generic/platform=iOS"
    shift 2
    if [[ $mode == Debug ]]; then destination+=" Simulator"; fi
    (cd "$probe/iosApp" && xcodebuild -quiet -jobs 1 -scheme "$scheme" -derivedDataPath build \
        -configuration "$mode" -destination "$destination" "$@" build)
}
save_app() {
    local app="$1.app"
    ditto "$probe/iosApp/build/Build/Products/Debug-iphonesimulator/$app" "$artifacts/$2/$app"
}

# A clean Debug build with no instrumentation. Xcode still compiles the same file reference.
"${gradle[@]}" -Phopi.enabled=true -Pprobe.observe=false -Pprobe.swift=true "$debug" "$android:assembleDebug"
cmp "$generated" "$probe/iosApp/NativeCheckout.swift"
cp "$apk" "$artifacts/off/dispatcher.apk"
(cd "$probe/iosApp" && xcodegen generate)
for scheme in KotlinProbe SwiftProbe; do
    build_app "$scheme" Debug
    save_app "$scheme" off
done

# Each iOS Debug path uses the same framework location. Link each app before switching.
"${gradle[@]}" -Phopi.enabled=true "$debug" "$android:assembleDebug"
build_app KotlinProbe Debug
save_app KotlinProbe on
cp "$apk" "$artifacts/on/dispatcher.apk"
"${gradle[@]}" -Phopi.enabled=true -Pprobe.swift=true "$debug"
build_app SwiftProbe Debug
save_app SwiftProbe on

# Compile a Release framework on the same simulator target as Debug and one for device.
"${gradle[@]}" "$shared:linkReleaseFrameworkIosSimulatorArm64" "$shared:linkReleaseFrameworkIosArm64" \
    "$android:assembleRelease" "$android:bundleRelease"
for scheme in KotlinProbe SwiftProbe; do
    build_app "$scheme" Release CODE_SIGNING_ALLOWED=NO
done
python3 compat/verify_artifacts.py dispatcher-android
python3 compat/verify_artifacts.py dispatcher-ios "$probe/iosApp/build"

# A/B framework builds must stay possible even if the generated Swift source is still a target member.
"${gradle[@]}" -Phopi.enabled=false -Pprobe.swift=true "$debug"
cmp "$generated" "$probe/iosApp/NativeCheckout.swift"
build_app SwiftProbe Debug 'OTHER_SWIFT_FLAGS=$(inherited) -D NO_HOPI'
"${gradle[@]}" -Phopi.enabled=true -Pprobe.swift=true "$debug"
build_app SwiftProbe Debug
python3 compat/verify_artifacts.py dispatcher-ios "$probe/iosApp/build"
echo "Dispatcher probes passed. Installable Debug controls and probes are in $artifacts/off and $artifacts/on."
