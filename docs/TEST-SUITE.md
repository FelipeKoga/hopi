# Regression suite audit

The baseline is [8b3ac4da](https://github.com/FelipeKoga/hopi/commit/8b3ac4daed4297e063182c297132fb115571ea33).
The comparison covers all JVM, Android host, iOS simulator and plugin tests in the
base check. The floor TestKit task runs the same nine scenarios on Gradle 8.0.2.
The sample and consumer builds, device tests and benchmarks have separate entry points.

## Local comparison

The two revisions used separate worktrees on the same 8 GB Apple Silicon Mac with
JDK 17, Gradle 9.7.1 and Xcode 27.1. The baseline ran on December 26, the candidate
on December 31. Each run forced all 29 test tasks with test sources to execute.
Time covers Gradle startup, any compilation, linking, test execution and reporting.
The first run in each worktree includes compilation. Time spent waiting
to run on the Mac is excluded. An interrupted two-worker pilot and a candidate
run interrupted before it wrote a complete result are excluded. Both worktrees use the
same parent commit, before [the CLI change](https://github.com/FelipeKoga/hopi/pull/47).
System load, dependency caches and native linking time can differ between sessions.

| Revision | Run | Wall time | Executions | Failures | Skipped |
| --- | ---: | ---: | ---: | ---: | ---: |
| Baseline | 1 | 31m09s | 1,611 | 1 | 0 |
| Baseline | 2 | 15m16s | 1,611 | 1 | 0 |
| Candidate | 1 | 7m17s | 1,589 | 0 | 0 |

The 22 fewer executions comprise eight folded or removed tests, thirteen empty
benchmark returns (six shared cases on two targets and one JVM case) and one timing
report moved to an explicit task. All nine TestKit scenarios ran. They used one
fixture daemon, down from nine, and the process exited after the class. Time in
the class fell from 465.75 s on the second baseline run to 107.66 s. The unchanged
`HookCostTest` also fell from 72.86 s to 10.53 s, so the difference between sessions
cannot be attributed entirely to these changes. The workflow includes additional
builds and runner waits.

Both baseline runs failed in `UrlSessionCaptureTest.sessionsAndTasksCreatedBeforeStart`.
The suspended task returned no data after another test spent 73–76 s in the hook
benchmark. The task now resumes as soon as the hooks are installed. The test checks
the completion error, all 3,000 bytes and the absence of a partial capture.
The [previous fix](https://github.com/FelipeKoga/hopi/commit/6803e51e) still waits for a response before suspension.
The failure reproduced twice. Neither run established a specific URLSession
error or showed a pass/fail reversal at that revision.

### Repeat the measurement

Prepare the checkout as in [AGENTS.md](../AGENTS.md). Save this init script outside
the repository as `repeat.gradle` and point `REPEAT` at its absolute path. It bypasses
test result reuse while leaving compilation incremental.

```groovy
allprojects {
    tasks.withType(org.gradle.api.tasks.testing.AbstractTestTask).configureEach {
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf('measure actual test executions') { true }
    }
}
```

Run the following command twice per revision. Save each run's
`build/test-results/<task>/TEST-*.xml` from each module before starting the next one.
Count the tests, failures, errors and skips from newly written XML files only.
Use `build/reports/profile` to check which tasks ran.

```sh
time ./gradlew --console=plain --max-workers=1 \
  '-Dorg.gradle.jvmargs=-Xmx1280m -XX:MaxMetaspaceSize=640m -XX:ActiveProcessorCount=2 -Dfile.encoding=UTF-8' \
  -I "$REPEAT" --profile --continue jvmTest iosSimulatorArm64Test testAndroidHostTest \
  :hopi-cli:test :hopi-connect:test :gradle-plugin:hopi-instrument:test \
  :gradle-plugin:hopi-gradle-plugin:test :gradle-plugin:hopi-gradle-plugin:functionalTest
```

## Decisions

The local comparison covers 1,251 declarations on the baseline and 1,243 after the audit.
The subsequent [CLI change](https://github.com/FelipeKoga/hopi/pull/47) added three
CLI and two core cases. Retain all five, bringing the audited suite to 1,248.
It counts Kotlin `@Test` declarations once per source file. A shared
test can run on several targets. The module counts include opt-in benchmarks. Classify
each test as **retain** unless listed below. Tests that delegate to helpers are counted
with the assertions in those helpers.

| Area | Baseline | Guarantees to retain | Exceptions |
| --- | ---: | --- | --- |
| Core | 436 | Redaction, storage limits, wire compatibility, slow readers, shutdown and matching semantics | Simplify wake, watchdog and glob timing. Exclude seven opt-in hot-path methods that returned immediately from normal test reports. |
| Network | 246 | Byte fidelity, bounds, cancellation, request edits, URLSession and Android interception | Simplify event waits and duplicate checks. Remove two Ktor probes and move the print-only overhead run out of the default suite. |
| CLI and connect | 260 | Argument validation, framing, decoding, device discovery, exported data and installed binary | Simplify concurrent socket cleanup in the shared fake daemon. Keep round-trip and invalid-input checks in helpers. |
| Analytics | 78 | Secret masking, snapshot semantics, reentrancy, loss accounting and Firebase interception | Simplify timing with controlled clocks. Assert the failing runtime was actually called. |
| Gradle plugin and instrumentation | 60 | Bytecode, variant dependency graphs, ABI floors, incremental builds and release guards | Simplify TestKit setup. Remove the Firebase literal check and the assertion about Gradle diagnostic wording. |
| Performance | 59 | Platform monitors, sampling, thresholds and idle costs | Retain, including comparisons of separately declared defaults. |
| Accessibility | 51 | Traversal, timing, findings and OS adapters | Replace the wall-limit constant check with behavior immediately before and at two seconds. |
| API and track | 35 | Registration, no-op behavior, forwarding and defensive copying | Fold four duplicate cases into registration and disabled analytics tests. Remove plain property round trips and repeating an identical no-op call 100 times. |
| Logs, start and Ktor | 26 | Stream forwarding, startup, client isolation, hooks and redaction | Close the last pipe writer before checking forwarded bytes. Remove Ktor's own registration checks and trivial setter reads. |

The standalone Firebase consumer test, sample server and Swift tests, macOS unit and UI tests,
scope script and consumer matrix are retained. The existing giant-body benchmarks remain opt-in.
The overhead report is available with `./gradlew :hopi-network:jvmOverheadBenchmark`.

### Eight cases folded or removed

| Old case | Decision | Coverage that remains |
| --- | --- | --- |
| `HopiRuntimesTest` initial Ktor slot and network status (2) | Simplify | The corresponding write-once tests now check the initial values. |
| `HopiPerfRuntimeTest.theSlotIsWrittenOnce` | Simplify | `HopiRuntimesTest.thePerfSlotIsWrittenOnce` also checks that the original runtime receives the call. |
| `HopiAnalyticsTest.withoutARuntimeTrackDoesNothingAndIsNotActive` | Simplify | The disabled tracker test checks inactivity, unreadable maps and the drop count. |
| `WalkerTest.theWallLimitIsTwoSeconds` | Simplify | The traversal stops exactly at the limit and can read a node just before it. |
| `FirebaseRewriterTest.theHookIsTheOneHopiAnalyticsHas` | Remove | The rewritten fixture and actual hook check both sides of the call. |
| `RulesTest.theRuleStateIsEmptyByReferenceWithoutRules` | Remove | The core and Ktor tests already check the empty singleton after rule removal. |
| `RulesTest.theInternalCallConstructorsHopiBuildsOnExist` | Remove | Kotlin compiles the calls and the integration tests exercise them. |

### Evidence behind the decisions

- [The latest main check](https://github.com/FelipeKoga/hopi/actions/runs/52040698178/job/160908549610)
  failed in `UsbmuxdTest.tearDown`. The report shows `ConcurrentHashMap.KeyIterator.next`
  called by `toList` in `FakeUsbmuxd.close` while the relay was closing sockets.
  Iterate the live set as in the [production fix](https://github.com/FelipeKoga/hopi/commit/0072d81b).
  The same report showed a relay asking a closed socket for its input stream.
  Register both ends before handing them to relay threads and open the streams
  before either thread can close the pair. Keep the fragmented reply and connection
  assertions. In a local teardown probe, removing the only element immediately after
  the size read reproduced the same exception in 10/10 calls before the change and
  0/10 after. This deliberately forced interleaving does not estimate a flake rate.
- During an incremental version bump, `publishedCoordinatesArePerVariant` caught the plugin
  resolving the previous runtime. The [version fix](https://github.com/FelipeKoga/hopi/commit/44bbb6a0a8ea2bd21d1f72dcc2c6c0587563b221)
  extended the unit check too. Keep both. TestKit still recreates each project, and the
  Debug to Release switch requests the same tasks so cache invalidation is exercised.
- [The leased watchdog regression](design/perf-monitors.md) missed a real hang during
  a lease. Await the lease wait itself and require detection while the unit is still running.
  `HangDetectorTest` covers the exact time boundaries, including short units and process freezes.
- [Slow reader and EOF tests](https://github.com/FelipeKoga/hopi/pull/41) caught lost
  cleanup and a regression during the fix. [The isolated loading test](https://github.com/FelipeKoga/hopi/pull/39)
  caught an accidental Okio dependency. Keep both, even if a common-path test looks similar.
- `RuleEngineTest.noRuleIsTheEmptyStateByReference` covers identity before adding and
  after removing a rule. Ktor mock and response edit cases actually construct and consume
  calls. The old reflection test also rejected unrelated overloads. The Firebase bytecode
  fixture calls a hook with the expected binary signature, and the Android host test checks
  the real entry point. These checks supersede comparisons of descriptor constants.
- The glob test keeps four adversarial patterns, both input sizes and the 24× limit.
  Thread CPU time excludes time descheduled on a busy JVM. The test stops at the first
  passing set of rounds under the same three-attempt rule.
- URLSession batches leave each listener attached for at least 300 ms after its first
  transaction. The 64 parallel requests previously used a zero timeout that skipped
  receiving a duplicate altogether. Covered Ktor requests wait for a store pass.

## First CI comparison

Both checks included the CLI change. The base step includes compilation and testing.
The Gradle reports give the duration of the same nine passing TestKit scenarios
within that step. Runner wait is the time between job creation and start.

| Check | Runner wait | Base step | TestKit | Failure |
| --- | ---: | ---: | ---: | --- |
| [Main, f0e6be0a](https://github.com/FelipeKoga/hopi/actions/runs/52040698178/job/160908549610) | 4s | 38m19s | 17m57.84s | USB socket cleanup |
| [PR, af5053fc](https://github.com/FelipeKoga/hopi/actions/runs/53044154598/job/164250634162) | 5m14s | 26m46s | 11m12.82s | Bridge snapshot setup |

The base step took 11m33s less and TestKit accounted for 6m45s of the difference.
Runner loads can vary. Both checks failed before the consumer matrix, so these
times cannot establish the change in end-to-end workflow duration.

The new `newest` test could wait for a pending request with no viewer connected.
Draining IDs 1, 3 and 4 before submitting the pending ID 5 reproduced the timeout.
Connecting before waiting for the snapshot wakes the store and preserves the checks
for missing IDs, pending state and the exclusive `since` boundary. The corrected
test passed 50 forced and 100 ordinary JVM repetitions. Shutting down the test
connections and waiting for closure left zero reader or writer threads in both runs.

## Historical CI

[CI on December 26, 2026 UTC](https://github.com/FelipeKoga/hopi/actions/workflows/ci.yml?query=created%3A2026-12-26)
had 30 pull request runs. Of these, 24 had a completed `check`. Count identical start
and end timestamps within a run only once when GitHub carries a successful job into
a rerun. Of 33 executed checks, 20 passed and 13 failed. Nine failing attempts in six
runs later passed at the same revision. That is **6/24 runs (25%)** with observed
reversals. This is a lower bound because failed runs are not all retried. Multiple
failures can occur in one attempt. A reversal alone cannot distinguish a test race
from an intermittent production defect. This sample spans several revisions including
those before the [projection clock fix](https://github.com/FelipeKoga/hopi/commit/2ecb1af9).

| Run | Failing attempts before green | Failed checks |
| --- | ---: | --- |
| [51881712611](https://github.com/FelipeKoga/hopi/actions/runs/51881712611) | 2 | Ktor source cancellation, iOS upload reservations, leased watchdog, glob cost, projection |
| [51894475264](https://github.com/FelipeKoga/hopi/actions/runs/51894475264) | 1 | Field selection |
| [51907149102](https://github.com/FelipeKoga/hopi/actions/runs/51907149102) | 2 | Watchdog duration, iOS projection |
| [51972283781](https://github.com/FelipeKoga/hopi/actions/runs/51972283781) | 1 | iOS projection |
| [52020808130](https://github.com/FelipeKoga/hopi/actions/runs/52020808130) | 2 | Glob cost, leased watchdog and iOS hook budget |
| [52020839304](https://github.com/FelipeKoga/hopi/actions/runs/52020839304) | 1 | JVM dispatch guard and iOS hook budget |

Those nine failed checks occupied runners for 19,417 seconds in total. The last
two runs reported 423 and 299 µs per data hook against a 200 µs limit, on different
body sizes. The [next main check](https://github.com/FelipeKoga/hopi/actions/runs/52040698178/job/160908549610)
recorded 4–27 µs across those sizes. Retain the hook budget, all request sizes and
the check that connection hooks stay off the main thread. There is no evidence that
higher latency is safe. The upload reservation test likewise checks that cancellation
actually releases capacity.

### Where the pipeline waits

Full, successful first-attempt runs on December 26 with both matrix jobs, from the
Actions workflow and job timestamps. Wall time includes queues. Base check and the
floor TestKit step are already included in wall time.

| Run | Event | Workflow | Base check | Floor TestKit | Floor consumers | Current consumers |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| [51881695789](https://github.com/FelipeKoga/hopi/actions/runs/51881695789) | push | 76m47s | 39m26s | 5m59s | 7m36s | 7m27s |
| [51972193373](https://github.com/FelipeKoga/hopi/actions/runs/51972193373) | push | 34m52s | 17m09s | 5m30s | 7m08s | 4m44s |
| [52020228122](https://github.com/FelipeKoga/hopi/actions/runs/52020228122) | PR | 110m40s | 26m44s | 6m08s | 7m16s | 4m14s |
| [52020494604](https://github.com/FelipeKoga/hopi/actions/runs/52020494604) | PR | 67m52s | 35m25s | 2m48s | 3m44s | 5m26s |
| [52020506075](https://github.com/FelipeKoga/hopi/actions/runs/52020506075) | PR | 122m06s | 35m01s | 6m54s | 8m10s | 6m35s |
| [52026070774](https://github.com/FelipeKoga/hopi/actions/runs/52026070774) | PR | 96m52s | 34m48s | 6m01s | 6m55s | 5m54s |

Median workflow time was 86m49.5s. The median base step took 34m54.5s and the
floor TestKit step took 6m00s. The floor job finished after the current job in all six runs.
On [52020228122](https://github.com/FelipeKoga/hopi/actions/runs/52020228122/job/160842832627),
the check started 46m53s after creation. Another 20m32s elapsed before the floor job
started after the check. Together these gaps account for 67m25s of the 110m40s workflow.
Of that, 66m49s elapsed between job creation and runner start.
The log shows 496 s between linking the iOS Release framework
and its verification. Gradle output can interleave work, so that gap is a diagnostic
clue. In [52020506075](https://github.com/FelipeKoga/hopi/actions/runs/52020506075)
the floor job alone waited 48m29s after the check. More parallel jobs would also
require more runner slots. Profile the native link and compare queue and execution times separately before
splitting jobs. Both consumer toolchains and both release guards remain required.
