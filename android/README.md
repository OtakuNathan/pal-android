# Android APK and control SDK

This directory is an independent Gradle project. It produces the `dev.pal.android`
APK and the `control-sdk` AAR. Building either does not require Pal or a sibling
repository. Host plugins are built separately from [`../pal_plugin`](../pal_plugin/README.md).

From the repository root, with JDK 17, Android SDK 36, NDK 28.2.13676358 and
CMake 3.22.1 installed:

```sh
git submodule update --init --recursive
python3 scripts/fetch_dependencies.py
./android/gradlew -p android :control-sdk:testDebugUnitTest :app:testDebugUnitTest :control-sdk:assembleRelease :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

The fetch script verifies pinned inference dependencies and creates the bundled
voice archive and notices under `android/app`. It uses no personal voiceprint.
Open this directory in Android Studio, or run `./gradlew` directly from here.
Machine-specific SDK configuration belongs in `android/local.properties`.

Outputs are `android/app/build/outputs/apk/debug/app-debug.apk` and
`android/control-sdk/build/outputs/aar/control-sdk-release.aar` relative to the
repository root. The **Android** workflow publishes these and runs API 30/33/36
emulator checks. Use the existing signing key for an in-place APK update.

Installation, pairing and platform limits are in the [main guide](../README.md).
