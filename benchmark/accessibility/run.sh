#!/bin/sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../../hopi-mac/Hopi"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

session=Model/AccessibilitySession.swift
if [ "$#" -gt 0 ]; then
    git show "$1:hopi-mac/Hopi/$session" > "$tmp/AccessibilitySession.swift"
    session="$tmp/AccessibilitySession.swift"
fi
swiftc -O -whole-module-optimization -swift-version 6 -default-isolation MainActor \
    Bridge/*.swift Audit/AuditWire.swift "$session" UI/Format.swift UI/JSONHighlight.swift \
    "$here/main.swift" -o "$tmp/bench"
"$tmp/bench"
