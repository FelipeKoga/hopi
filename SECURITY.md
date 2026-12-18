# Security policy

## Supported versions

Only the latest published version receives security fixes, today `0.1.x`. Older versions do not.

## Reporting a vulnerability

Report a vulnerability in private, never in a public issue. Open the Security tab of
[`https://github.com/FelipeKoga/hopi`](https://github.com/FelipeKoga/hopi) and choose
"Report a vulnerability" (GitHub private vulnerability reporting).

Please include:
- the Hopi version;
- the platform (Android, iOS, JVM, macOS viewer, CLI) and its version;
- steps to reproduce;
- the impact.

Hopi is a personal project, maintained on a best-effort basis. There is no promised response time.

## Scope

Hopi is for debug builds only (README: "Debug builds only").

In scope:
- a Hopi runtime or capture code that reaches a release build, which `verifyReleaseHasNoRuntime` and `verifyIosReleaseExcludesCapture` should stop;
- a credential that appears without redaction on any surface: log, bridge, CLI, macOS viewer or export;
- the bridge or the CLI accepting a connection or a command from outside the local machine (other than through adb, see below), or from another app;
- an edit rule that carries the app's credentials to another origin.

Out of scope:
- anything that needs the attacker to already control the development machine or the debug build,
  including any process of the developer's own user (see the threat model in
  [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#threat-model));
- other users of the same machine, an adb server shared with others or reached over the network,
  and apps on the device that run code as the shell uid (Shizuku and similar);
- the content of the traffic the developer inspects;
- vulnerabilities in dependencies with no exploitation path through Hopi.
