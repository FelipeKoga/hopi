# Running an app on APKSim

[APKSim](https://developer.android.com/agents/skills/devtools/android-cli/skill) (droidsim) runs an
Android app as one macOS process. Hopi reaches an app on APKSim in **host trust mode**, with no
setup: the CLI and the viewer detect APKSim by themselves and connect, and can be told to refuse it
instead. Host trust prints no warning at run time; read the risk below before you use it.

## The risk

On an Android device or emulator, the bridge's proof file sits in the app's private storage, which
only the app's uid (and `run-as`) can open, and the bridge reads the key line only from adb's shell
and the app's own uid. APKSim has neither: the app is a process of your macOS user, its private
files are files in your home directory, and its sockets are host sockets that every peer reaches as
your user.

So, in host trust mode, **any process running as your macOS user can read the app's key and pose
as the app, or talk to its bridge** (as it can for an iOS simulator or JVM app). That is the
threat model of every Hopi transport (see [ARCHITECTURE.md](ARCHITECTURE.md#threat-model)): the
host user is trusted. Use APKSim only with synthetic data, on a machine and user account you trust,
and never with production credentials.

## How Hopi detects APKSim

Detection uses only what the host itself observes, never what the app or the peer of a connection
reports. All of these must hold for the device you chose (`--device`, or the only one adb lists):

1. `adb devices -l` lists it ready, with model `droidsim`, at a loopback serial `127.0.0.1:PORT`;
2. exactly one process listens on that port, it runs as your user, and it is APKSim's
   `apksim adbd … --instance NAME`;
3. exactly one process of your user is APKSim's engine for that instance
   (`apksim_engine --config …/.apksim/run/NAME/launcher.conf … --run=PACKAGE`).

If any step fails, the device is treated as a common Android device: adb forward and `run-as`,
which an APKSim app cannot serve, so the command fails instead of trusting the host. Nothing a
device reports about itself (its model or properties) is enough to enter host trust mode.

Once detected, Hopi reads the bridge's proof file as the host file it is
(`~/.apksim/run/NAME/data/data/PACKAGE/cache/hopi/APP.proof`, owned by your user, not a link) and
connects to the one host socket that stands in for the bridge's abstract socket
`@hopi.APP` in that engine: `/tmp/ds-abs-<engine pid>-<FNV-1a 64 of "hopi.APP">.sock`, owned by
your user. The key goes to that socket only, first line as on every transport, and `hello` must
show the proof, as on Android.

The app's runtime has its own condition: it reads the key line from peers other than adb's shell
and its own uid only when it runs on droidsim (model and hardware both `droidsim`). The key is still
required. The runtime is debug only: release builds contain none of it (`verifyReleaseHasNoRuntime`).

## Using it

```sh
python3 sample/devserver/devserver.py --port 28765 --nodelay
./gradlew -Psample.devServerPort=28765 :sample:androidApp:assembleDebug
android apksim -- sample/androidApp/build/outputs/apk/debug/androidApp-debug.apk --instance sample --headless
android apksim -- adbd --port 16191 --instance sample    # lets adb (and Hopi) see the instance
adb connect 127.0.0.1:16191
hopi list --device 127.0.0.1:16191 --app dev.koga.hopi.sample
```

The Android CLI used here (1.1) needs `ANDROID_CLI_APKSIM=1` in the environment for `android apksim`.
APKSim reaches the host loopback directly, so the sample needs no `adb reverse`. `hopi apps` lists
the app as `APKSim <instance>`. Host trust is on by default and prints no warning at run time; the
risk it takes is described above.

Several instances can run at once, each with its own adbd port and app; every command names its
device with `--device`, and nothing Hopi keeps on the host is shared between them (no pairing, no
port, no state file).

To refuse APKSim apps instead, pass `--no-trust-host-simulator` to `hopi` (any command, including
`hopi viewer`) or start the viewer with it. A detected APKSim device then fails with exit code 2 and
`APKSim host trust is off …`, and the viewer shows "APKSim Host Trust Is Off".

## Limitations

- macOS only (detection reads `lsof` and `ps`), and only for APKSim versions whose adbd and engine
  processes, and socket file names, look as described above; a change there turns detection or the
  connection off, never trust on.
- An APKSim adbd has no `run-as` and does not support `adb forward` to an app or `adb reverse`.
