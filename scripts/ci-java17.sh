#!/usr/bin/env bash
# The macOS runner includes JDK 17. Select it without contacting a distribution service.
set -euo pipefail

jdk=${JAVA_HOME_17_arm64:-${JAVA_HOME_17_X64:-}}
if [[ -z "$jdk" ]]; then
    jdk=$(/usr/libexec/java_home -F -v 17)
fi

# Check the selected toolchain before changing subsequent steps, including the signing build.
if [[ ! -x "$jdk/bin/java" || ! -x "$jdk/bin/javac" ]] ||
    ! "$jdk/bin/java" -version 2>&1 | grep -E 'version "17([."]|$)' ||
    ! "$jdk/bin/javac" -version | grep -E '^javac 17([.]|$)'; then
    echo "::error::This runner needs a preinstalled JDK 17." >&2
    exit 1
fi
printf 'JAVA_HOME=%s\n' "$jdk" >> "$GITHUB_ENV"
printf '%s\n' "$jdk/bin" >> "$GITHUB_PATH"
