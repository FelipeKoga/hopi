#!/usr/bin/env python3
"""Time fresh local processes against a running stage.py fixture, without an agent."""
import argparse
import csv
import json
from pathlib import Path
from statistics import median
import subprocess
import sys
from time import perf_counter_ns

from score import EXPECTED

METHODS = ("ktor", "list_get", "errors")

# Ktor BODY writes one block per response in this sequential fixture.
READ_LOG = r"""
import json, re, sys
with open(sys.argv[1], encoding="utf-8") as log:
    (status, method, url, body), = re.findall(
        r"^RESPONSE: ([45]\d\d) [^\n]*\nMETHOD: (\w+)\nFROM: (\S+)\n"
        r"BODY Content-Type: application/json\nBODY START\n([^\n]+)\nBODY END$",
        log.read(), re.M,
    )
print(json.dumps(dict(method=method, url=url, status=int(status), error=json.loads(body)["error"])))
"""


def run(*command):
    return subprocess.check_output(command, text=True, stderr=subprocess.DEVNULL, timeout=30)


def diagnose(method, folder, args):
    if method == "ktor":
        return json.loads(run(sys.executable, "-c", READ_LOG, folder / "app.log"))
    target = ("--bridge-file", folder / "bridge.json")
    if method == "list_get":
        summary = run(args.old, "list", "--brief", "--status", "4xx,5xx,failed", *target)
        tx, verb, status, url = summary.split()
        if not tx.isdecimal():
            raise ValueError("Invalid transaction ID")
        body = json.loads(run(args.old, "get", tx, "--body", "response", *target))
        return dict(method=verb, url=url, status=int(status), error=body["error"])
    return json.loads(run(args.new, "errors", "--fields", "method,url,status,error", *target))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", type=Path, required=True, help="Directory containing source1 to source4")
    parser.add_argument("--old", type=Path, required=True, help="Hopi 0.4.0 executable")
    parser.add_argument("--new", type=Path, required=True, help="Candidate Hopi executable")
    parser.add_argument("--repeats", type=int, default=5)
    args = parser.parse_args()
    if args.repeats < 1:
        parser.error("--repeats must be positive")

    writer = csv.writer(sys.stdout, lineterminator="\n")
    writer.writerow(["seed", "repeat", *(f"{name}_ms" for name in METHODS)])
    samples = {name: [] for name in METHODS}
    offset = 0
    for repeat in range(1, args.repeats + 1):
        for seed, (route, status, error) in enumerate(EXPECTED, 1):
            folder = args.stage / f"source{seed}"
            expected = dict(method="POST", url="https://warehouse.test/v2/" + route, status=int(status), error=error)
            for name in METHODS[offset:] + METHODS[:offset]:
                label = f"{name}, seed {seed}, repeat {repeat}"
                try:
                    start = perf_counter_ns()
                    answer = diagnose(name, folder, args)
                    elapsed = perf_counter_ns() - start
                except (OSError, subprocess.SubprocessError, ValueError, KeyError, TypeError):
                    raise SystemExit(f"Failed to read diagnosis for {label}") from None
                if answer != expected:
                    raise SystemExit(f"Incorrect diagnosis for {label}")
                samples[name].append(elapsed / 1_000_000)
            writer.writerow([seed, repeat, *(f"{samples[name][-1]:.3f}" for name in METHODS)])
            offset = (offset + 1) % len(METHODS)
    for name in METHODS:
        print(f"{name} median {median(samples[name]):.3f} ms", file=sys.stderr)


if __name__ == "__main__":
    main()
