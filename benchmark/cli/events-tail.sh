#!/bin/bash
# Run from the repository root with an existing CLI distribution. See events-tail.md.
set -euo pipefail
lib=$(cd "${HOPI_CLI_LIB:-hopi-cli/build/install/hopi-cli/lib}" && pwd)
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
cached_jar() {
    local matches=("$cache/$1/$2/$3"/*/"$2-$3.jar")
    [[ -f "${matches[0]}" ]] || { echo "Missing cached JAR for $1:$2:$3" >&2; exit 1; }
    printf '%s' "${matches[0]}"
}
compiler="$(cached_jar org.jetbrains.kotlin kotlin-compiler-embeddable 2.2.21)"
compiler+=":$(cached_jar org.jetbrains.kotlin kotlin-script-runtime 2.2.21)"
compiler+=":$(cached_jar org.jetbrains.kotlin kotlin-reflect 1.6.10)"
compiler+=":$(cached_jar org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.8.0)"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
main=hopi-cli/src/main/kotlin/dev/koga/hopi/cli/Main.kt
if [[ $# -gt 0 ]]; then
    git show "$1:$main" > "$tmp/Main.kt"
    main="$tmp/Main.kt"
fi
jars=$(printf '%s:' "$lib"/*.jar)
java -XX:ActiveProcessorCount=1 -Xmx256m -cp "$compiler:$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -jvm-target 17 -no-stdlib -no-reflect -opt-in=dev.koga.hopi.api.HopiInternalApi \
    -Xfriend-paths="$lib/hopi-cli.jar" -classpath "${jars%:}" -d "$tmp/classes" \
    "$main" hopi-cli/src/test/kotlin/dev/koga/hopi/cli/TestSupport.kt benchmark/fixtures benchmark/cli/EventsTail.kt

for profile in "2 96m" "1 32m"; do
    echo "cpus=${profile% *} heap=${profile#* }"
    java -XX:ActiveProcessorCount="${profile% *}" -Xmx"${profile#* }" \
        -cp "$tmp/classes:$lib/*" dev.koga.hopi.cli.EventsTailKt
done
