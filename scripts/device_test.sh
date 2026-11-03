#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
mkdir -p android/app/build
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
  timeout 10s adb logcat -d -t 2000 > android/app/build/device-logcat.txt || true
}
trap cleanup EXIT
./android/gradlew -p android :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notClass=dev.pal.android.UnattendedRecoveryTest --stacktrace
# UTP uninstalls its target and runner after connected tests; the external boot
# harness needs both packages to remain installed across separate invocations.
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Capture the native avatar before recovery tests reset application data.
adb shell am instrument -w -r -e class dev.pal.android.AvatarContractTest dev.pal.android.test/androidx.test.runner.AndroidJUnitRunner | tee android/app/build/avatar-test.txt
grep -q 'OK (1 test)' android/app/build/avatar-test.txt
mkdir -p android/app/build/device-checks
for pal_mode in standby thinking working sleeping error unknown; do
  adb exec-out run-as dev.pal.android cat "cache/avatar-$pal_mode.png" > "android/app/build/device-checks/avatar-$pal_mode.png"
  test -s "android/app/build/device-checks/avatar-$pal_mode.png"
done
python3 scripts/test_emulator_recovery.py
