#!/bin/sh
# Runs the Swift capture tests (iosAppCaptureTests) on a simulator against the sample's dev server.
# Usage: sample/iosApp/scripts/capture-swift-test.sh ["platform=iOS Simulator,name=iPhone 16,OS=18.2"]
# Set HOPI_CAPTURE_TEST_PORT to an unused loopback port if 8765 is busy.
# Not part of the base check: it boots a simulator. xcodebuild builds the Kotlin framework through
# the target's Gradle build phase, so no other Gradle build may run meanwhile.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
destination=${1:-"platform=iOS Simulator,name=iPhone 16,OS=18.2"}
# Xcode passes TEST_RUNNER_ variables to the test host with the prefix removed.
port=${HOPI_CAPTURE_TEST_PORT:-8765}
case "$port" in
    *[!0-9]*|0*) echo "Use a port between 1 and 65535." >&2; exit 2 ;;
esac
[ "$port" -le 65535 ] || { echo "Use a port between 1 and 65535." >&2; exit 2; }
export TEST_RUNNER_HOPI_CAPTURE_TEST_PORT="$port"
log=$(mktemp "${TMPDIR:-/tmp}/hopi-devserver.XXXXXXXX")
python3 -u "$root/sample/devserver/devserver.py" --port "$port" > "$log" 2>&1 &
server=$!
trap 'kill "$server" 2>/dev/null || true; rm -f "$log"' EXIT
trap 'exit 1' INT TERM
# Never send test requests to another process already listening on the selected port.
attempt=0
until grep -q '^devserver listening on ' "$log"; do
    if ! kill -0 "$server" 2>/dev/null || [ "$attempt" -ge 100 ]; then
        echo "Could not start the sample server. Set HOPI_CAPTURE_TEST_PORT to a free port." >&2
        exit 1
    fi
    attempt=$((attempt + 1))
    sleep 0.05
done
xcodebuild test -project "$root/sample/iosApp/iosApp.xcodeproj" -scheme iosApp -configuration Debug \
    -destination "$destination" -only-testing:iosAppCaptureTests
