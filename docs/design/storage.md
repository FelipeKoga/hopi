# Design: storage inspector

Status: proposed, waiting for the owner's approval. Nothing is built.

## What it is

A read-only look at what the app keeps on the device: its preferences and its SQLite databases. It
answers "did the app save it, and with what value" without `adb`, a simulator path or a file export.

- Debug builds only, off by default. Hopi changes no stored value.
- On demand: nothing is read until someone asks, and nothing is watched.
- Surfaces: the log line, the bridge and `hopi storage`, the macOS viewer. No in-app screen.

## What it reads

| Store | Android | iOS | How it is read |
| --- | --- | --- | --- |
| Platform preferences | `SharedPreferences` | `NSUserDefaults` | the platform API, so a value not yet written to disk is seen |
| DataStore Preferences | `*.preferences_pb` | `*.preferences_pb` | the file, parsed by Hopi (a small protobuf map) |
| SQLite (Room, SQLDelight and any other) | `databases/`, `files/`, `no_backup/` | the app's container | a copy of the files, see [Reading a database](#reading-a-database) |

- **`SharedPreferences`**: every file in `shared_prefs/`. Reading one the app has not opened loads it
  into the process, where the platform keeps it. That memory is the only trace a read leaves.
- **`NSUserDefaults`**: the app's own domain and the suites with a file in `Library/Preferences`, not
  the system's global domain.
- **DataStore** replaces its file by a rename, so a read sees the old or the new file, never half.
- **SQLite files** are found by name (`.db`, `.db3`, `.sqlite`, `.sqlite3`), by a `-wal` or `-journal`
  file beside them, and on Android by being in `databases/`. The search stops at 5,000 files or depth 8
  and says so. Hopi never opens a candidate to look at its header; a file that is not a database says
  so when it is read.

## Reading a database

