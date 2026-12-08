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

## Rules

- A public API change updates its ABI dump: `./gradlew updateLegacyAbi`, and commit the dump.
- Release builds link no runtime: `verifyReleaseHasNoRuntime` and `verifyIosReleaseExcludesCapture`
  must keep passing. Credentials stay redacted on every surface.
- A new tool is its own runtime module, off by default (`docs/ROADMAP.md`), with its data on the
  log line, the bridge/CLI and the macOS viewer.
- `hopi.version` lives only in `gradle.properties`.
- Never run publish or release tasks (`publish*`, `scripts/*release*`, `-Phopi.release=true`).
