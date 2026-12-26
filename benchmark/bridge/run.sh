#!/usr/bin/env bash
# Compile the probe once, then run each JVM profile against the same CLI distribution.
set -euo pipefail
dir=$(cd "$(dirname "$0")" && pwd)
if (( $# > 1 )); then
    echo "Usage: $0 [classpath] (quote the lib/* wildcard)" >&2
    exit 2
fi
classpath=${1:-${HOPI_CLI_LIB:-"$dir/../../hopi-cli/build/install/hopi-cli/lib"}}
if [[ -d "$classpath" ]]; then classpath+="/*"; fi

# The Kotlin compiler needs individual JAR paths even when Java accepts lib/*.
IFS=: read -r -a entries <<< "$classpath"
paths=()
for entry in "${entries[@]}"; do
    if [[ "$entry" == *'/*' ]]; then
        jars=("${entry%/*}"/*.jar)
        [[ -f "${jars[0]}" ]] || { echo "No distribution JARs in $entry" >&2; exit 1; }
        paths+=("${jars[@]}")
    else
        [[ -e "$entry" ]] || { echo "Missing classpath entry: $entry" >&2; exit 1; }
        paths+=("$entry")
    fi
done
runtime=$(IFS=:; printf '%s' "${paths[*]}")

cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
cached_jar() {
    local jars=("$cache/$1/$2/$3"/*/"$2-$3.jar")
    [[ -f "${jars[0]}" ]] || { echo "Missing cached JAR for $1:$2:$3" >&2; exit 1; }
    printf '%s' "${jars[0]}"
}
compiler=$(cached_jar org.jetbrains.kotlin kotlin-compiler-embeddable 2.2.21)
compiler+=":$(cached_jar org.jetbrains.kotlin kotlin-script-runtime 2.2.21)"
compiler+=":$(cached_jar org.jetbrains.kotlin kotlin-reflect 1.6.10)"
compiler+=":$(cached_jar org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.8.0)"

tmp=$(mktemp -d "${TMPDIR:-/tmp}/hopi-bridge.XXXXXX")
trap 'rm -rf "$tmp"' EXIT
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
"$java" -XX:ActiveProcessorCount=1 -Xmx256m -cp "$compiler:$runtime" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -jvm-target 17 -no-stdlib -no-reflect -opt-in=dev.koga.hopi.api.HopiInternalApi \
    -classpath "$runtime" -d "$tmp/classes" "$dir/TailLifecycle.kt"

main=dev.koga.hopi.bench.TailLifecycleKt
echo "Default JVM"
"$java" -cp "$tmp/classes:$runtime" "$main"
echo "Limited JVM (64 MiB heap, 1 processor)"
"$java" -Xmx64m -XX:ActiveProcessorCount=1 -cp "$tmp/classes:$runtime" "$main"