**Hopi never opens the app's database files in the app's process, not even to read them.** Closing
any descriptor of a file drops all the POSIX locks the process holds on it, SQLite's among them, and
two copies of SQLite in one process (Room's bundled driver or SQLCipher next to the system's) do not
see each other's locks. Both can corrupt the database
([How To Corrupt An SQLite Database File](https://www.sqlite.org/howtocorrupt.html), 2.2 and 2.3).

Instead, Hopi copies the files without opening them, and opens the copy with the system's SQLite:

1. Note the inode, size and modification time (`stat`) of the database, `-wal` and `-journal`.
2. Copy `-wal` and `-journal`, then the database. iOS: `clonefile`, a copy-on-write clone by path.
   Android: the system's `cp` in a child process.
3. `stat` again. If anything moved, delete the copy and try again, three times with a pause.
   After that the answer is `LIMIT`, "the database is being written".
4. Open the copy. SQLite replays its WAL or its journal there.

- The copy lives in the app's cache directory. One is kept at most: it serves the next reads while
  the original's `stat` is unchanged, and is deleted 60 s after the last read by a one-shot timer. A
  copy left by a crash is deleted by the next read.
- A database over 256 MiB (with its WAL) is refused on Android with its size. On iOS a clone copies
  no data, so the bound is not applied.

### The spike behind this

Run on the development Mac (APFS, Python's SQLite) on 2026-12-12. It shows the method, not Android's
or iOS's behaviour; stage 2 repeats it there.

- A process held a lock on a file. After `clonefile`, `stat` and a child `cp` the lock was held; after
  an open and close in the same process it was lost.
- A second process rewrote 400 rows per transaction while 1,800 copies were taken (WAL and rollback
  journal, `clonefile` and `cp`, a pause of 0, 30 or 200 ms between transactions). Of the 1,110 copies whose
  `stat` had not changed, none was corrupt or mixed two transactions. Of the 690 whose `stat` had,
  15 were: the check in step 3 is needed.
- With no pause between transactions almost no copy was stable (2 of 600), so a database written
  without a break answers `LIMIT`.

## Redaction

Credentials are redacted in the app, before anything leaves the runtime, so no surface has them.
Personal data is shown on the bridge, the CLI and the viewer, as in the analytics debugger.

- **By name.** A preference key or a column whose name contains a credential's words. The words are
  `Redactor.DEFAULT_BODY_FIELDS`, the configured `redactedQueryParameters`, and `api_secret`, `jwt`,
  `bearer`, `credential`, `credentials`, `passphrase` and `passcode`; `pin` counts only as the whole
  name. This is wider than the HTTP rule, which matches whole names: stored names carry prefixes.

  | Redacted | Shown |
  | --- | --- |
  | `access_token`, `userAccessToken`, `KEY_AUTH_TOKEN`, `fcm.token` | `session_count`, `user_id` |
  | `pin`, `lastOtp`, `token_count` (a false positive, accepted) | `pin_to_top`, `tokenizer` |

  Names split at `_`, `-`, `.`, `:`, `/`, spaces and case changes; the words must follow each other.
- **By value (new in Hopi).** A string that contains a JWT (three base64url parts, the first starting
  `eyJ`) or `Bearer ` and a token is redacted whole, whatever its name.
- **JSON in a string** goes through `Redactor.body`, and a URL through `Redactor.url`.
- **No way around it.** Filtering or ordering by a redacted column is refused. A row that matched only
  through a value redacted by its content is left out. Views are not listed, since a view can rename a
  column. There is no free SQL, for the same reason.
- **Encrypted stores.** `EncryptedSharedPreferences` shows as `encrypted`, with its number of entries.
  SQLCipher files answer "encrypted, or not a SQLite database". The iOS Keychain is never read.
- `unsafeDisableRedaction()` applies here too.
- Not caught: a secret under an innocent name with no known shape. Binary values never show content.

## Output

### Bridge

`hello` gains `"storage":true`; absent reads as false. The commands are accepted only after `hello`.
`protocol` stays 1.

| Command | Answer |
| --- | --- |
| `storage.list` | the stores: `id`, `kind` (`prefs`, `datastore`, `sqlite`), name, size, `encrypted` |
| `storage.read` `store` | one line per entry of a preferences store: key, type, value |
| `storage.tables` `store` | the tables: name, number of rows, columns (name, type, primary key, `redacted`) |
| `storage.rows` `store`, `table`, `column`, `op`, `value`, `order`, `desc`, `limit`, `offset` | rows, then an end line with `more` and `version` |

- `store` is an `id` from `storage.list`, never a path. Table and column names are checked against
  the schema and the filter's value is bound, so nothing a client sends becomes SQL.
- `op`: `=`, `!=`, `<`, `<=`, `>`, `>=`, `contains`, `null`, `notnull`. One condition in V1.
- `version` names the state that was read. If it changes between two pages, the CLI and the viewer
  start again from the first page.
- Bounds: 50 rows by default and 500 at most per page, 4,096 characters per value (marked `cut`),
  1 MiB per answer, 5,000 entries per preferences store, 5 s per query. A BLOB is its size only.

### CLI

```text
hopi storage                         [--app <id>] [--json]
hopi storage read   <store>          [--app <id>] [--json]
hopi storage tables <store>          [--app <id>] [--json]
hopi storage rows   <store> <table>  [--where "status = paid"] [--order col] [--desc] [--limit N] [--offset N] [--json]
```

`--where` is one condition of the form above, not SQL. `--json` is NDJSON in a stable order, so two
reads can be compared with `diff`. Exit 4 when the app has no storage runtime, 3 for an unknown store
or table.

### Log line

One line per read with the store, the table and the counts. Never a key, a column or a value. Android
tag `HopiStorage`, iOS category `storage`.

```json
{"hopi":1,"storage":"rows","store":"app.db","table":"orders","rows":50}
```

### Viewer

A **Storage** view (⌘6): the stores on the left; on the right the entries, or the table with its
columns, a filter, the order and the pages. A Refresh button reads again and marks what is new,
changed or gone since the read before, for preferences and for tables that fit one page (500 rows).
A larger table says it is not compared. A value redacted in both reads says nothing about a change.

## Modules and wiring

It follows `hopi-a11y`: on demand, a hook in core, no API for the app.

| Piece | Where |
| --- | --- |
| `StorageController`, `StorageHook`, the commands, name and value redaction | `hopi-core`, package `core.storage` |
| The readers, the copy, the tool entry `StorageEntry` | `hopi-storage` (Android, iosArm64, iosSimulatorArm64), package `dev.koga.hopi.storage.internal` |
| SQLite on iOS | a cinterop of the SDK's `sqlite3.h`, linked to the system's `libsqlite3` (Kotlin/Native 2.2.21 has no binding of its own) |
| Switch | `gradle-plugin`, `hopi { storage { enabled = true } }`, with `debugImplementation` of `hopi-storage` |
| iOS start | `hopi-start`, `HopiStartConfig.storage`, false by default |
| `hopi storage` | `hopi-cli`, client in `hopi-connect` |
| Storage view | `hopi-mac` |

Declaring the module is not enough, unlike the accessibility audit: the data is the user's, so the
switch is explicit, as for analytics and logs. Reads run on a thread of their own, never the main one.

**Release.** `hopi-storage` joins the release guard's list of runtimes. `verifyReleaseHasNoRuntime`
forbids `dev/koga/hopi/storage/internal/`, and `verifyIosReleaseExcludesCapture` its Kotlin symbols.

## Cost

| Measure | Target |
| --- | --- |
| Off, or not declared | no class loaded, no thread |
| On, nobody asking | 0 wakes in 60 s |
| `storage.read`, 100 entries | median ≤ 50 ms |
| First page of a 10 MiB database, copy included | median ≤ 500 ms |
| Next page, same copy | median ≤ 50 ms |
| Main thread | no work |

Measured on the sample before it ships, on the API 35 emulator and the iOS simulator.

## Acceptance

1. `hopi storage` lists the sample's preferences, DataStore and database on Android and iOS.
2. `hopi storage read` shows a value the app wrote with `apply()` immediately before.
3. A row in the WAL that is not yet in the main file is shown, and a row of an open transaction is not.
4. While the sample writes in a loop, 200 reads leave the app's own database passing `integrity_check`
   and its writer without an error, in WAL and in rollback mode, with the system's SQLite and with a
   bundled one.
5. Every read in 4 shows one transaction's state or answers `LIMIT`; none shows a mix.
6. No test credential (by name, JWT, `Bearer`, in JSON) appears in the log, the raw bridge bytes, the
   CLI or the viewer. Filter and order by a redacted column are refused.
7. The app's files have the same hash before and after a read of a store nobody is writing.
8. The viewer marks an added, a changed and a removed entry after Refresh.
9. An app without the module answers `UNSUPPORTED`, and the CLI exits 4.
10. Release builds contain nothing of `hopi-storage`, with the positive control finding it in debug.
11. The [cost](#cost) targets are measured and reported, met or not.

**How it is proven.** The sample gains a storage lab: preferences, a DataStore, a database with a
`token` column, and a writer loop, started by a launch argument. The CLI drives it on the emulator
and the simulator; `viewer-ax` drives the viewer. Unit tests cover the redaction rules, the DataStore
parser (against files DataStore wrote) and the bridge commands.

## Stages

Each one is usable and proven by itself.

1. **Preferences and DataStore**: module, switch, bridge, CLI, log line, release checks, the viewer's
   entries with Refresh.
2. **SQLite**: the copy, the iOS cinterop, tables and rows on every surface. It starts with criteria 4
   and 5, with a throwaway reader in the sample; if the copy fails there, this design comes back to
   the owner.

## Out of scope in V1

- Changing or deleting a value (V2, if wanted), free SQL, live watching, a file browser.
- DataStore Proto (Hopi does not have the app's schema), the Keychain, decrypting anything.
- JVM apps, iOS App Group containers, views, Core Data's object model (its SQLite file is listed).

## Limits

- The system's SQLite opens the copy: a schema that needs a newer SQLite than the device's (`STRICT`
  tables on an older Android) fails with SQLite's message.
- An Android app with several processes: preferences are the main process's view.
- A file that iOS protects while the phone is locked cannot be read then.
- A physical iPhone and Android phone are the owner's to run, as for the other tools.

## Assumptions, for the owner to veto

The first five are the recommendations made before this document; the owner said to go ahead and did
not answer them one by one.

1. Preferences first, then SQLite; JVM, Proto and the file browser stay out.
2. Read only.
3. Credentials redacted by name and by shape; personal data visible.
4. Tables with one condition, order and pages; no free SQL.
5. Two reads compared on Refresh, no watching.
6. An explicit `enabled = true`, beyond declaring the module.
7. Names over-redact (`token_count`) rather than miss a secret.
8. The log line carries no keys.

## Shared files

`settings.gradle.kts`, the root `build.gradle.kts`, `gradle/libs.versions.toml` (DataStore and a
bundled SQLite for the sample only, in versions built by Kotlin 2.2), `BridgeCommand.kt`,
`BridgeSession.kt`, `HopiStartConfig.kt`, `Tools.ios.kt` and the `hopi-start` ABI dump, the Gradle
plugin (`HopiModules`, `HopiExtension`, `HopiAndroid`, `HopiKmp`, `GenerateHopiConfig`,
`GenerateHopiSetup`, `HopiReleaseGuard` and their tests), the CLI's `Main.kt`, the viewer's
`Wire.swift`, the sample's build files, `docs/ARCHITECTURE.md`, `docs/GUIDE.md`, `docs/ROADMAP.md`,
`README.md`, `CHANGELOG.md`, `skills/hopi/SKILL.md`. `hopi-api` is not touched.
