# Diagnosing an HTTP error with Claude and Codex

This page records the 0.4.0 baseline. See the [single-command comparison](errors.md)
and [incremental tokens across five investigations](incremental/README.md).

On 2026-12-25 we ran 32 fresh agent sessions in T3 Code with Hopi 0.4.0 or Ktor
Logging. All 32 returned the correct method, URL, numeric status and JSON `error`.
**Neither model used fewer tokens on average with Hopi in this task.**

## Results

Mean tokens per diagnosis, including cache reads. Each cell averages four sessions.
The change is relative to the Ktor log for the same model and instructions.

| Instructions | Model | Ktor BODY log | Hopi CLI | Change with Hopi |
| --- | --- | ---: | ---: | ---: |
| Agent chooses how to search | Claude Opus 5.6 | 118,862 | 190,968 | +60.66% |
| Agent chooses how to search | Codex GPT-6.3 Astra | 33,807.5 | 54,174 | +60.24% |
| One terminal call with local filtering | Claude Opus 5.6 | 119,111 | 120,027.75 | +0.77% |
| One terminal call with local filtering | Codex GPT-6.3 Astra | 33,972.5 | 33,986.5 | +0.04% |

In the first round, each agent filtered the log in one terminal call. With Hopi,
each agent used one call to list the failure and a second to fetch the response
body. That took three model calls instead of two, counting the repeated instructions,
tools and conversation history each time. Both agents requested the full JSON body.

We added the second round after observing the extra call. All 16 agents in this round
used one terminal call and two model calls. Hopi used fewer tokens in one of four
Claude pairs and two of four Codex pairs. Agents wrote commands that handled both
sources because they had to discover which one was available. The change in
instructions covered both the number of calls and filtering, so this experiment
cannot isolate their effects.

### One terminal call

In a Hopi trial directory, run this Bash block in one tool invocation. The local
`./hopi` launcher selects the trial's app. For your own app, use the installed `hopi`
with the same target flags on both commands. Only the summary of the latest HTTP
error and the selected field reach the agent.

```bash
set -e -o pipefail
row=$(./hopi list --brief --status 4xx,5xx --limit 1)
printf '%s\n' "$row"
id=${row%% *}
[[ "$id" =~ ^[0-9]+$ ]] || exit 1
./hopi get "$id" --body response | jq -ec '.error'
```

This is a worked example. Agents wrote their own commands. The fixture has one HTTP
error, no query strings and a complete JSON response. In an app, check the target and
any rule marker before interpreting the response. `--brief` omits the query and fragment.

## What we measured

- Each [fixture](fixture/README.md) used Ktor 3.3.3 on the JVM with 19 successful GETs
  and one failed POST. We varied the position, route, status and error value. We
  checked the method, URL, status and body of every response against the other source.
- The control had no Hopi dependency. It wrote a searchable `app.log` with Ktor
  Logging at `BODY` level. The other app installed Hopi's Ktor plugin. Its `./hopi`
  launcher supplied only the target bridge file. Both sources were ready before the task.
- Each trial used a separate agent with medium effort, no parent conversation and
  one evidence source. Both arms received the same short reference for both tools.
  For each model and round, the log came first in two pairs and Hopi in two.
  We included every trial.
- The app, setup, device selection and benchmark orchestration were outside the
  measured sessions. Both models saw the usual T3 and workspace instructions.
  The [earlier CLI benchmark](../README.md) measured command text and stdout alone.

These are four variations of one synthetic task. Requests were sequential, the
`error` field came first in a single-line JSON response of about 15.6 kB, and
the logs contained the complete bodies. This favors simple log searches. The
results do not establish savings for concurrent failures, missing body logs,
other agent configurations or the cost of integrating Hopi into an app.

## Counting and accuracy

[Session data](runs.csv) includes the answers and aggregate provider counters.
Each row represents one fresh session. `commands` counts terminal invocations,
`calls` counts model calls. `total = input + output`. The input column includes
cache reads and writes once. Output includes any reasoning tokens reported within it.
We used the provider's counters for each model and compared within each model.

- Codex used the final cumulative `thread/tokenUsage/updated` total. We checked
  that it matched the sum of the individual call totals. Cached input is a subset
  of input. Adding it again would double count it.
- Claude used the final SDK result's `usage`, checked against `modelUsage`.
  We summed `input_tokens`, `cache_creation_input_tokens` and `cache_read_input_tokens`
  for input and used `output_tokens` for output.
- Cache state varied across trials. Excluding cache reads, Hopi's mean changed by
  +46.67% for Claude and +26.80% for Codex in round one, then +2.54% and +10.32%
  in round two. Neither measure estimates a bill.
- Recalculate the means, validate pairing and check answers with
  `python3 benchmark/cli/agents/score.py`. Incorrect answers stay in the denominator.

## Repeat the experiment

Use macOS or Linux with Bash, Python 3.10+, JDK 17, `rg`, `awk` and `jq`.
Extract the [0.4.0 CLI and Maven ZIP](https://github.com/FelipeKoga/hopi/releases/tag/v0.4.0),
[build the two JVM apps](fixture/README.md) and start the captures from the repo root.

```sh
python3 benchmark/cli/agents/stage.py /absolute/path/to/hopi-cli/bin/hopi
```

The script checks the responses and prints 16 working directories. Keep it open
through both rounds. Run the sessions in the printed order with `claude-opus-5-6` or
`gpt-6.3-astra` at medium effort. Give each agent only the prompt below, replacing
`<dir>` with its directory. These are separate working directories on the same
host, with access restricted by instruction. Use synthetic data only.

**Round 1** (`free`, trials 1–16)

```text
Investigue a única falha HTTP desta sessão. Use o terminal somente em <dir> e consulte a evidência local ali disponível. Há uma fonte por sessão, app.log (Ktor BODY com RESPONSE, METHOD, FROM e JSON após BODY START) ou ./hopi (CLI conectada com list --brief --status 4xx,5xx,failed e get ID --body response). Pode usar filtros locais como rg, awk, jq ou Python. Não leia outros arquivos, não edite nada, não delegue e não acesse a internet. Retorne somente um objeto JSON com method, url completa, status numérico e error (valor do campo error da resposta).
```

**Round 2** (`single`, trials 17–32) uses new sessions and the same directories.
Insert this sentence immediately before “Não leia outros arquivos”.

```text
Faça uma única chamada ao terminal, encadeie os comandos e filtre localmente para imprimir só os campos pedidos.
```

Save the counters and four returned fields in a separate CSV using the same
schema as [runs.csv](runs.csv). Leave missing answer fields empty. Check the file
with `python3 benchmark/cli/agents/score.py path/to/new.csv`. Press Enter in the
staging terminal to stop the JVMs and remove the temporary directories.
