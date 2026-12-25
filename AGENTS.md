# Hopi

Debug-only network inspector and performance monitor for Android, iOS (KMP) and JVM apps, a native
macOS viewer (`hopi-mac`, SwiftUI) and the `hopi` CLI. Read first: `docs/ARCHITECTURE.md` (modules,
wire protocol), `docs/ROADMAP.md` (the rule for every new tool), `docs/GUIDE.md#building`.

## Prepare a fresh checkout or worktree

- JDK 17 (`JAVA_HOME`), Android SDK, Xcode 27.1 with an iOS simulator (iOS tests in `check`).
- `local.properties` is ignored: create it with `sdk.dir=<Android SDK path>` (usually
  `$HOME/Library/Android/sdk`). It holds no secret; never copy release or signing files.
- `./gradlew help` once to download Gradle and dependencies.
- macOS viewer only: `brew install xcodegen`, then `cd hopi-mac && xcodegen generate`.

## Verify a change

Quick, JVM only (minutes), for most changes:

    ./gradlew --continue :hopi-api:jvmTest :hopi-core:jvmTest :hopi-ktor:jvmTest :hopi-network:jvmTest :hopi-cli:test :hopi-connect:test :hopi-perf:jvmTest

Full base check, the CI's (slow; needs the iOS simulator). Run it before a PR:

    ./gradlew --continue :hopi-api:jvmTest :hopi-core:jvmTest :hopi-ktor:jvmTest :hopi-network:jvmTest :hopi-cli:test :hopi-connect:test :hopi-perf:jvmTest :hopi-perf:testAndroidHostTest check :sample:androidApp:assembleDebug :sample:androidApp:verifyReleaseHasNoRuntime :hopi-network:testAndroidHostTest :sample:shared:verifyIosReleaseExcludesCapture :gradle-plugin:hopi-gradle-plugin:functionalTest :checkPublication

macOS viewer changes: `cd hopi-mac && xcodebuild -project Hopi.xcodeproj -scheme Hopi -configuration Debug -derivedDataPath build build`.

Check the sample's iOS Debug framework in a separate Gradle invocation. CI also checks a Debug
consumer in `compat/run.sh`.

    ./gradlew -Phopi.enabled=true :sample:shared:verifyIosDebugIncludesCapture

## See a change running (viewer, CLI)

The viewer and the CLI need a live debug app with traffic. With the Android emulator:

    $ANDROID_HOME/emulator/emulator -avd <avd> -no-window &   # any AVD from `emulator -list-avds`
    python3 sample/devserver/devserver.py &                    # the sample's server, 127.0.0.1:8765
    adb wait-for-device && adb reverse tcp:8765 tcp:8765
    ./gradlew :sample:androidApp:installDebug && adb shell am start -n dev.koga.hopi.sample/.MainActivity

Then build and open the viewer (`hopi-mac/README.md`), or `./gradlew :hopi-cli:installDist` for the
CLI, and make requests in the sample (Items, Reload). Capture what you see with
`screencapture -x <file>.png`. Stop the emulator, the server and the viewer when done.

To read and drive the viewer from a script or an agent, use `hopi-mac/scripts/viewer-ax` instead of
writing click scripts (first run compiles and caches it; the calling terminal needs Accessibility
permission). The accessibility tree is also the proof of the screen when `screencapture` is denied:

    open hopi-mac/build/Build/Products/Debug/Hopi.app
    hopi-mac/scripts/viewer-ax wait app-picker      # the viewer is up
    hopi-mac/scripts/viewer-ax tree                 # roles, ids, labels, values, selected
    hopi-mac/scripts/viewer-ax row 2 --cmd          # ⌘-click row 2 of the requests table (--shift, --right)
    hopi-mac/scripts/viewer-ax press export         # AXPress by identifier or label
    hopi-mac/scripts/viewer-ax key escape           # keys: arrows, tab, return, letters (--cmd --shift --opt)

`viewer-ax --help` lists the commands and exit codes.

## Rules

- A public API change updates its ABI dump: `./gradlew updateLegacyAbi`, and commit the dump.
- Android and iOS release builds must exclude all capture code, `hopi-api` and the Ktor plugin.
  The only exception is the optional `hopi-track` module with its two empty methods for shared
  Kotlin calls. Check it with `compat/dispatcher/check.sh`. The sample has no such dependency.
  Both `verifyReleaseHasNoRuntime` and `verifyIosReleaseExcludesCapture` must keep passing.
  Credentials stay redacted on every surface.
- A new tool is its own runtime module, off by default (`docs/ROADMAP.md`), with its data on the
  log line, the bridge/CLI and the macOS viewer.
- `hopi.version` lives only in `gradle.properties`.
- Never run publish or release tasks (`publish*`, `scripts/*release*`, `-Phopi.release=true`).
