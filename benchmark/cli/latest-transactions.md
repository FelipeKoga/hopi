# Reading the newest transactions

Use a HotSpot JDK 17 and Kotlin 2.2.21. Build `:hopi-cli:installDist` on
`88889606` and the candidate. Save each installation's lib directory separately.
From the candidate repository, set `base` and `candidate` to those directories
and run in Bash. The same probe and loopback adapter run against both builds.

```bash
probe=$(mktemp -d)
cp=$(printf '%s:' "$base"/*.jar)
kotlinc -jvm-target 17 -opt-in=dev.koga.hopi.api.HopiInternalApi \
  -Xfriend-paths="$base/hopi-cli.jar,$base/hopi-core-jvm-0.4.1.jar" -cp "${cp%:}" \
  -d "$probe" benchmark/cli/LatestTransactions.kt \
  hopi-cli/src/test/kotlin/dev/koga/hopi/cli/TestSupport.kt
for lib in "$base" "$candidate"; do
  java -XX:ActiveProcessorCount=2 -Xmx160m -cp "$probe:$lib/*" dev.koga.hopi.cli.LatestTransactionsKt
done
```

The probe compares exact CLI output and counts bytes from the real bridge, including
newlines and the end of each page, excluding hello. The request grows by 11 bytes
for `mark` or 12 for `list --limit 20 --json`. The warm in-process CLI uses a new
connection per sample. Medians cover seven runs after three warmups on macOS arm64,
Corretto 17.0.13. Allocation covers the calling thread. A build was running on the
host, so use the byte counts for comparison. Time varies even for empty histories.

| Retained | Command | Reply B before → after | CLI allocated B before → after | Median ms before → after |
| ---: | --- | ---: | ---: | ---: |
| 0 | list | 15 → 15 | 303,600 → 303,648 | 42.969 → 46.163 |
| 0 | mark | 15 → 15 | 303,464 → 303,512 | 31.298 → 51.495 |
| 1 | list | 190 → 190 | 308,792 → 308,840 | 41.597 → 38.655 |
| 1 | mark | 190 → 190 | 305,992 → 306,040 | 45.291 → 34.675 |
| 500 | list | 89,299 → 3,595 | 1,635,336 → 406,088 | 43.673 → 38.499 |
| 500 | mark | 89,299 → 194 | 1,584,016 → 306,088 | 39.654 → 40.948 |
| 10,001 | list | 1,808,001 → 3,639 | 26,044,624 → 406,168 | 85.992 → 55.189 |
| 10,001 | mark | 1,808,001 → 198 | 25,995,136 → 306,088 | 72.779 → 38.569 |
