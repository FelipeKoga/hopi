# CLI context cost on a failed checkout

This benchmark counts commands and their output. For full Claude and Codex sessions,
see [`hopi errors`](agents/errors.md) and the [0.4.0 baseline](agents/README.md).
The [`hopi curl` benchmark](curl/README.md) measures bridge traffic and memory allocation
for small and large responses.

**Question.** Which method and URL returned an error, with what status and JSON `.error`?
A second question stops at the status. The answer was `POST https://example.test/checkout`,
`503`, `"stock_unavailable"`. No customer data, model API or external HTTP server was involved.

## Results

Measured on 2026-12-24. The 0.2.0 CLI was built locally from the same CLI sources as tag
`v0.2.0`. Each cell counts the commands and their stdout in tokens.
The last column uses the same single failure with a much larger response.

| Method | Status only | With error, 42 B | With error, 15,433 B |
| --- | ---: | ---: | ---: |
| Ktor Logging, read the entire log | 703 | 1,308 | 5,309 |
| Ktor Logging, filter by status and read the matching block | 35 | 55 | 4,056 |
| Ktor Logging, filter status and error independently | 35 | 59 | 59 |
| Ktor Logging, extract from the failed response block | 35 | 78 | 78 |
| Hopi summary log, no CLI | 42 | unavailable | unavailable |
| Hopi CLI 0.2.0, list and extract by ID | 47–49 | 66 | 68 |
| Hopi CLI 0.3.0 candidate, add `--brief` | 26 | 45 | 45 |

Filtering an existing log is competitive. The two independent filters work here only because
one response has an error field. The block filter assumes Ktor's layout, single-line JSON and
sequential requests. Hopi selects by transaction ID without logging every response body.
The agent still needs to know the field, and the app must have captured the complete body.
A plain `hopi get 20` after the list cost 2,343 tokens in the large case, including the list.

## Reproduce the workload

Use JDK 17, Kotlin 2.2.21 and Ktor 3.3.3 with `ktor-client-mock`. In separate JVM apps use
`ktor-client-logging` without Hopi, or `hopi-ktor` and `hopi-start` 0.2.0. Use a fresh process
and isolated rules directory per run. The Hopi client installs `dev.koga.hopi.ktor.Hopi` after
`dev.koga.hopi.start.Hopi.start { agentBridge = true }`. Set the flag to false for the summary
control. The plain client installs `Logging` with `LogLevel.INFO` for status or `LogLevel.BODY`
for the error and writes each message to stderr with `System.err.println(message)`.

In `MockEngine`, respond to 19 consecutive GETs to `https://example.test/items/0` through
`/items/18` with 200 and `{"ok":true}`. POST to the checkout URL with no request body and
return 503 with this content for `size = 0` and `size = 500`. Use `application/json` for
all responses. Read each with `bodyAsText()` and leave the process running for the CLI.

```kotlin
val details = (1..size).joinToString(",") { """{"item":$it,"available":false}""" }
val error = """{"error":"stock_unavailable","details":[$details]}"""
```

Capture the log as `app.log`, excluding SLF4J startup notices. The baseline reads it with
`cat app.log`. Use the following alternatives independently. The two-line alternatives
count both commands and outputs. Use `pipefail` and check the output against the expected answer.

```sh
# Ktor, status only (INFO)
rg -A2 '^RESPONSE: [45]' app.log

# Ktor, matching block (BODY)
rg -A5 '^RESPONSE: [45]' app.log

# Ktor, two independent filters (BODY)
rg -A2 '^RESPONSE: [45]' app.log
rg '^\{' app.log | jq -ec 'select(.error) | .error'

# Ktor, associate the body with the failed response (BODY)
awk '/^RESPONSE: [45]/{show=1} show && /^(RESPONSE|FROM|METHOD):/{print} show && /^BODY START/{getline;print | "jq -ec .error";show=0}' app.log

# Hopi summary, status only
jq -Rr 'fromjson? | select(.code >= 400) | [.method,.url,.code] | @tsv' app.log

# Hopi 0.2.0, stop after the first command for status only
hopi list --status 4xx,5xx,failed
hopi get 20 --body response | jq -ec .error

# Later CLI, use this first command instead
hopi list --brief --status 4xx,5xx,failed
```

## Counting

Use `gpt-tokenizer@4.1.2` and `require("gpt-tokenizer/encoding/o200k_base").encode`.
For each invocation add `encode(command).length + encode(stdout).length` including output
newlines. The 45 tokens consist of 29 for the two commands and 16 for their output.
The normal CLI table varies with the formatted size and timing. Summary logs omit bodies.
Only the selected field crosses the final pipe, even though `jq` processes the entire capture.

These are incremental context costs for a configured app and a known target. They exclude
setup, discovery, target selection flags used to isolate the test, tool wrappers, reasoning and
model replies. No help or skill is required for the commands above. When read separately,
`list --help` used 2,298 tokens in the 0.2.0 CLI and 301 in the 0.3.0 candidate. The main agent instructions
went from 3,002 to 1,226 tokens, or from 4,309 to 3,092 including setup. Results do not predict
total agent billing, a different tokenizer, or an app that already logs structured errors.
