#!/usr/bin/env python3
"""Prepare isolated evidence directories. No model requests or credentials required."""
import argparse
import contextlib
import json
from pathlib import Path
import re
import select
import shlex
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
# The two models run in opposite orders within the same seed.
CASES = (
    ("codex", "log"), ("claude", "hopi"), ("codex", "hopi"), ("claude", "log"),
    ("claude", "log"), ("codex", "hopi"), ("claude", "hopi"), ("codex", "log"),
    ("codex", "hopi"), ("claude", "log"), ("codex", "log"), ("claude", "hopi"),
    ("claude", "hopi"), ("codex", "log"), ("claude", "log"), ("codex", "hopi"),
)


def app(name):
    return HERE / "fixture" / name / "build" / "install" / name / "bin" / name


@contextlib.contextmanager
def capture(seed, folder):
    proc = subprocess.Popen([app("capture"), str(seed), folder], stdout=subprocess.PIPE, text=True)
    try:
        ready, _, _ = select.select([proc.stdout], [], [], 30)
        if not ready or proc.stdout.readline().strip() != "READY":
            raise RuntimeError("No ready signal from capture")
        yield folder / "bridge.json"
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()
        proc.stdout.close()


def check_pair(log, hopi, bridge):
    def run(*args):
        return subprocess.check_output([hopi, *args, "--bridge-file", bridge], text=True, timeout=30)

    # Ktor BODY writes a block per response in this sequential, single-line JSON fixture.
    plain = re.findall(
        r"^RESPONSE: (\d{3}) [^\n]*\nMETHOD: (\w+)\nFROM: (\S+)\n"
        r"BODY Content-Type: application/json\nBODY START\n([^\n]+)\nBODY END$",
        log.read_text(), re.M,
    )
    records = [json.loads(line) for line in run("export", "--format", "ndjson").splitlines()]
    captured = [(str(r["code"]), r["method"], r["url"], r["response"]["body"]["text"]) for r in records]
    if len(plain) != 20 or plain != captured:
        raise ValueError("Expected 20 matching responses in order")
    tx, method, status, url = run("list", "--brief", "--status", "4xx,5xx,failed").split()
    body = run("get", tx, "--body", "response").strip()
    if [r for r in plain if int(r[0]) >= 400] != [(status, method, url, body)]:
        raise ValueError("Unmatched failure")
    print(f"{len(body.encode())} bytes, {method} {url} {status} {json.loads(body)['error']}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("cli", type=Path, help="Path to extracted hopi-cli/bin/hopi")
    args = parser.parse_args()
    cli = args.cli.resolve(strict=True)
    with tempfile.TemporaryDirectory(prefix="agent-http-") as tmp, contextlib.ExitStack() as stack:
        root = Path(tmp).resolve()
        for seed in range(1, 5):
            base = root / f"source{seed}"
            base.mkdir(mode=0o700)
            subprocess.run([app("plain"), str(seed), base], check=True, stdout=subprocess.DEVNULL, timeout=30)
            bridge = stack.enter_context(capture(seed, base))
            log = base / "app.log"
            check_pair(log, cli, bridge)
            for i in range(4 * seed - 4, 4 * seed):
                model, arm = CASES[i]
                folder = root / f"r{i+1:02}"
                folder.mkdir(mode=0o700)
                if arm == "log":
                    shutil.copyfile(log, folder / "app.log")
                else:
                    launcher = folder / "hopi"
                    launcher.write_text(f'#!/bin/sh\nexec {shlex.quote(str(cli))} "$@" --bridge-file {shlex.quote(str(bridge))}\n')
                    launcher.chmod(0o700)
                print(model, arm, folder, flush=True)
        input("Keep this process open during the trials. Press Enter to clean up.\n")


if __name__ == "__main__":
    main()
