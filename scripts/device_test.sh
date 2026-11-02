#!/usr/bin/env bash
set -euo pipefail
mkdir -p app/build
pal_services_before=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
pal_accessibility_before=$(adb shell settings get secure accessibility_enabled | tr -d '\r')
cleanup() {
  if [[ "$pal_services_before" == null ]]; then
    adb shell settings delete secure enabled_accessibility_services || true
  else
    adb shell settings put secure enabled_accessibility_services "'$pal_services_before'" || true
  fi
  if [[ "$pal_accessibility_before" != null ]]; then
    adb shell settings put secure accessibility_enabled "$pal_accessibility_before" || true
  fi
  adb logcat -d -t 2000 > app/build/device-logcat.txt || true
}
trap cleanup EXIT
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notClass=dev.pal.android.UnattendedRecoveryTest --stacktrace
python3 scripts/test_emulator_recovery.py
