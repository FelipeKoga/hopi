#!/usr/bin/env bash
# Compare the trees the runner actually checks out. Output "external" only for
# a nonempty diff entirely outside the Gradle build and its consumers.
set -euo pipefail

base=${1:-}
head=${2:-HEAD}
if [[ -z "$base" || "$base" =~ ^0+$ ]]; then
    echo full
    exit 0
fi

# A rename out of a source directory must count as a source deletion. Let Git
# handle unusual filenames and the full diff, including pushes of several commits.
# benchmark/fixtures is compiled by three modules. New directories default to full.
if git diff --quiet --no-renames "$base" "$head" --; then
    echo full
elif [[ $? == 1 ]] && git diff --quiet --no-renames "$base" "$head" -- . \
    ':!AGENTS.md' ':!CHANGELOG.md' ':!README.md' ':!SECURITY.md' \
    ':!docs/' ':!skills/' ':!hopi-mac/' \
    ':!benchmark/accessibility/' ':!benchmark/android-capture/' ':!benchmark/bridge/' \
    ':!benchmark/cli/' ':!benchmark/device/' ':!benchmark/giant-body/' \
    ':!benchmark/mac-compare/' ':!benchmark/perf/' ':!benchmark/timeline-menu/' \
    ':!benchmark/urlsession/'; then
    echo external
else
    echo full
fi
