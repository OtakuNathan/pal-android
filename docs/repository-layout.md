# Android repository ownership

The Android implementation and its native Pal integrations live together in
`OtakuNathan/pal-android`, with independent build roots:

```text
android/
  app/                  APK, UI, voice and background display host
  control-sdk/          Kotlin control contracts and executor
  vendor/whisper.cpp/   Pinned inference submodule
  gradlew               Android build entry point
pal_plugin/
  android_browser/      Pal control capability package
  android_companion/    Pal channel/pairing package
tests/
  android/              Bundled voice resources
  plugins/              Both plugins' unit contracts
  integration/          Routing and recovery across components
  acceptance/           Real Pal lifecycle and endpoint owners
```

Root `scripts/`, `licenses/` and `docs/` remain shared repository tooling and
documentation. `Android` and `Plugins` are independent CI workflows; the former
publishes APK/AAR outputs, the latter publishes two `.palpkg` packages. The host
test job checks out Pal only for the framework, never its Android plugin source.

## Source provenance

`android_browser` was imported from `OtakuNathan/Pal` at
`376e2056365bfccfd2cbf94740c983a698123ff1`, prefix `plugins/android_browser`.
The subtree split is `a84940e0bb3149a8ee6d070c1b8b723b3578d28d`, recorded in
the import commit. Its two tests moved from Pal's `tests/` to `tests/plugins/`.
Their source lookups now resolve here, and the screenshot test owns its turn-port
fixture instead of importing Pal's internal test helper. The companion's source and tests
were already maintained here under `pal-plugin/`.

Previous acceptance reports retain the paths and versions used at the time.
The layout migration increments source packaging versions to APK 0.4.11,
browser 0.6.1 and companion 0.3.3; it does not activate runtime updates.

## Compatibility

Plugin IDs and Python namespaces remain `android_browser` / `pal_android_browser`
and `android_companion` / `android_companion`. Application ID `dev.pal.android`,
RPC contracts and the indirect tool definitions remain unchanged. Runtime paths
`data/android_browser/config.toml`, `data/android_companion/devices.json` (v1)
and `data/channel/` retain their existing owners and meanings. Existing pairings,
credentials, device UUIDs, preferences and voiceprints need no migration.

Pal's main repository no longer carries copies of these integrations or their
plugin-specific tests. Installable artifacts are built from this repository.
