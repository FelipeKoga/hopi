#!/usr/bin/env bash
# Compare just BoundedCapture.kt with the same Android bytecode and JVM store in both arms.
set -euo pipefail
cd "$(dirname "$0")/../../.."
base=${1:-4bd0cd593f281e841dda1b711f380257253cdc49}
build=${HOPI_BUILD_ROOT:-$PWD}
main="$build/hopi-network/build/classes/kotlin/android/main"
lib="$build/hopi-cli/build/install/hopi-cli/lib"
if [[ ! -d "$main" || ! -d "$lib" ]]; then
    echo "First run ./gradlew :hopi-network:compileAndroidMain :hopi-cli:installDist" >&2
    exit 1
fi

# Jars resolved by the preparation build. Pin the versions used for the comparison.
cached() {
    local files=("${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/$1/$2/$3"/*/"$2-$3.jar")
    [[ -f "${files[0]}" ]] || { echo "Missing $1:$2:$3 in the Gradle cache" >&2; return 1; }
    echo "${files[0]}"
}
compiler=$(cached org.jetbrains.kotlin kotlin-compiler-embeddable 2.2.21)
compiler+=":$(cached org.jetbrains.kotlin kotlin-script-runtime 2.2.21)"
compiler+=":$(cached org.jetbrains.kotlin kotlin-reflect 1.6.10)"
compiler+=":$(cached org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.8.0)"
okio=$(cached com.squareup.okio okio-jvm 3.6.0)
okhttp=$(cached com.squareup.okhttp3 okhttp 4.12.0)
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
jars=$(printf '%s:' "$lib"/*.jar)
cp="$main:$okio:$okhttp:${jars%:}"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
source=hopi-network/src/androidMain/kotlin/dev/koga/hopi/android/internal/BoundedCapture.kt
git show "$base:$source" > "$tmp/BoundedCapture.kt"
echo "Base $(git rev-parse "$base"), candidate source $(git hash-object "$source")" >&2
compile() {
    "$java" -XX:ActiveProcessorCount=1 -Xmx256m -cp "$compiler:$lib/*" \
        org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -jvm-target 17 -no-stdlib -no-reflect \
        -opt-in=dev.koga.hopi.api.HopiInternalApi -Xfriend-paths="$main" -classpath "$cp" -d "$1" "$2"
}
compile "$tmp/bench" benchmark/android-capture/bounded/CaptureBench.kt
compile "$tmp/base" "$tmp/BoundedCapture.kt"
compile "$tmp/candidate" "$source"

echo "round,version,path,bytes,chunk,cap,median_ms,min_ms,max_ms"
for round in 1 2 3; do
    order=(base candidate)
    if [[ $round == 2 ]]; then order=(candidate base); fi
    for path in direct response; do
        for version in "${order[@]}"; do
            "$java" -XX:ActiveProcessorCount=1 -Xmx128m -cp "$tmp/$version:$tmp/bench:$cp" \
                dev.koga.hopi.bench.CaptureBenchKt "$round" "$version" "$path"
        done
    done
done
