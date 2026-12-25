#!/usr/bin/env python3
"""Validate a complete paired benchmark. Trials 47–49 are separate sensitivity checks."""
import argparse
import csv
from decimal import Decimal, InvalidOperation
import json
from pathlib import Path
from statistics import mean, median

from prepare import CASES, schedule

HERE = Path(__file__).resolve().parent
MODELS = {"claude": "claude-opus-5-6", "codex": "gpt-6.3-astra"}
SOURCES = ("log", "hopi")
COUNTERS = "commands calls initial_input input cache_read cache_write output total wall_ms".split()
COLUMNS = ["trial", "case", "seed", "model", "source", *COUNTERS, "claude_usd", "answer"]
PLANNED = list(schedule())
# Extra control after trial 10, then repeats of trials 9 and 7 after the planned sessions.
EXTRA = [PLANNED[i - 1] for i in (2, 9, 7)]


def unique_keys(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError("Duplicate JSON key")
    return obj


def matches(answer, expected):
    # Compare types as well as values, allowing differences in object key order.
    target = json.dumps(expected, sort_keys=True, allow_nan=False)
    try:
        value = json.loads(answer, object_pairs_hook=unique_keys)
        return json.dumps(value, sort_keys=True, allow_nan=False) == target
    except (ValueError, RecursionError):
        return False


def cost(row):
    if row["model"] == MODELS["claude"]:
        try:
            amount = Decimal(row["claude_usd"])
        except InvalidOperation:
            raise ValueError("Missing or invalid Claude SDK cost") from None
        if not amount.is_finite() or amount < 0:
            raise ValueError("Invalid Claude SDK cost")
        return amount
    # GPT-6.3 Astra Standard, per million text tokens, 2026-12-25. See README.
    if row["claude_usd"] or row["cache_write"] or row["input"] > 272_000:
        raise ValueError("Unexpected Codex counters for this pricing calculation")
    fresh = row["input"] - row["cache_read"]
    return (8 * fresh + Decimal("0.40") * row["cache_read"] + 40 * row["output"]) / 1_000_000


def read_rows(path):
    with path.open(newline="", encoding="utf-8") as f:
        reader = csv.DictReader(f)
        if reader.fieldnames != COLUMNS:
            raise ValueError("Expected CSV columns " + ",".join(COLUMNS))
        rows = list(reader)
    plan = PLANNED if len(rows) == len(PLANNED) else PLANNED + EXTRA
    if len(rows) != len(plan):
        raise ValueError("Expected all planned sessions, optionally followed by the three checks")
    expected = json.loads((HERE / "expected.json").read_text(encoding="utf-8"), object_pairs_hook=unique_keys)
    for trial, (row, (case, seed, model, source)) in enumerate(zip(rows, plan), 1):
        if None in row or None in row.values():
            raise ValueError(f"Wrong number of columns at trial {trial}")
        keys = ("trial", "case", "seed", "model", "source")
        if tuple(row[k] for k in keys) != (str(trial), case, str(seed), MODELS[model], source):
            raise ValueError(f"Unexpected session at trial {trial}")
        for key in COUNTERS:
            if not row[key].isascii() or not row[key].isdecimal():
                raise ValueError(f"Expected a nonnegative integer for {key} at trial {trial}")
            row[key] = int(row[key])
        if (not 0 < row["initial_input"] <= row["input"] or row["calls"] == 0
                or row["input"] + row["output"] != row["total"]
                or row["cache_read"] + row["cache_write"] > row["input"]):
            raise ValueError(f"Inconsistent counters at trial {trial}")
        row["correct"] = row["answer"] == "OK" if not seed else matches(row["answer"], expected[str(seed)][case])
        row["incremental"] = row["total"] - row["initial_input"]
        row["excluding_reads"] = row["total"] - row["cache_read"]
        row["usd"] = cost(row)
    return rows


def check_calls(rows, path):
    with path.open(newline="", encoding="utf-8") as f:
        calls = csv.DictReader(f)
        for row in rows:
            inputs = []
            for number in range(1, row["calls"] + 1):
                call = next(calls, {})
                if call.get("trial") != row["trial"] or call.get("call") != str(number):
                    raise ValueError(f"Unexpected model call at trial {row['trial']}")
                inputs.append(int(call["input"]))
            if min(inputs) < 0 or inputs[0] != row["initial_input"] or sum(inputs) != row["input"]:
                raise ValueError(f"Input mismatch at trial {row['trial']}")
        if next(calls, None) is not None:
            raise ValueError("Unexpected extra model call")


def compare(arms, key, stat=mean, label=None):
    a, b = [stat(r[key] for r in group) for group in arms]
    change = f"{b / a - 1:+.2%}" if a else "n/a"
    digits = 6 if key == "usd" else 1
    print(f"{label or key:<18} {a:>12,.{digits}f} {b:>12,.{digits}f} {change:>9}")


def report(rows):
    main = rows[:len(PLANNED)]
    extra = rows[len(PLANNED):]
    for model in MODELS.values():
        controls = [r for r in main if r["model"] == model and r["source"] == "control"]
        floor = median(r["total"] for r in controls)
        arms = [[r for r in main if r["model"] == model and r["source"] == s] for s in SOURCES]
        print(f"\n{model}   control median {floor:,}   matched diagnoses per arm {len(arms[0])}")
        print(f"{'Incremental':<18} {'log':>12} {'Hopi':>12} {'change':>9}")
        for case in CASES:
            compare([[r for r in group if r["case"] == case] for group in arms], "incremental", label=case)
        print("Means except median wall_ms. Incorrect answers stay in all measures.")
        print(f"{'Measure':<18} {'log':>12} {'Hopi':>12} {'change':>9}")
        for key in ("correct", "incremental", "total", "excluding_reads", "commands", "calls", "usd"):
            compare(arms, key)
        compare(arms, "wall_ms", median)
        # A negative residual indicates that a single fixed baseline is unreliable.
        below = [r["trial"] for group in arms for r in group if r["total"] < floor]
        print("Trials below the control median:", below)
        if extra and model == MODELS["claude"]:
            print("Sensitivity only, replacing the first retry pair with the repeat pair")
            alternate = [[r for r in group if r["trial"] not in ("7", "9")] + [repeat]
                         for group, repeat in zip(arms, [extra[2], extra[1]])]
            compare(alternate, "incremental")
    for label, group in (("Diagnoses", [r for r in main if r["seed"] != "0"]),
                         ("Controls", [r for r in main if r["seed"] == "0"]), ("Extra checks", extra)):
        if group:
            print(f"{label}: {sum(r['correct'] for r in group)}/{len(group)} correct")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path, nargs="?")
    parser.add_argument("--calls", type=Path, help="Per-call input counters for a custom CSV")
    try:
        args = parser.parse_args()
        rows = read_rows(args.csv or HERE / "sessions.csv")
        if args.calls or not args.csv:
            check_calls(rows, args.calls or HERE / "calls.csv")
        report(rows)
    except (OSError, csv.Error, ValueError, KeyError) as error:
        parser.error(str(error))
