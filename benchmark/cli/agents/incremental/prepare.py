#!/usr/bin/env python3
"""Generate paired synthetic sessions, check capture parity, and expose only the selected source."""
import argparse
import contextlib
import json
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
import tempfile

CASES = ("burst", "retry", "diff", "analytics", "root")
MODELS = ("codex", "claude")


def schedule():
    for seed in (1, 2):
        for model in MODELS[::1 if seed == 1 else -1]:
            yield "control", 0, model, "control"
        for i, case in enumerate(CASES):
            models = MODELS if i % 2 == 0 else MODELS[::-1]
            sources = ("log", "hopi", "hopi", "log") if seed == 1 else ("hopi", "log", "log", "hopi")
            for model, source in zip(models * 2, sources):
                yield case, seed, model, source
    for model in MODELS:
        yield "control", 0, model, "control"


def check(log, cli, bridge, seed):
    def rows(*args):
        result = subprocess.run([cli, *args, "--bridge-file", bridge], text=True, timeout=60,
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True)
        if result.stderr:
            raise ValueError("CLI emitted a warning")
        return [json.loads(line) for line in result.stdout.splitlines()]

    text = log.read_text()
    requests = re.findall(r"^REQUEST: (\S+)\nMETHOD: (\w+)\nBODY Content-Type: [^\n]+\n"
                          r"BODY START\n([^\n]*)\nBODY END$", text, re.M)
    responses = re.findall(r"^RESPONSE: (\d{3}) [^\n]*\nMETHOD: (\w+)\nFROM: (\S+)\n"
                           r"BODY Content-Type: application/json\nBODY START\n([^\n]+)\nBODY END$", text, re.M)
    transactions = rows("export", "--format", "ndjson", "--limit", "1500")
    n = 1104 + seed
    if not (n == len(requests) == len(responses) == len(transactions) == len({r["url"] for r in transactions})):
        raise ValueError("Record count mismatch")
    if any(t["state"] != "complete" or t.get("rule") for t in transactions):
        raise ValueError("Incomplete or ruled exchange")
    if sum("/stock/" in t["url"] for t in transactions) != 1000:
        raise ValueError("Missing stock traffic")

    def body(message):
        data = message["body"]
        if data is None:
            return ""
        if data["truncated"] or data.get("skippedReason"):
            raise ValueError("Body incomplete")
        return data["text"]

    if sorted(requests) != sorted((t["url"], t["method"], body(t["request"])) for t in transactions):
        raise ValueError("Request mismatch")
    if sorted(responses) != sorted((str(t["code"]), t["method"], t["url"], body(t["response"])) for t in transactions):
        raise ValueError("Response mismatch")
    events = [json.loads(s) for s in re.findall(r"^EVENT (.+)$", text, re.M)]
    observed = rows("events", "--limit", "100", "--json")
    if len(events) != 64 or events != [dict(name=r["name"], params=r["params"]) for r in observed]:
        raise ValueError("Analytics mismatch")
    print(f"Seed {seed}: {n} matched exchanges and 64 matched events", flush=True)


def main():
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
    from stage import app, capture

    parser = argparse.ArgumentParser()
    parser.add_argument("cli", type=Path)
    parser.add_argument("--parent", type=Path, help="Parent for the temporary trial directories")
    args = parser.parse_args()
    cli = args.cli.resolve(strict=True)
    with tempfile.TemporaryDirectory(dir=args.parent, prefix="paired-") as tmp, contextlib.ExitStack() as stack:
        root = Path(tmp).resolve()
        (root / "r00").mkdir()
        for seed in (1, 2):
            folder = root / f"source{seed}"
            folder.mkdir()
            batch = f"batch{seed}"
            subprocess.run([app("plain"), batch, folder], timeout=90, stdout=subprocess.DEVNULL, check=True)
            bridge = stack.enter_context(capture(batch, folder))
            check(folder / "app.log", cli, bridge, seed)
        for trial, (case, seed, model, source) in enumerate(schedule(), 1):
            folder = root / ("r00" if source == "control" else f"r{trial:02}")
            base = root / f"source{seed}"
            if source != "control":
                folder.mkdir()
            if source == "log":
                shutil.copyfile(base / "app.log", folder / "app.log")
            if source == "hopi":
                launcher = folder / "hopi"
                path = shlex.quote(str(base / "bridge.json"))
                launcher.write_text(f'#!/bin/sh\nexec {shlex.quote(str(cli))} "$@" --bridge-file {path}\n')
                launcher.chmod(0o700)
            print(trial, case, model, source, folder, flush=True)
        input("Press Enter to stop both capture JVMs and remove the trial directories.\n")


if __name__ == "__main__":
    main()
