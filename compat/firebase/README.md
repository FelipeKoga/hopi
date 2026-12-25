# Firebase Analytics integration tests

These Android and Swift apps call the Firebase SDK twice on launch. Collection is deactivated.
They use synthetic data and need no Firebase project or credentials. Only these fixtures resolve
Firebase. The default build skips them.

Run from the repository root on an Apple silicon Mac with XcodeGen, the Android SDK and JDK 17.

## Android

The host tests run the instrumented activity and the SDK on Robolectric API 35 with capture
off and on. They also verify the original arguments, nested items and credential masking.

```sh
./gradlew -Phopi.firebaseProbe=true -Pprobe.observe=false :compat:firebase:androidApp:testDebugUnitTest
./gradlew -Phopi.firebaseProbe=true :hopi-cli:installDist \
  :compat:firebase:androidApp:testDebugUnitTest \
  :compat:firebase:androidApp:assembleDebug :compat:firebase:androidApp:assembleRelease \
  :compat:firebase:androidApp:bundleRelease
python3 compat/verify_artifacts.py firebase-android
```

The verifier checks for the Firebase call bridge in Debug and checks both unminified Release
archives for Firebase and the absence of Hopi. Install and run the Debug APK from
`compat/firebase/androidApp/build/outputs/apk/debug/`.

## iOS

```sh
./gradlew -Phopi.firebaseProbe=true :hopi-cli:installDist :compat:firebase:shared:linkReleaseFrameworkIosArm64
./gradlew -Phopi.firebaseProbe=true -Phopi.enabled=true :compat:firebase:shared:linkDebugFrameworkIosSimulatorArm64
(
  cd compat/firebase/iosApp
  xcodegen generate
  xcodebuild -scheme AnalyticsProbe -derivedDataPath build -configuration Release \
    -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO LD_GENERATE_MAP_FILE=YES build
  xcodebuild -scheme AnalyticsProbe -derivedDataPath build -configuration Debug \
    -destination 'generic/platform=iOS Simulator' build
)
python3 compat/verify_artifacts.py firebase-ios compat/firebase/iosApp/build
```

The verifier checks the simulator Debug app and the device Release framework, header,
executable and link map. Install and run the Debug app from
`compat/firebase/iosApp/build/Build/Products/Debug-iphonesimulator/` on an arm64 simulator.

## Live events

Run each check after one fresh launch of the corresponding app. A pass requires exactly two
events, nested items and a redacted token. The second event must have no parameters.

```sh
hopi=hopi-cli/build/install/hopi-cli/bin/hopi
"$hopi" events --app dev.example.analytics --platform android --json | python3 compat/verify_artifacts.py firebase-events
"$hopi" events --app dev.example.analytics --platform ios --json | python3 compat/verify_artifacts.py firebase-events
```

For a negative control, add `-Pprobe.observe=false` to the Debug Gradle invocation, rebuild
the app, reinstall and launch it again. The same CLI command should exit with code 4
because the fixture enables no other analytics source.
