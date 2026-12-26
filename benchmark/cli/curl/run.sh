#!/bin/sh
set -eu
if [ "$#" -ne 2 ]; then
    echo "usage: sh run.sh 'base/lib/*' 'candidate/lib/*'" >&2
    exit 2
fi

# Compile against the base distribution. Only the benchmark and the test socket adapter are rebuilt.
here=$(CDPATH='' cd "$(dirname "$0")" && pwd)
lib=$(CDPATH='' cd "${1%/\*}" && pwd)
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
cached_jar() {
    for jar in "$cache/$1/$2/$3"/*/"$2-$3.jar"; do
        if [ -f "$jar" ]; then
            printf '%s' "$jar"
            return
        fi
    done
    echo "Missing cached JAR for $1:$2:$3" >&2
    exit 1
}
compiler=$(cached_jar org.jetbrains.kotlin kotlin-compiler-embeddable 2.2.21)
compiler="$compiler:$(cached_jar org.jetbrains.kotlin kotlin-script-runtime 2.2.21)"
compiler="$compiler:$(cached_jar org.jetbrains.kotlin kotlin-reflect 1.6.10)"
compiler="$compiler:$(cached_jar org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.8.0)"

work=$(mktemp -d "${TMPDIR:-/tmp}/hopi-curl.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
jars=$(printf '%s:' "$lib"/*.jar)
friends=$(printf '%s,' "$lib/hopi-cli.jar" "$lib"/hopi-core-jvm-*.jar)
java -XX:ActiveProcessorCount=1 -Xmx256m -cp "$compiler:$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -jvm-target 17 -no-stdlib -no-reflect -opt-in=dev.koga.hopi.api.HopiInternalApi \
    -Xfriend-paths="${friends%,}" -classpath "${jars%:}" -d "$work/classes" \
    "$here/../../../hopi-cli/src/test/kotlin/dev/koga/hopi/cli/TestSupport.kt" "$here/CurlMemory.kt"

# Each row uses a fresh runtime and a separate CLI JVM.
pair() {
    java -XX:ActiveProcessorCount=2 -Xmx128m -cp "$work/classes:$3" dev.koga.hopi.cli.CurlMemoryKt \
        "$work" "$1" "$work/classes:$2" "$4" "$5"
}
printf '%s\n' 'cli/runtime response_KiB cli_heap_MiB get_B reply_B writer_alloc_B cli_alloc_B stdout_B cli_us'
for size in 1 256 8192; do
    pair base/base "$1" "$1" "$size" 192
    pair candidate/candidate "$2" "$2" "$size" 192
done
pair base/candidate "$1" "$2" 8192 192
pair candidate/base "$2" "$1" 8192 192
pair base/base "$1" "$1" 8192 32
pair candidate/candidate "$2" "$2" 8192 32
