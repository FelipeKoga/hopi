#!/bin/bash
# Use the viewer's actual wire types and the nested result decoder, without launching the app.
set -euo pipefail
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
{
    echo 'import Foundation'
    for type in WireType TransactionState WireBody Exchange Detail WireError; do
        sed -n "/^nonisolated .* $type:/,/^}/p" hopi-mac/Hopi/Bridge/Wire.swift
    done
    echo 'enum Session {'
    sed -n '/^    nonisolated enum Fetched:/,/^    }$/p' hopi-mac/Hopi/Model/Session.swift
    echo '}'
    cat benchmark/mac-detail/DetailProbe.swift
} > "$tmp/main.swift"
swiftc -O -swift-version 6 "$tmp/main.swift" -o "$tmp/decoder"
"$tmp/decoder"
