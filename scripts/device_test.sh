#!/usr/bin/env bash
set -euo pipefail
mkdir -p app/build
trap 'adb logcat -d -t 2000 > app/build/device-logcat.txt || true' EXIT
./gradlew :app:connectedDebugAndroidTest --stacktrace
