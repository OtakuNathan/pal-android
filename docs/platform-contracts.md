# Android platform boundary

The helper executes as shell UID 2000 in an `app_process` process, not an AMS-registered application. Its context comes from Android's `ContextImpl.createAppContext` factory and the package manager's actual `com.android.shell` ApplicationInfo. No emulated Application, ContextWrapper identity override, or private-field mutation is used.

Provider bootstrap explicitly leases the exported owner provider via `IActivityManager.getContentProviderExternal`, verifies its package/UID, calls the nonce-protected handoff, then releases the external lease in `finally`. The returned owner Binder defines helper lifetime. An ordinary app ContentResolver cannot serve this unregistered shell process.

Only two call ABIs are supported: Android 11 takes calling-package and attribution-tag strings; Android 12+ takes the real context's AttributionSource. These platform adaptations stay inside ShellProviderGateway. Unknown platform signatures fail bootstrap rather than selecting an arbitrary reflective method.

Primary platform references:

- [Android 11 content command](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-11.0.0_r1/cmds/content/src/com/android/commands/content/Content.java)
- [Android 16 content command](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/cmds/content/src/com/android/commands/content/Content.java)
- [ContextImpl factory and attribution](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/app/ContextImpl.java)
