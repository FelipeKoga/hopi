# Idle tail disconnects

Does a client that disconnects from `events.tail` leave a writer and a subscription behind
until the next analytics event?

Use JDK 17 from the repository root. The CLI distribution supplies the JVM runtime jars.
Run each measurement in a fresh JVM.

```sh
./gradlew :hopi-cli:installDist
lib="$PWD/hopi-cli/build/install/hopi-cli/lib"
java -cp "$lib/*" benchmark/bridge/TailLifecycle.java
java -Xmx64m -XX:ActiveProcessorCount=1 -cp "$lib/*" benchmark/bridge/TailLifecycle.java
```

For the baseline, build the distribution at `4bd0cd593f281e841dda1b711f380257253cdc49`
in a separate checkout. Point `lib` at that checkout's installation and run the same two
`java` commands here, keeping the probe unchanged.

The probe runs 12 sequential `BridgeSession` readers per command over in-memory connections.
Each sends `hello` and a tail request against an empty store. The transport returns EOF after
the reader has handled both commands and the writer has sent `hello`. Further writes fail.
The probe joins the actual writer threads with a shared two-second observation window per
group and counts the stores' listeners by reflection so it can inspect both versions.
It then adds one analytics event and counts attempts to write to the disconnected clients.
These are resource counts. They do not estimate heap bytes or idle CPU time.

Both JVM configurations gave the same counts on JDK 17.0.13. Each row covers 12 disconnects.

| Version | Observation | Live writers | Listeners | Connections closed | Writes after EOF |
| --- | --- | ---: | ---: | ---: | ---: |
| Both | `logs.tail` control | 0 | 0 | 12 | 0 |
| Baseline | `events.tail` before the event | 12 | 12 | 0 | 0 |
| Baseline | After the event | 0 | 0 | 12 | 12 |
| Fixed | `events.tail` before the event | 0 | 0 | 12 | 0 |
| Fixed | After the event | 0 | 0 | 12 | 0 |

The regression tests also cover a half-close with queued events, a failed write and an
unavailable runtime. They check that a live queue overflow can still interrupt a blocked
write after the reader exits, both during backlog replay and during live delivery. The
tests synchronise on connection and thread completion, independently of the benchmark's
observation window.

```sh
./gradlew :hopi-core:jvmTest --tests '*EventsBridgeSessionTest'
```
