# Kotlin analytics destination on Android and iOS

[Checkout](shared/src/commonMain/kotlin/dev/example/flow/Checkout.kt) owns the consent check and
the list of destinations. The two regular destinations simulate different analytics providers.
The service delivers to each one after consent. Release uses the same service and both destinations.

## Integration

Apply the plugin to the Android app and the KMP framework module. Enable analytics with
`hopi { analytics { enabled.set(true) } }` and declare `hopi-analytics` using `debugImplementation`.
The Android app also declares `hopi-api` that way. The plugin provides it to the iOS Debug framework.

Register the callback in a Kotlin file compiled only for the two Debug builds. Use the service's
normal registration method. For example, this records only the name, value and currency.

```kotlin
addDestination(HopiAnalytics.destination("value", "currency"))
```

The [shared Debug registration](shared/src/inspected/kotlin/dev/example/flow/DebugAnalytics.kt)
also selects synthetic credentials to verify masking. The callback accepts a name and a map.
Register it once per service. Run the consent check before invoking the list of destinations.

| Build | Where the app creates its service |
| --- | --- |
| Android Debug | [Debug factory](androidApp/src/debug/kotlin/dev/example/flow/Store.kt). The Android provider starts Hopi automatically. |
| iOS Debug | [Kotlin factory](shared/src/iosInspected/kotlin/dev/example/flow/Store.kt). Call `dev.koga.hopi.setup.Hopi.start()` before registering the destination. |
| Release on both platforms | [Regular factory](shared/src/regular/kotlin/dev/example/flow/Store.kt). No Hopi dependency or callback. |

See how the [Android application](androidApp/build.gradle.kts) and the [KMP framework](shared/build.gradle.kts)
select these sources. The [iOS host](iosApp/App.swift) calls the same app factory in all builds.
It has no Hopi import, startup call, analytics code, compiler condition or generated Swift source.

## Verify the integration

On Apple silicon with the [build prerequisites](../../AGENTS.md) and XcodeGen, run the following
from the repository root. No signing team, vendor account or device is needed for this step.

```sh
compat/dispatcher/check.sh
```

The script builds both Debug configurations and switches to Release without cleaning. The
[checks](../verify_artifacts.py) inspect the unminified APK and AAB, iOS device and simulator
frameworks, headers, app bundles and link map. A final iOS Debug build with the plugin disabled
must still link the same host. Re-enabling the plugin must restore capture.

## Run the probes

Install each control from `compat/dispatcher/build/off`, then its replacement from
`compat/dispatcher/build/on`. Relaunch after replacing a build. Both screens must show
`A=2 B=2`. The app checks the original arguments and both destination counts. Two purchases
are authorized. An initial denial and a later revocation must prevent distribution.

The control's `events` command should exit with code 4 (tool disabled). Each enabled app
should pass the corresponding check after one launch.

```sh
set -o pipefail
./gradlew :hopi-cli:installDist
hopi=hopi-cli/build/install/hopi-cli/bin/hopi
"$hopi" events --app dev.example.dispatch --platform android --json | python3 compat/verify_artifacts.py dispatcher-events
"$hopi" events --app dev.example.dispatch.kotlin --platform ios --json | python3 compat/verify_artifacts.py dispatcher-events
```

The CLI must show two purchases with value and currency. The token, API key and both custom
redaction fields must be masked. The unselected email must be absent. This checks the arguments
that reached Hopi. Neither app reports delivery to a third-party service.
