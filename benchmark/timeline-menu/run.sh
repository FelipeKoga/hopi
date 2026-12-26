#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT

for mode in BASELINE CANDIDATE; do
    swiftc -O "$@" -D "$mode" hopi-mac/Hopi/Bridge/Wire.swift hopi-mac/Hopi/UI/{Format,JSONHighlight}.swift \
        hopi-mac/Hopi/Model/Timeline.swift benchmark/timeline-menu/main.swift -o "$out/$mode"
done

for run in 1 2 3; do
    for mode in BASELINE CANDIDATE; do
        echo "$mode run $run"
        SWIFT_DETERMINISTIC_HASHING=1 "$out/$mode"
    done
done
