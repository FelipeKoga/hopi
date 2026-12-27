#!/usr/bin/env bash
# Run from any checkout. Create isolated Git trees, including a rename out of src.
set -euo pipefail
scope=$(cd "$(dirname "$0")" && pwd)/ci-scope.sh
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
cd "$scratch"
git init -q
mkdir -p docs hopi-core/src hopi-mac benchmark/fixtures benchmark/cli
echo code > hopi-core/src/file.kt
git add .
base=$(git write-tree)

expect() {
    git add -A
    local tree result
    tree=$(git write-tree)
    result=$(bash "$scope" "$2" "$tree")
    if [[ "$result" != "$1" ]]; then
        echo "Expected $1 for $3, got $result" >&2
        exit 1
    fi
    echo "PASS $3"
}

expect full "$base" "empty diff"
touch README.md docs/guide.md hopi-mac/App.swift benchmark/cli/run.sh
expect external "$base" "documentation, viewer and standalone benchmarks"
expect full "" "unknown base"
expect full 0000000000000000000000000000000000000000 "new branch"
mv hopi-core/src/file.kt docs/file.kt
expect full "$base" "source renamed to documentation"
mv docs/file.kt hopi-core/src/file.kt
touch benchmark/fixtures/Shared.kt
expect full "$base" "shared benchmark fixture"
rm benchmark/fixtures/Shared.kt
touch $'hopi-core/src/line\nbreak.kt'
expect full "$base" "mixed diff with newline in source path"
rm $'hopi-core/src/line\nbreak.kt'
touch build.gradle.kts
expect full "$base" "build script"
