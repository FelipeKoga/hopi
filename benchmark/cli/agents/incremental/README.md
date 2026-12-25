# Incremental tokens across five debugging tasks

In 40 fresh T3 Code sessions on 2026-12-25, Claude Opus 5.6 and Codex GPT-6.3
Astra each diagnosed ten cases with Hopi and the same ten with Ktor logs.
All 40 answers matched the [answer key](expected.json). Hopi used fewer tokens
after the first input in 18 of 20 pairs. The two exceptions were Codex
correlating an analytics event with a request.

## Tokens per diagnosis

We measured **incremental tokens** as the provider's session total minus the
first model call's input, including its cached portion. This counts all output
and every subsequent input, including repeated context and tool results. It
measures processing after the initial prompt. It does not isolate unique
evidence or predict the invoice.

Each row averages two variants per model and source. Percentages compare Hopi
with the matched log runs. The final row weights each task equally.

| Task | Claude log | Claude Hopi | Change | Codex log | Codex Hopi | Change |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Identify failures among 1,000 concurrent requests | 214,610.5 | 65,851 | −69.32% | 47,279 | 16,581.5 | −64.93% |
| Reconstruct payment retries and receipt | 166,098.5 | 59,430 | −64.22% | 49,738.5 | 24,776.5 | −50.19% |
| Find changed fields in two request bodies | 134,421.5 | 66,197.5 | −50.75% | 50,080.5 | 16,931 | −66.19% |
| Match a delivery event to an HTTP error | 65,825 | 65,623 | −0.31% | 32,847 | 32,927 | +0.24% |
| Explain a rejected order marked successful | 140,081 | 72,154 | −48.49% | 72,992 | 34,723 | −52.43% |
| **Mean** | **144,207.3** | **65,851.1** | **−54.34%** | **50,587.4** | **25,187.8** | **−50.21%** |

The largest differences came when agents used fewer terminal invocations.
For instance, in the first stock case Codex inspected the log, examined a
failure, then parsed all responses. With Hopi it ran one filtered command.
In both delivery cases the agents used the same number of calls on each side.
The [earlier single-failure experiment](../errors.md) also showed a small
difference when both sources took one terminal invocation.

## Full sessions, cache and time

| Measure | Claude log | Claude Hopi | Codex log | Codex Hopi |
| --- | ---: | ---: | ---: | ---: |
| Mean initial input | 53,122.8 | 52,418.2 | 16,103.2 | 16,109.2 |
| Mean total tokens | 197,330.1 | 118,269.3 | 66,690.6 | 41,297 |
| Mean total excluding cache reads | 36,477.3 | 34,131.5 | 11,630.1 | 10,574.3 |
| Mean terminal invocations | 2.1 | 1.0 | 2.9 | 1.5 |
| Mean model calls | 3.1 | 2.0 | 3.9 | 2.5 |
| Median session time | 9.74 s | 7.21 s | 13.61 s | 11.37 s |
| Mean estimated API cost | $0.3316 | $0.2941 | $0.1246 | $0.1057 |

Total tokens including the initial input fell **40.07% for Claude and 38.08%
for Codex**. Removing cache reads from both totals reduces the differences
to 6.43% and 9.08%. Cache hits varied. The estimated full-session costs fell
11.31% and 15.17%. These are list-price estimates for this workload.

- Claude costs come from the SDK's `total_cost_usd`, cross-checked against
  `modelUsage` with a list-price basis. For Codex we applied the
  [GPT-6.3 Astra Standard text rates](https://developers.openai.com/api/docs/models/gpt-6.3-astra)
  per million tokens on the test date. Input was $8, cached input $0.40 and output
  $40. No Codex cache writes were reported. Subscription charges can differ.
- [Session counters and answers](sessions.csv) follow the [provider accounting
  checks](../README.md#counting-and-accuracy). [Call inputs](calls.csv) sum to
  each session's input. Output includes provider-reported reasoning. We counted
  cache reads and writes once. Wall time covers T3 run start through completion,
  including model time. App startup and staging were outside the runs.

## Controls and sensitivity

Six scheduled controls ran `printf OK` in an empty directory, once per model
before, between and after the two variants. Each used two model calls. Median
totals were 118,069 tokens for Claude and 32,273 for Codex. We initially planned
to subtract these medians. Claude trial 9 started with 46,684 input tokens
and used only 99,522 total. A fixed subtraction would have produced a negative
estimate. We switched to each session's observed initial input for both models.

Trial 47 was an extra Claude control run after trial 10. Trials 48 and 49 repeated
the first Claude retry pair in reverse order. We kept these three checks outside
the main averages. Both repeats were correct. Both took two calls and the
incremental difference was only 550 tokens. Substituting them for trials 9 and 7
would change Claude's overall reduction from 54.34% to 51.24%.

## Scope

The [JVM fixture](../fixture/src/main/kotlin/Investigations.kt) runs Ktor 3.3.3
with a mock engine. A barrier requires all 1,000 stock requests to enter the
engine before it releases any response. The two variants contain 1,105 and
1,106 exchanges plus 64 events each. The checkout bug uses a stale quote
revision and emits a success event despite a 409. The task asks for evidence
of that failure in the trace. It does not involve finding a line of source code.

The control app has no Hopi dependency. It writes Ktor BODY logs and adds
equivalent synthetic event JSON. The other app uses Hopi 0.4.0 with analytics
enabled and the CLI built from `f599ddd8`. We raised retention to 1,500 entries
and 32 MiB for these runs. Before testing, we matched methods, URLs, statuses,
request and response bodies, and event names and parameters across both sources.

Every agent knew its source. The [prompts](prompts.json) supplied command syntax
for Hopi and the record layout for Ktor. The agents chose their own local filters
and number of calls. This measures a documented workflow, including writing a
log filter. An existing parser, a smaller tool context or a different task mix
could change the result. With two variants per task, the percentages describe
this sample only.

## Reproduce

1. Build the [two JVM apps](../fixture/README.md) with JDK 17 and the 0.4.0
   Maven ZIP. Build the CLI from source. Use Python 3.10+, Bash, jq and ripgrep.
2. From the repository root, start the fixture and keep the terminal open.

```sh
./gradlew :hopi-cli:installDist
python3 benchmark/cli/agents/incremental/prepare.py "$PWD/hopi-cli/build/install/hopi-cli/bin/hopi"
```

3. Follow the printed order. Use a fresh agent with medium effort and no parent
   conversation for each row. Replace `<dir>` in the prompt with the trial directory.
   For seed 2 replace every `P47` with `P62` and `cart_718` with `cart_263`.
   Sessions share a host and are restricted by instruction. Use synthetic data only.
   Press Enter to clean up. The 46 scheduled sessions suffice for a new comparison.
4. Run the scorer on the recorded data below, or pass a new CSV with the same
   columns and optional `--calls path/to/calls.csv`. Incorrect answers stay in the means.

```sh
python3 benchmark/cli/agents/incremental/score.py
```
