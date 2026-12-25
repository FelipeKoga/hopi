# Keeping Hopi out of production

## Optional shared analytics calls

The [KMP analytics example](../../compat/dispatcher/README.md) uses the standalone `hopi-track`
dependency in `commonMain`. This is the one exception to the original 0.3.0 release rules below.
The only methods are `HopiAnalytics.track(name)` and `HopiAnalytics.track(name, params)`. Release
has no registry, counters, logging, bridge or analytics runtime. Arguments are evaluated by
the caller. Android uses the JVM JAR to avoid the extra `R` class generated for an AAR.
Omit this dependency and keep all Hopi calls in Debug if you need zero Hopi classes.

Run `compat/dispatcher/check.sh` to inspect the unminified APK and AAB, iOS frameworks and linked
app. The Gradle guard verifies the module identity and contents separately. It checks JVM bytecode
on Android and KLIB structure on iOS. See [Release guards](../ARCHITECTURE.md#release-guards).

## Migrate to 0.3.0

Keep the Gradle plugin applied so its guards run for every build. Use the [setup in the README](../../README.md#setup)
and update the plugin and all Hopi dependencies together.

- **Android.** Use `debugImplementation` for every Hopi module, including `hopi-api` and
  `hopi-ktor`. Move imports, client installation and calls to `src/debug`. An app that needs a
  shared entry point can provide its own interface and a Release implementation with no Hopi types.
  See the [Debug](../../compat/android/app/src/debug/kotlin/floor/app/Client.kt) and
  [Release](../../compat/android/app/src/release/kotlin/floor/app/Client.kt) Ktor clients.
- **Kotlin Multiplatform.** Remove Hopi dependencies and exports from `commonMain` and unconditional
  platform source sets. Keep the app's regular Ktor client there. Configure Hopi-specific sources
  and dependencies only when [`hopi.iosRuntime`](../../compat/kmp/shared/build.gradle.kts) is true.
  [Start from Kotlin](../GUIDE.md#start-ios-from-kotlin) to keep the iOS host independent of Hopi.
- **Swift.** The generated `Hopi.shared.start()` exists only in a Debug framework with Hopi enabled.
  Wrap the call in `#if DEBUG` and make sure the compilation condition matches your framework.
  For custom configurations or a Debug build without Hopi use a matching Swift condition.
  Build Release in a separate Gradle invocation. An Xcode archive must use a clean framework.

An API call inside a runtime `if` still requires the library to compile. Remove the dependency from
the production build itself. Switching capture off or disabling persistence does not remove code.

For a [Debug-only analytics destination](../GUIDE.md#register-a-kotlin-destination), add `HopiAnalytics.destination`
to its list only in Kotlin sources compiled for Debug. Its regular factory builds the same service
with the production destinations. Release has no Hopi callback, empty implementation or API.

For [Firebase Analytics](../GUIDE.md#firebase-analytics-on-android-and-ios), keep the SDK's `logEvent` calls in
production sources. With the Debug option enabled, the Android plugin instruments those calls
and the iOS Debug runtime observes the Firebase method. Neither platform needs a Hopi call
at the event site or a Release stub. The [probes](../../compat/firebase/README.md) check that
Firebase remains in the production binaries and Hopi is absent.

## Verify the integration

Run these checks from this repository on a Mac with the [build prerequisites](../GUIDE.md#building).
The first two commands check the sample. The [consumer matrix](../../compat/README.md) uses
separate projects and the locally built packages, including a minified Android app.

```sh
./gradlew :sample:androidApp:verifyDebugCapture :sample:androidApp:verifyReleaseHasNoRuntime \
  :sample:shared:verifyIosReleaseExcludesCapture :gradle-plugin:hopi-gradle-plugin:functionalTest
./gradlew -Phopi.enabled=true :sample:shared:verifyIosDebugIncludesCapture
./gradlew :checkPublication
bash compat/run.sh
```

For a negative control, `./gradlew -Phopi.enabled=true :sample:shared:verifyIosReleaseExcludesCapture`
must fail in the iOS release guard. The functional tests also exercise dependency and file inputs
that must stop a build. Keep positive controls in Debug so a missing integration cannot pass as isolation.

### Check what you ship

The plugin inspects Gradle dependency graphs and recognized archives before optimization. It cannot
certify a third party's relocated or already obfuscated code, a precompiled Apple framework or an
artifact repackaged outside Gradle. Add a check in the app's distribution pipeline before signing.

- Inspect every DEX in the APK and AAB for definitions and references under `dev.koga.hopi`.
  Check the merged manifest, native libraries and the R8 mapping from the same build.
  R8 can rename all surviving classes. A search of the optimized DEX alone missed four in 0.2.0.
- Check iOS framework headers and binaries, the linked app executable, each extension and embedded
  framework, and the link map. Include Swift exports, Kotlin package symbols and native hooks.
  Static linking can leave no framework name in the list of dynamic libraries.
- Fail when an expected input is missing or unreadable. Adapt the
  [artifact checks](../../compat/verify_artifacts.py) to the app's package, framework names and
  distribution format. Verify each configuration that can reach a store or customers.

For example, to build the iOS sample for a device and list its defined Objective-C symbols locally:

```sh
xcodebuild -project sample/iosApp/iosApp.xcodeproj -scheme iosApp -configuration Release \
  -destination 'generic/platform=iOS' -derivedDataPath build/ios-audit \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO build
xcrun nm -U build/ios-audit/Build/Products/Release-iphoneos/HopiSample.app/HopiSample
```

Expect zero `_OBJC_CLASS_$_SharedHopi*` symbols. The sample's own name and package include
“Hopi”, so an unqualified search for that word gives false positives.

## Why 0.2.0 needs a migration

Local builds of `d620e11` on 2026-12-24 passed the old runtime checks with 37 Hopi API and Ktor
classes in the sample's Release APK, four renamed classes in the minified consumer and 17 exported
`SharedHopi*` classes in the iOS sample executable. The iOS plugin added the API and generated a
startup stub even without capture. A local network AAR also passed the Android guard with 115
runtime classes. These observations apply to 0.2.0 and explain the stricter contract in 0.3.0.

## What we checked for 0.3.0

On 2026-12-24, local consumer builds used Gradle 9.7.1, Android Gradle Plugin 9.4.0 and
Kotlin 2.4.20. Both apps had neutral package and product names.

- The Android app with just the network dependency in Debug had 603 Hopi classes in its Debug APK.
  The Release APK and AAB each had zero Hopi definitions and zero referenced Hopi types.
  Adding the API, network runtime, a local AAR or the same AAR through another project stopped
  the Release build.
- The iOS arm64 app linked a static framework into a Swift host. Its Debug executable had 18
  exported Hopi classes. The Release header, framework, executable and link map had no Hopi
  classes or package symbols with the Gradle plugin applied. The control without the plugin
  also had none. Forcing the runtime on for the Release link stopped the build.
- A second consumer used one KMP module with both Android and iOS targets. Its Android app
  and iOS simulator framework contained Hopi in Debug and passed the Release isolation checks.

We also built the repository sample. The Release APK and AAB each had two DEX files, no Hopi SDK
classes and no references to SDK types. The Release app built for iPhone had no Hopi package, native
hook or Objective-C class symbols in the executable or link map. The sample retains its own package
name and workload labels.

These were local builds without distribution signing. Repeat the checks on the exact artifacts
your app distributes.
