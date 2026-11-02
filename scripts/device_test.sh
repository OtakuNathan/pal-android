#!/usr/bin/env bash
set -euo pipefail
mkdir -p app/build
pal_services_before=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
pal_accessibility_before=$(adb shell settings get secure accessibility_enabled | tr -d '\r')
cleanup() {
  if [[ "$pal_services_before" == null ]]; then
    timeout 10s adb shell settings delete secure enabled_accessibility_services || true
  else
    timeout 10s adb shell settings put secure enabled_accessibility_services "'$pal_services_before'" || true
  fi
  if [[ "$pal_accessibility_before" != null ]]; then
    timeout 10s adb shell settings put secure accessibility_enabled "$pal_accessibility_before" || true
  fi
  timeout 10s adb logcat -d -t 2000 > app/build/device-logcat.txt || true
}
trap cleanup EXIT
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notClass=dev.pal.android.UnattendedRecoveryTest --stacktrace
# UTP uninstalls its target and runner after connected tests; the external boot
# harness needs both packages to remain installed across separate invocations.
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
python3 scripts/test_emulator_recovery.py
