# Diagnosing an HTTP failure with `hopi errors`

On 2026-12-25 we ran 52 new Claude Opus 5.6 and Codex GPT-6.3 Astra sessions
in T3 Code. The task was to identify one failed request among 20 and return
its method, URL, status and JSON error code. The app ran Hopi 0.4.0 or Ktor
Logging 3.3.3 on the JVM. Only the [CLI](../../../docs/GUIDE.md#http-failures)
changed on the Hopi side.

```sh
hopi errors --fields method,url,status,error
```

```json
{"method":"POST","url":"https://warehouse.test/v2/manifests/391","status":422,"error":"weight_mismatch"}
```

## When the agent knows which source to use

All 16 sessions returned the correct answer. Each used one terminal invocation
and two model calls. Both models used fewer total tokens with Hopi in all four
matched pairs and finished sooner in three of four. Each cell covers four sessions.

| Model | Mean tokens, Ktor | Mean tokens, Hopi | Change | Median session, Ktor | Median session, Hopi | Change |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Claude Opus 5.6 | 119,045.5 | 118,020.5 | −0.86% | 5.699 s | 5.057 s | −11.27% |
| Codex GPT-6.3 Astra | 33,454.5 | 33,005.75 | −1.34% | 6.601 s | 5.955 s | −9.79% |

This was an exploratory round. Each agent got a reference for its own source.
The Hopi prompt gave the command and the Ktor prompt described the log format.
An agent could use any local filter. Results include the work of writing that filter.

**Token counts include cache reads.** Cache hits varied. Excluding reads, the
mean for Claude went from 33,103 to 32,087 (−3.07%). For Codex it went from
6,747.5 to 14,268.75 (+111.47%). These sessions do not establish a billing
saving. Compare each model only to itself.

## Repeating the 0.4.0 experiment

We first repeated the [original 32 sessions](README.md) with fresh agents.
Both arms received the same prompt and had to discover the source. In the free
round the agent chose its approach. In the single-call round it had to filter
locally in one terminal invocation. Each cell covers four sessions, including
any incorrect answer.

| Round | Model | Mean tokens, Ktor | Mean tokens, Hopi | Change | Median session, Ktor | Median session, Hopi | Change |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Free | Claude | 118,786.75 | 118,304 | −0.41% | 5.537 s | 5.769 s | +4.19% |
| Free | Codex | 33,870.5 | 33,111 | −2.24% | 6.745 s | 7.723 s | +14.50% |
| Single call | Claude | 118,569 | 118,401 | −0.14% | 5.726 s | 6.128 s | +7.02% |
| Single call | Codex | 33,686 | 33,779.25 | +0.28% | 13.612 s | 13.458 s | −1.13% |

In the free round, the old CLI took two terminal invocations and three model
calls in every Hopi session. The new CLI took one invocation and two calls.
The full conversation and tool descriptions no longer had to be processed a
third time. Compared with the earlier **Hopi 0.4.0** sessions, Claude's mean
fell from 190,968 to 118,304 tokens (−38.05%) and Codex's from 54,174 to
33,111 (−38.88%). Median session times fell from 7.473 to 5.769 seconds
(−22.81%) and 10.148 to 7.723 seconds (−23.89%). The two CLI versions ran in
separate batches. The Ktor control also varied between batches.

**Accuracy was 31/32.** In trial 25, Codex wrote a filter looking for a nested
or dotted `response.error` key. The CLI returned `"error":"weight_mismatch"`
and the filter returned null. We made `error` the recommended selector and
kept `response.error` as an alias. Four fresh Codex sessions repeated the Hopi
single-call cases with the shorter selector and got 4/4. Those sessions are
reported separately. The original failure stays in the table.

## Local execution

We also timed the commands without agents, including fresh process startup,
local reads or bridge calls, and JSON extraction. For each approach
[`latency.py`](latency.py) rotated the order over four cases and five repetitions,
checked each answer and retained all 20 measurements. The app and log were
ready. The host ran macOS arm64, Corretto 17.0.13 and Python 3.15.0.

| Approach | Median elapsed time |
| --- | ---: |
| Python filtering a local Ktor BODY log | 24.3 ms |
| Hopi 0.4.0 `list --brief` then `get --body response` | 222.7 ms |
| Hopi `errors --fields method,url,status,error` | 127.1 ms |

The new command starts one JVM and uses one bridge connection. Reading a
prewritten log was still faster locally. The combined stdout of the two
0.4.0 commands was 15,639–15,643 bytes per failure. The new command printed
102–105 bytes. Output size describes only one part of a model session.

## Data and reproduction

- [Original 32 sessions](runs.csv) and [52 follow-up sessions](errors.csv).
  The original counters and answers are unchanged. Both files include T3
  elapsed time from run start to completion in `wall_ms`. Token accounting
  follows the [provider counter checks](README.md#counting-and-accuracy).
  `terminal_ms` sums Codex command durations or Claude Bash tool timestamps.
  Some Codex durations are zero. Use [local timings](latency.csv) for command
  comparisons. The [first measurement](latency-initial.csv) used the dotted selector.
- This is one synthetic, sequential task with four variants and a short code
  near the start of the response. The data excludes app setup and device discovery.
  Model latency and cache state vary. The sample is too small to predict
  savings for other tasks, hardware or providers.

Build the [fixture apps](fixture/README.md) with the 0.4.0 Maven ZIP. From
the repository root run the following and keep the staging terminal open.

```sh
./gradlew :hopi-cli:installDist
python3 benchmark/cli/agents/stage.py "$PWD/hopi-cli/build/install/hopi-cli/bin/hopi"
```

Use the [original prompts, models, medium effort and directory order](README.md#repeat-the-experiment).
Start a fresh agent for each trial. The prompts below describe the changes to
the originals, including the source hint.

1. Trials 1–32 (`free`, `single`) used CLI commit `1e96ebb1`. Replace
   `list --brief --status 4xx,5xx,failed e get ID --body response` in both
   prompts with `errors --fields method,url,status,response.error`.
2. Trials 33–36 (`recheck`) used CLI commit `1ef8e994`. Repeat the Codex
   single-call prompt for r03, r06, r09 and r16 with `method,url,status,error`.
3. Trials 37–52 (`known`) used the same updated CLI. Use the free prompt
   in r01–r16. Replace the entire sentence starting with “Há uma fonte”
   with the appropriate line below.

```text
A fonte é app.log (Ktor BODY com RESPONSE, METHOD, FROM e JSON após BODY START).
A fonte é ./hopi (CLI conectada com errors --fields method,url,status,error).
```

For the local comparison, set `STAGE` to the parent directory of r01 and
`OLD` to the extracted 0.4.0 executable. In another terminal run the following
from the repository root. Press Enter in the staging terminal when finished.

```sh
python3 benchmark/cli/agents/latency.py --stage "$STAGE" --old "$OLD" \
  --new "$PWD/hopi-cli/build/install/hopi-cli/bin/hopi" --repeats 5
python3 benchmark/cli/agents/score.py
python3 benchmark/cli/agents/score.py benchmark/cli/agents/errors.csv
```
