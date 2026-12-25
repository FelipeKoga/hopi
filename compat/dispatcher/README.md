# Analytics dispatcher probes

The [Android app](androidApp) and the Kotlin iOS app use the same [library](shared/src/commonMain/kotlin/dev/example/flow/Checkout.kt). The Swift app calls a [native implementation](iosApp/NativeCheckout.swift). Each sends two identical purchases to two local sinks. The apps check the original arguments, both destination counts and the unselected overload. A refused event returns before dispatch. The Swift probe uses one dictionary from Kotlin and one from Foundation JSON decoding.

## Build and inspect

On Apple silicon, use the [project build prerequisites](../../AGENTS.md) and XcodeGen. From the repository root run

```sh
compat/dispatcher/check.sh
```

The script runs the real plugin from the checkout, without a vendor SDK or credentials. It builds the controls and the observed apps, then switches to Release without cleaning. The [artifact checks](../verify_artifacts.py) inspect the APK, AAB, iOS frameworks, executables, bundled files and link maps. It also builds a Debug Swift app with the framework integration disabled and switches back to the instrumented build.

The [XcodeGen specification](iosApp/project.yml) pairs two source files in the Swift target. Generate the Debug copy before running XcodeGen. The Kotlin and Swift apps link different builds of a framework with the same name. Use the script so each links the matching implementation.

## Run on devices

Install each control from `compat/dispatcher/build/off`, then the corresponding app from `compat/dispatcher/build/on`. Relaunch after replacing a build. The screen must report `A=2 B=2 overload=1` in both builds. The control's analytics tool is disabled. The `events` command should exit with status 4. Each observed app should pass its respective command after one launch.

```sh
set -o pipefail
./gradlew :hopi-cli:installDist
hopi=hopi-cli/build/install/hopi-cli/bin/hopi
"$hopi" events --app dev.example.dispatch --platform android --json | python3 compat/verify_artifacts.py dispatcher-events
"$hopi" events --app dev.example.dispatch.kotlin --platform ios --json | python3 compat/verify_artifacts.py dispatcher-events
"$hopi" events --app dev.example.dispatch.swift --platform ios --json | python3 compat/verify_artifacts.py dispatcher-events
```

The check requires two purchases, each with value and currency, a masked credential and a masked custom field. The unselected email, the denied action and the overload must be absent. The CLI reads the local analytics store. Neither app configures text log capture.

## Negative checks

The plugin's TestKit suite exercises a missing or renamed class, wrong method, duplicate class, excluded implementation, static target, Debug opt-out and configuration cache reuse. The compiler tests cover missing and ambiguous declarations, unsupported signatures and type compatibility.

```sh
./gradlew :gradle-plugin:hopi-gradle-plugin:test :gradle-plugin:hopi-gradle-plugin:functionalTest
```
