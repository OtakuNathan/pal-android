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

## 2026-11-01 Tailscale pairing

Pairing was exercised on the same Vivo using APK 0.3.0 from `f18fe4e`, companion
0.2.1 from `c95d0a7`, and the Pal Android adapter from `1de6f788`.

- The native settings UI initiated pairing to the PC's actual MagicDNS name on an
  isolated listener. The listener used real `tailscale whois`, with no substituted
  peer identity. It pinned the connecting phone's stable node id and DNS name.
- The APK saved the returned per-device channel credentials and connected to its
  independent channel. No ordinary Pal message or model call was submitted.
- Reading the isolated registry through the production AndroidDeviceRouter found
  the real phone through its MagicDNS hostname. Its authenticated native RPC
  reported accessibility/workspace ready and returned a background workspace
  observation with generation 1.
- The original private phone preferences were backed up with mode 0600 and
  restored byte for byte after the probe. Accessibility services were preserved.
  The original live `android_pal` channel reconnected with healthy=true and no
  pending inputs/deliveries. The isolated listener, registry and private backups
  were removed. The active Pal runtime's device bindings were not replaced.
- Separate integration tests used actual Pal PluginHost, endpoint repository,
  ChannelRuntime and lifecycle management to create/publish a paired endpoint and
  reload the plugin while retaining its hub, UUID, credentials and registry.
  Socket tests verified two-phone queue isolation and rejection of another
  phone's token, consumed pairing codes and browser-origin connections.

The final `7fc48ca` APK was also installed on the phone. Its host editor reports
inputType=0x11 (URI), and it opens chat after successful pairing. Vivo's IME still
composes Chinese from ADB-simulated hardware keys; the successful pairing probe
used accessibility text entry for the DNS name. Normal setup can paste the name
or enter it in English. The final APK SHA-256 is
`cb8aefab31412c801deacad8289bbec69ce1e642f15e64095e12c81339276b40`.

[Final APK build, unit tests, lint and Android 11/13/16 compatibility](https://github.com/OtakuNathan/pal-android/actions/runs/41286137087)
and [Pal adapter CI](https://github.com/OtakuNathan/Pal/actions/runs/41285283390)
passed. The live host uses android_companion 0.2.1 and android_browser 0.3.0; L1
restored successfully and Core reported no startup diagnostics.

## 2026-11-01 bundled models, native avatar and plugin commands

APK 0.4.0 from `024f7b6`, android_companion 0.3.0, Pal `d7618310`,
and desktop channel 0.1.16 from `2f53e88` were activated and checked.
[Android build, unit tests, lint and API 30/33/36 instrumentation](https://github.com/OtakuNathan/pal-android/actions/runs/41316415504),
[Pal CI](https://github.com/OtakuNathan/Pal/actions/runs/41313260834), and
[desktop CI](https://github.com/OtakuNathan/desktop_avatar/actions/runs/41314196460)
passed.

- The APK contains the dedicated phone's exact public KWS, Whisper base,
  Silero VAD and CAM++ weights, fetched from pinned upstream revisions and
  verified by size and SHA-256. Its model archive contains no personal
  voiceprint. Fresh-install tests verify automatic installation; existing
  manually installed models and speaker profiles are preserved.
- All three emulator versions actually transcribed the bundled Chinese fixture
  and checked its content. Execution took approximately 39.5 s on Android 11,
  40.2 s on Android 13 and 19.6 s on Android 16. Earlier multithreaded Silero
  inference stalled on Android 11/13; using an explicit public VAD context with
  one worker resolved that failure without replacing model weights or patching
  vendor code.
- The final APK was installed on Vivo V2339FA. The same transcription test
  passed in 4.809 s (5.21 s including instrumentation startup). This focused
  run used the fixed audio asset, not the microphone or a Pal model request.
  A full second Vivo instrumentation suite was not performed; the OEM
  accessibility limitation described above still applies.
- The phone rendered the exact current desktop Pal GLB through native Filament.
  Chat displayed the connected/standby state and the shared slash-command menu.
  State updates use ephemeral channel frames, not conversation journal entries.
- The live Telegram command catalog, the actual desktop Chromium selector and
  the native phone menu all included `/android_pair`. Sending that command from
  the phone returned a pairing code through the control path without invoking
  the LLM. Desktop command selection was also tested in Chromium without sending
  a message.
- Pal's resident restart restored L1 with zero startup diagnostics. Private
  channel credentials, device identity, recording/playback choices and the
  existing speaker profile survived the APK update. The temporary instrumentation
  package was removed and the original accessibility configuration retained.

The installed 261.2 MiB APK matches the
[CI build artifact](https://github.com/OtakuNathan/pal-android/actions/runs/41316415504/artifacts/13087900528)
byte for byte; SHA-256:
`8465238d7ae1427d7c17e1ee2827ef5b2bf2194fe5ee5e80bbc7f78dcb03065e`.
