#!/bin/sh
set -eu
if [ "$#" -ne 2 ]; then
    echo "usage: sh run.sh 'base/lib/*' 'candidate/lib/*'" >&2
    exit 2
fi
work=$(mktemp -d "${TMPDIR:-/tmp}/hopi-curl.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
javac -J-Xmx96m --release 17 -encoding UTF-8 -cp "$1" -d "$work" "$(dirname "$0")/CurlMemory.java"

# Each row uses a fresh runtime and a separate CLI JVM.
pair() {
    java -XX:ActiveProcessorCount=2 -Xmx128m -cp "$work:$3" CurlMemory "$work" "$1" "$work:$2" "$4" "$5"
}
printf '%s\n' 'cli/runtime response_KiB cli_heap_MiB get_B reply_B writer_alloc_B cli_alloc_B stdout_B'
for size in 1 256 8192; do
    pair base/base "$1" "$1" "$size" 192
    pair candidate/candidate "$2" "$2" "$size" 192
done
pair base/candidate "$1" "$2" 8192 192
pair candidate/base "$2" "$1" 8192 192
pair base/base "$1" "$1" 8192 32
pair candidate/candidate "$2" "$2" 8192 32
