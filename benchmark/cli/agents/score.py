#!/usr/bin/env python3
"""Score the original experiment or its extension with a Codex recheck and a known-source round."""
import csv
from pathlib import Path
from statistics import mean, median
import sys

from stage import CASES

MODELS = {"claude": "claude-opus-5-6", "codex": "gpt-6.3-astra"}
EXPECTED = (
    ("reservations/817", "409", "bin_conflict"),
    ("dispatches/642", "502", "relay_timeout"),
    ("manifests/391", "422", "weight_mismatch"),
    ("transfers/523", "504", "dock_timeout"),
)
COUNTERS = ("input", "cache_read", "cache_write", "output", "total", "commands", "calls")
TIMINGS = ("wall_ms", "terminal_ms")


def paired(protocol):
    return [(protocol, i // 4 + 1, model, source) for i, (model, source) in enumerate(CASES)]


ORIGINAL = paired("free") + paired("single")
RECHECK = [("recheck", seed, "codex", "hopi") for seed in range(1, len(EXPECTED) + 1)]
EXTENDED = ORIGINAL + RECHECK + paired("known")


def read_rows(path):
    with path.open(newline="") as f:
        rows = list(csv.DictReader(f))
    schedule = ORIGINAL if len(rows) == len(ORIGINAL) else EXTENDED
    if len(rows) != len(schedule):
        raise ValueError("Expected every session, including incorrect answers")
    timings = tuple(key for key in TIMINGS if key in rows[0])
    if timings and timings != TIMINGS:
        raise ValueError("Provide both wall_ms and terminal_ms or neither")
    for i, row in enumerate(rows):
        protocol, seed, model, source = schedule[i]
        expected = (str(i + 1), protocol, str(seed), MODELS[model], source)
        if tuple(row[k] for k in ("trial", "protocol", "seed", "model", "source")) != expected:
            raise ValueError(f"Missing or unexpected session at trial {i + 1}")
        for key in COUNTERS + timings:
            try:
                row[key] = int(row[key])
            except (TypeError, ValueError):
                raise ValueError(f"Expected integer {key} at trial {i + 1}") from None
            if row[key] < 0:
                raise ValueError(f"Negative {key} at trial {i + 1}")
        if (row["input"] + row["output"] != row["total"]
                or row["cache_read"] + row["cache_write"] > row["input"]
                or row["calls"] == 0 or row["total"] == 0):
            raise ValueError(f"Inconsistent counters at trial {i + 1}")
        route, status, error = EXPECTED[seed - 1]
        answer = ("POST", "https://warehouse.test/v2/" + route, status, error)
        row["correct"] = tuple(row[k] for k in ("method", "url", "status", "error")) == answer
        row["excluding_reads"] = row["total"] - row["cache_read"]
    return rows


def change(log, hopi):
    return f" {hopi / log - 1:+.2%}" if log else " n/a"


def accuracy(rows):
    return f"{sum(r['correct'] for r in rows)}/{len(rows)} exact diagnoses"


def report(rows):
    for protocol in ("free", "single", "known"):
        batch = [r for r in rows if r["protocol"] == protocol]
        if not batch:
            continue
        for model in MODELS.values():
            subset = [r for r in batch if r["model"] == model]
            log, hopi = [[r for r in subset if r["source"] == arm] for arm in ("log", "hopi")]
            print(protocol, model, "(Ktor log vs Hopi)")
            for key in ("correct", "commands", "calls", "total", "excluding_reads"):
                a, b = [mean(r[key] for r in group) for group in (log, hopi)]
                delta = change(a, b) if key in ("total", "excluding_reads") else ""
                print(f"  {key:<17} {a:>11,.2f} {b:>11,.2f}{delta}")
            wins = sum(b["total"] < a["total"] for a, b in zip(log, hopi))
            print(f"  Hopi used fewer tokens in {wins}/{len(log)} pairs")
            for key in TIMINGS:
                if key not in rows[0]:
                    continue
                for label, stat in (("mean", mean), ("median", median)):
                    a, b = [stat(r[key] for r in group) for group in (log, hopi)]
                    print(f"  {label + ' ' + key:<18} {a:>10,.2f} {b:>11,.2f}{change(a, b)}")
                wins = sum(b[key] < a[key] for a, b in zip(log, hopi))
                print(f"  Hopi had lower {key} in {wins}/{len(log)} pairs")
    if len(rows) == len(EXTENDED):
        print("free + single", accuracy(rows[:len(ORIGINAL)]))
        print("recheck", MODELS["codex"], "(Hopi)", accuracy([r for r in rows if r["protocol"] == "recheck"]))
        print("known", accuracy([r for r in rows if r["protocol"] == "known"]))


if __name__ == "__main__":
    data = read_rows(Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).with_name("runs.csv"))
    report(data)
    print(accuracy(data))
