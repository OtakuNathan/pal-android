# 2026-10-31 acceptance

Implementation under test: `e2ef447` (APK 0.2.0); Pal adapter `f379fd38` (android_browser 0.2.1). The installed APK SHA-256 exactly matched the signed CI artifact. Subsequent documentation/license-only updates do not change the tested executable code.

[Android build, unit tests, lint and Android 11/13/16 compatibility](https://github.com/OtakuNathan/pal-android/actions/runs/41229329630) passed. Private voice models are intentionally absent from CI; the model-dependent transcription case runs on the phone. Independent channel protocol/journal tests and Pal integration acceptance passed locally; the Pal adapter also passed its focused suite and the Pal repository CI.

Vivo V2339FA, Android 16:

- APK-native wireless pairing completed through the system notification; the new Android Keystore identity was used. Following APK replacement and opening the app, the stored pairing automatically restored the shell helper and background workspace. A complete phone reboot was not tested.
- Native RPC launched the calculator into the owned background display. Chinese text entry, semantic activation and coordinate tap/readback passed with the project-owned debug fixture. The main screen remained on MainActivity. ADB was used to install builds and place the test fixture; ordinary tested actions used native RPC.
- The native desktop preview displayed the fixture. Takeover blocked automation with HUMAN_TAKEOVER/effect=none; return recovered the same workspace generation. Closing preview retained the workspace; background back/home succeeded.
- Pal invoked android_devices, android_observe and android_act(home) through its real indirect tool path. Readiness was accessibility=true/workspace=true/paused=false; the action receipt was applied and the embedded snapshot succeeded.
- Native text-channel admission and final delivery passed; delivery backlog returned to zero. Local wake, recording, Whisper, channel admission, final response and Yunxi playback completed with synthetic test audio. ASR contained transcription errors but conveyed the test intent.
- The existing owner voiceprint was explicitly imported through the wizard. With filtering restored, the same synthetic speech was rejected before channel admission. Recording and playback were left enabled, with the owner profile selected. Original private models/voiceprint remain intact; shared test audio and the instrumentation APK were removed.

## Instrumentation limitation on Vivo

The first complete live-phone instrumentation run passed unauthenticated/unavailable-RPC handling, non-exportable TLS identity signing, and private-model transcription. Two cases failed: the native setup launch waited on an existing singleTask activity, and background setup encountered the OEM's crashed/unbound accessibility state after instrumentation lifecycle replacement. The harness now clears its own setup task, captures accessibility configuration before attaching UiAutomation and restores configuration from the external test runner. This updated harness passed all three emulator versions; a second complete live-phone instrumentation run was not performed. Phone desktop behavior was verified through actual RPC/UI operations instead.

The original SwitchAccess and Droidline services were restored and retained. No Pal host restart was required for plugin activation. Final Pal state was idle with no queued messages.
