# HopiAnalytics.track in shared Kotlin

[Checkout](shared/src/commonMain/kotlin/dev/example/flow/Checkout.kt) calls two local analytics
providers and Hopi after the app's consent check. The same Kotlin file runs on Android and iOS
in both Debug and Release.

## Setup

[Install Hopi 0.4.0](../../docs/GUIDE.md#install) and apply `io.github.felipekoga.hopi` to
the Android application and the KMP module that builds the iOS framework. If Maven Central
cannot resolve 0.4.0, [install the tagged sources in Maven Local](../../docs/GUIDE.md#from-source).

```kotlin
// shared/build.gradle.kts
kotlin {
    sourceSets.commonMain.dependencies {
        implementation("io.github.felipekoga.hopi:hopi-track:0.4.0")
    }
}
```

```kotlin
// androidApp/build.gradle.kts and shared/build.gradle.kts
dependencies {
    debugImplementation("io.github.felipekoga.hopi:hopi-analytics:0.4.0")
}

hopi {
    analytics { enabled.set(true) }
    redactQueryParameters("email", "internalId") // app-specific private fields
}
```

Android starts automatically. On iOS, [start Hopi once from Kotlin](../../docs/GUIDE.md#start-ios-from-kotlin)
before the first event. See the [Debug entry point](shared/src/iosInspected/kotlin/dev/example/flow/Store.kt)
and [source selection](shared/build.gradle.kts). The [host](iosApp/App.swift) needs no Hopi code.

Call Hopi in your existing service after consent. Reuse the parameters already sent to the other providers.

```kotlin
import dev.koga.hopi.analytics.HopiAnalytics

HopiAnalytics.track(name, params)
```

Pass only the name for events without parameters. Debug captures up to 32 top-level scalar
parameters under provider `app`. The viewer and `hopi events` receive the same values. Configure
redaction for personal data or leave it out of the map. These calls skip summary logs.

In Debug the plugin substitutes `hopi-api` for `hopi-track` to capture events. In Release,
[both methods](../../hopi-track/src/commonMain/kotlin/dev/koga/hopi/analytics/HopiAnalytics.kt)
return immediately. They have no storage, logging or runtime dependency. Kotlin evaluates
arguments before the call. The full API, callback registration, startup and capture stay in Debug.

## Verify the integration

On Apple silicon with the [build prerequisites](../../AGENTS.md) and XcodeGen, run the following
from the repository root. No vendor account or signing team is needed.

```sh
compat/dispatcher/check.sh
```

The script switches from Debug to Release and back without cleaning. The
[checks](../verify_artifacts.py) inspect both empty methods in the unminified APK and AAB,
the iOS simulator and device frameworks, headers, app bundle and link map. A Debug iOS build
with the plugin disabled must also link the same host.

## Run the test apps

Install each control from `compat/dispatcher/build/off`, then its replacement from
`compat/dispatcher/build/on`. Relaunch after replacing a build. Debug and Release should
display `A=2 B=2`. The app checks that the two ordinary providers receive both purchases
unchanged. It skips an initial denial and an event after revocation of consent.

With capture disabled the CLI should exit with code 4. With capture enabled, verify both
authorized events after one launch.

```sh
set -o pipefail
./gradlew :hopi-cli:installDist
hopi=hopi-cli/build/install/hopi-cli/bin/hopi
"$hopi" events --app dev.example.dispatch --platform android --json | python3 compat/verify_artifacts.py dispatcher-events
"$hopi" events --app dev.example.dispatch.kotlin --platform ios --json | python3 compat/verify_artifacts.py dispatcher-events
```

The CLI must show both purchases with value and currency. The token, API key, email and two
other configured fields must be masked. The app uses synthetic values and sends nothing to
an external analytics service.
