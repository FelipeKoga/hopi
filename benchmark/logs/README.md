# Formatting app log summaries

Use a HotSpot JDK 17 and Kotlin 2.2.21. Build `:hopi-cli:installDist` on `88889606`
and the candidate. Set `base` and `candidate` to the two saved lib directories
and run from the candidate repository in Bash.

```bash
probe=$(mktemp -d)
cp=$(printf '%s:' "$base"/*.jar)
kotlinc -jvm-target 17 -cp "${cp%:}" -d "$probe" benchmark/logs/LogLineBench.kt
for lib in "$base" "$candidate"; do
  java -XX:ActiveProcessorCount=2 -Xmx128m -cp "$probe:$lib/*" dev.koga.hopi.core.logs.LogLineBenchKt
done
```

This isolates the formatter after masking and before platform logging. Median of
nine batches after five warmups, macOS arm64, Corretto 17.0.13. A build shared
the host. Short-message timings varied across runs. The JVM used both platform
budgets, with no device measurements.

| Message | Budget B | Allocated B/line before → after | Output B before → after | ns/line before → after |
| --- | ---: | ---: | ---: | ---: |
| retrying | 1,000 | 440 → 344 | 78 → 78 | 434 → 324 |
| retrying | 3,999 | 416 → 320 | 78 → 78 | 201 → 237 |
| 5,000 x | 1,000 | 37,936 → 2,256 | 1,000 → 1,000 | 49,109 → 11,293 |
| 5,000 x | 3,999 | 145,872 → 8,256 | 3,999 → 3,999 | 171,543 → 40,722 |
| 5,000 日 | 1,000 | 16,672 → 4,712 | 81 → 999 | 7,869 → 5,565 |
| 5,000 日 | 3,999 | 61,627 → 16,712 | 81 → 3,999 | 45,147 → 27,721 |
| 5,000 newlines | 1,000 | 17,584 → 2,256 | 999 → 999 | 18,407 → 17,607 |
| 5,000 newlines | 3,999 | 49,120 → 8,256 | 3,999 → 3,999 | 38,897 → 21,854 |

For 日 the previous line contained an empty message. The candidate keeps 306 or
1,306 characters of the already masked message within the same byte limits.
