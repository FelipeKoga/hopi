#!/usr/bin/env python3
"""Score the complete two-round experiment from counters and final answers only."""
import csv
from pathlib import Path
from statistics import mean
import sys

from stage import CASES

MODELS = {"claude": "claude-opus-5-6", "codex": "gpt-6.3-astra"}
EXPECTED = (
    ("reservations/817", "409", "bin_conflict"),
    ("dispatches/642", "502", "relay_timeout"),
    ("manifests/391", "422", "weight_mismatch"),
    ("transfers/523", "504", "dock_timeout"),
)
ROUNDS = ("free", "single")


def read_rows(path):
    with path.open(newline="") as f:
        rows = list(csv.DictReader(f))
    if len(rows) != len(CASES) * len(ROUNDS):
        raise ValueError("Expected every session, including incorrect answers")
    for i, row in enumerate(rows):
        n, index = divmod(i, len(CASES))
        seed = index // 4 + 1
        model, source = CASES[index]
        expected = (str(i + 1), ROUNDS[n], str(seed), MODELS[model], source)
        if tuple(row[k] for k in ("trial", "protocol", "seed", "model", "source")) != expected:
            raise ValueError(f"Missing or unexpected session at trial {i + 1}")
        for key in ("input", "cache_read", "cache_write", "output", "total", "commands", "calls"):
            row[key] = int(row[key])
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


def report(rows):
    for protocol in ROUNDS:
        for model in MODELS.values():
            subset = [r for r in rows if r["protocol"] == protocol and r["model"] == model]
            log, hopi = [[r for r in subset if r["source"] == arm] for arm in ("log", "hopi")]
            print(protocol, model, "(Ktor log vs Hopi)")
            for key in ("correct", "commands", "calls", "total", "excluding_reads"):
                a, b = [mean(r[key] for r in group) for group in (log, hopi)]
                change = f" {b / a - 1:+.2%}" if key in ("total", "excluding_reads") else ""
                print(f"  {key:<17} {a:>11,.2f} {b:>11,.2f}{change}")
            wins = sum(b["total"] < a["total"] for a, b in zip(log, hopi))
            print(f"  Hopi used fewer tokens in {wins}/{len(log)} pairs")


if __name__ == "__main__":
    data = read_rows(Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).with_name("runs.csv"))
    report(data)
    print(f"{sum(r['correct'] for r in data)}/{len(data)} exact diagnoses")
