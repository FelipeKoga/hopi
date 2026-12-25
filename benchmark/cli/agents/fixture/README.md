# Reproduce one pair of captures

Use JDK 17 and set `HOPI_REPO` to the absolute path of the unpacked `hopi-maven-0.4.0`
directory containing `io/`. From the Hopi repository root, build both JVM applications.
Gradle resolves all Hopi artifacts exclusively from this directory.

```sh
fixture=benchmark/cli/agents/fixture
./gradlew -p "$fixture" -PhopiRepo="$HOPI_REPO" --max-workers=2 installDist
```

Run each application once in a fresh JVM. Use separate private directories. Keep this
source tree, the seed and the answer key outside the participant's working directory.

```sh
seed=1
plain_dir=$(mktemp -d)
capture_dir=$(mktemp -d)
"$fixture/plain/build/install/plain/bin/plain" "$seed" "$plain_dir"
"$fixture/capture/build/install/capture/bin/capture" "$seed" "$capture_dir" &
capture_pid=$!
```

Each process prints `READY` to stdout after consuming all 20 responses. SLF4J may print
startup warnings to stderr. The plain process closes `$plain_dir/app.log` and exits.
The capture process waits for `$capture_dir/bridge.json` before signaling readiness and
stays alive for the CLI. The bridge file contains a session credential. Keep it private.
After the second `READY`, check the bridge and stop the process when done.

```sh
hopi list --bridge-file "$capture_dir/bridge.json" --json
kill "$capture_pid"
wait "$capture_pid" || true
```

The shared Kotlin 2.2.21 code sends 19 successful GETs and one failing POST, in sequence,
through Ktor 3.3.3 `MockEngine`. No requests leave the process. The plain app uses
`Logging` at `BODY` level and has no Hopi dependencies. The capture app starts Hopi 0.4.0
with the agent bridge enabled, rule persistence and summary logging disabled, then installs
the Hopi Ktor plugin.

| Seed | POST position (1–20) | URL | Status | JSON `.error` | Response bytes |
| --- | ---: | --- | ---: | --- | ---: |
| 1 | 14 | `https://warehouse.test/v2/reservations/817` | 409 | `bin_conflict` | 15,588 |
| 2 | 6 | `https://warehouse.test/v2/dispatches/642` | 502 | `relay_timeout` | 15,589 |
| 3 | 11 | `https://warehouse.test/v2/manifests/391` | 422 | `weight_mismatch` | 15,591 |
| 4 | 9 | `https://warehouse.test/v2/transfers/523` | 504 | `dock_timeout` | 15,588 |
