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
- The phone rendered the legacy desktop GLB through native Filament. This was
  mistakenly described as the current desktop artwork; 0.4.4 corrects it to the
  current SVG renderer.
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

## 2026-11-01 radio voice handoff

APK 0.4.1 from `630a1bf` and android_companion 0.3.1 are installed on the
dedicated Vivo and live Pal host. The earlier 0.4.0 live probe reached recording,
ran to its 30-second cap, then reported speaker mismatch; chat had not displayed
these local voice phases.

- Hey Pal now retains a short audio lead so the command can follow immediately.
  Only locally detected OVER ends the recording; pauses and elapsed time do not
  submit it. Explicit cancellation discards an unfinished recording.
- Silero removes silent spans after OVER, before both speaker comparison and
  Whisper. The existing enrolled profile and similarity threshold are retained.
  Chat and the ongoing notification show local voice phases and rejection reasons.
- COPY is a randomly selected bundled recording, triggered by the existing Core
  bus's `turn.start` received by the channel. The optional `radio.v1` frame carries
  the correlated input ids, is absent from the durable journal, and cannot cause
  history or reconnect playback. Tests distinguish admission from actual start and
  deduplicate the cue against the phone's live voice inputs. A bundled English
  OVER follows final voice-reply playback under the same half-duplex gate.
- [Build, unit tests, lint and Android 11/13/16 instrumentation](https://github.com/OtakuNathan/pal-android/actions/runs/41320689174)
  passed: 19 JVM tests and 9 instrumentation tests per emulator. Local companion
  protocol and Pal endpoint integration checks passed (18 tests).
- Production native keyword detection heard wake then OVER in the same fixed
  sentence. A separate desktop probe with the same models retained the exchange
  across 35 seconds of inserted silence, detecting the final OVER at 38.52 s.
  Corrected Mandarin per-stream wake spellings also recognized 嘿帕尔 and 你好帕尔.
- Four selected Vivo tests passed in 6.038 s (6.45 s with runner startup): native
  wake/OVER detection, removal of long pauses from speaker evidence, playability of
  the four local radio recordings, and Chinese transcription. This was not a full
  second Vivo instrumentation suite or a completed live human radio exchange.
- Following instrumentation, Vivo retained the native accessibility component in
  its crashed set. Secure-settings writes did not clear that cached state. Turning
  the existing service off and on in the system UI restored accessibility=true,
  workspace=true and human_owned=false; the enabled service set was preserved.
  The test package was removed and native chat/listening resumed.
- Private channel credentials, device identity, recording/playback choices and
  speaker profile survived the update. The external idle Pal host was restarted
  to activate the offline channel package; its L1 checkpoint restored with zero
  Core diagnostics. No model request was needed for automated acceptance.

The installed APK matches the
[CI artifact](https://github.com/OtakuNathan/pal-android/actions/runs/41320689174/artifacts/13089616749)
byte for byte; SHA-256:
`3396167773e40171eec13cc62f4f0a2a08b2063a7069e920c1a5f7e60d462351`.

A subsequent live human retry detected Hey Pal at phone time 23:39:12.201 and
OVER at 23:39:16.041, then reported speaker mismatch at 23:39:16.517. The existing
profile therefore still rejected the speaker after silence filtering. No input
was admitted to Pal and no COPY was due. The cause of this verification failure
is still unresolved; rejection alone does not establish that re-enrollment is
necessary. The stored profile remains selected, has a normalized 192-dimensional
vector in the same direction as the legacy profile (cosine 1.0), and declares a
model digest matching the installed speaker model. A successful human radio
exchange has not been verified; filtering was not bypassed for acceptance.

Read-only follow-up found that the legacy file describes three enrollment
samples; after normalization its maximum element difference from the active
profile is only 1.19e-8. A subsequent live attempt captured 6.780 s, retained
2.930 s through VAD and scored 0.550476 against that profile, below the unchanged
0.60 cutoff. The data is present; the rejection does not by itself establish a
bad profile or a need to overwrite it. A raw-versus-VAD comparison was prepared,
but the following retry produced no new wake event, so that comparison remains
unmeasured. Diagnostic attachment was removed without retaining audio or vectors.

## 2026-11-02 lifecycle intent and unattended recovery

APK 0.4.2 uses application source `a64f8ef`; subsequent validation changes only
modify CI and the external emulator harness. Companion 0.3.2 is installed in the
live Pal runtime. Its authenticated phone endpoint reports connected=true,
healthy=true and no pending inputs or deliveries. L1 restored and Core reported
zero startup diagnostics.

- Enrollment and model selection now acquire scoped maintenance leases instead
  of turning off the persisted recording switch. Finishing, cancelling and
  returning from a document picker restore the original choice. Nested leases
  cannot resume input before the other owner exits. Cancelling a sample waits
  for its recorder to close before another sample can start.
- The microphone service holds a scoped partial wake lock and releases it during
  both normal cleanup and destruction. System-silenced capture discards the
  incomplete utterance and shows an actionable state. Foreground-service denial
  does not claim that the microphone is listening.
- Accessibility health distinguishes disabled, binding, connected, and configured
  but disconnected states. An existing background display cannot by itself mark
  control ready. Recovery notifications open the appropriate settings or app.
  Boot restores the host and connection; microphone recovery follows Android's
  foreground rules and the user's saved choice.
- Two real WebSocket clients exercise separate Pal endpoint queues, Core bus
  events, generation replacement, pending reply recovery and duplicate admission.
  Another phone remains connected during replacement. Reconnect does not replay
  COPY. Two HTTP fixture backends exercise the production device router: ambiguous
  selection and identity changes fail before an action. These are automated
  backends, not a claim that two physical phones were tested.
- The radio regression includes two complete synthetic exchanges separated by
  background noise, followed by unrelated Mandarin speech. KWS parameters and
  the 0.60 speaker threshold remain unchanged. This does not establish the cause
  of the earlier human wake miss or voiceprint rejection.
- Five selected tests passed on the Vivo in 7.696 seconds: four native radio
  checks and transcription of the known Chinese fixture. They neither captured
  microphone audio nor submitted a Pal turn. The temporary runner was removed.
  Following instrumentation, the OEM again marked the existing accessibility
  service as crashed; toggling only that service in system settings restored
  accessibility and the owned workspace.
- The 0.4.2 APK matched its CI build artifact and downloadable copy byte for
  byte. SHA-256:
  `773bf0711b0f30b537d4947f1257df7a9cb14d6acf8ff0036797f98a8a3ff42b`.
  The active speaker profile also matches its pre-enrollment backup byte for
  byte. No profile was overwritten or filtering bypassed for acceptance.

The external emulator harness additionally tests screen-off recording, actual
SIGKILL and a full emulator reboot. Disposable AOSP emulators use a verified root
shell for SIGKILL because Android 11/13 SELinux rejects the same-UID run-as signal.
This path refuses real phones. Its explicit battery exemption matches the
dedicated phone setup; Android 11 otherwise cancels sticky service restart
records for an idle UID. Cleanup and jobs have bounded timeouts. The
retired SwiftShader GLES translator crashed Filament's lit avatar material;
the supported ANGLE backend renders the avatar without that translator. The
external audio/boot harness keeps native settings in the foreground to isolate
recovery from graphics-context teardown. Emulators cold-start the same persisted
AVD without snapshots because ANGLE hosts on API 30/33 can deadlock on warm reboot;
a new kernel identity and the original private app identity are still required.
See [Android's rendering backend documentation](https://developer.android.com/studio/run/emulator-acceleration#accel-graphics).

An initial physical boot restored native accessibility and workspace, but
Tailscale did not reconnect automatically. Pal and Tailscale were then enabled
in the dedicated Vivo's system auto-start/background-start settings. An attempted
always-on VPN secure-setting write did not remain configured on this ROM; it is
not counted as a successful remedy. Later phone control uses wireless ADB;
no USB hub reset, power switching or forced enumeration is part of acceptance.

The 0.4.2 Vivo baseline completed 1,800.39 seconds of screen-off/background
operation. All 347 descriptor reads succeeded; the slowest RPC took 0.445 s.
The app incarnation, accessibility/workspace readiness, connection preferences
and speaker profile remained unchanged. This used an attached, charging test
phone and active RPC polling; it is not an overnight or deep-Doze measurement.

### 0.4.3 opt-in transport recovery

The Vivo's auto-start permission alone did not restore its VPN after boot.
APK 0.4.3 adds an opt-in Tailscale connection request at host creation. It uses
Tailscale's public, explicit receiver and introduces no new Android permission,
VPN implementation or polling task. The default is off. Missing or disabled
Tailscale does not prevent the native host from starting; the emulator seed also
exercises that case. A request receipt does not mark the channel connected.
See [the upstream receiver contract](https://github.com/tailscale/tailscale-android/blob/main/android/src/main/java/com/tailscale/ipn/IPNReceiver.java).

On the dedicated Vivo the option, OS auto-start/background-start permissions,
and battery-optimization exemptions for Pal and Tailscale were enabled. A fresh
boot then restored native accessibility/workspace in 46.41 s and the authenticated
MagicDNS RPC backend in 52.47 s, without opening Tailscale interactively. The
acceptance rediscovered the changed wireless-ADB port using a unicast mDNS query,
verified a new kernel boot and app incarnation, and compared private voice,
connection and recovery preferences before and after. The profile and device
identity remained intact. Two separate shell-origin connect/disconnect probes
had timed out; those are not counted as successful reconnect acceptance.

The installed 0.4.3 APK is from `eb264e7`; subsequent commits only change
validation and documentation. It matches the downloadable copy byte for byte;
SHA-256: `435f0d027134f53b65255d1a8a75b686fc65652c2db958c5bb0bf691c5be3629`.

Following that boot, 0.4.3 passed a further 300.44 seconds of screen-off polling:
59 successful checks, maximum RPC latency 0.221 s, unchanged app incarnation,
connection preferences and profile. The earlier 30-minute result belongs to the
0.4.2 baseline; the final APK adds the opt-in connection request at startup.

The phone was left at the first enrollment sample without starting a recording.
The original pre-wizard recording choice was restored to on, and playback and
transport recovery remain on. The wizard's maintenance lease pauses the input
service; cancelling the wizard restores listening rather than disabling the
saved switch. The original selected profile still matches its backup byte for
byte. Re-enrollment and a full human Hey Pal / COPY / reply / OVER exchange remain
unverified; the profile was not replaced and the threshold was not lowered.


[Final CI](https://github.com/OtakuNathan/pal-android/actions/runs/41397009891)
passed for `1086b53`: build/lint, 24 JVM tests, 21 companion/Pal integration
checks, and 13 ordinary instrumentation tests on each of API 30, 33 and 36.
Each emulator also passed the external background/screen-off, SIGKILL,
persisted-AVD cold-boot, identity/preferences and post-open microphone checks.
These boot checks use actual new kernels and boot receivers, not injected boot
broadcasts or restored snapshots. The real Vivo separately passed the wireless
Android reboot described above. Human voiceprint acceptance remains pending.

## 0.4.4: current SVG artwork

The former GLB was a legacy avatar, not the desktop's current artwork. Version
0.4.4 vendors the SVG from `desktop_avatar/client/js/pal-svg-avatar.js` at
`2f53e88`; the checked-out source matches the active desktop provider byte for
byte (source SHA-256
`2997f44ac4a68c86a005af0ebce167bf30c2b352522b025d80984e44275b5f6f`).
An asset manifest records its provenance and the two extraction adaptations.
Android renders it through native Canvas paths, gradients and state animation.
The GLB, Filament dependencies and their unused notice were removed.

[CI for 7939097](https://github.com/OtakuNathan/pal-android/actions/runs/41411329888)
passed build/lint, 26 JVM tests, 21 companion/Pal integration checks and 14
ordinary instrumentation tests on each of API 30, 33 and 36, including native
SVG rendering for every activity mode. The existing external lifecycle checks
also passed on all three emulator versions. The packaged APK contains the SVG
and no GLB, Filament or gltfio entries. APK SHA-256:
`782bbcf8bc690627b19c3211bf7f33b833cb656398af7a3599f16c168539ccfe`.

The dedicated Vivo was left on 0.4.3 while Pal was active during this build.
It was subsequently updated through 0.4.5 to 0.4.6 after Pal became idle; native
on-screen SVG rendering was visually checked. The image was not published
because the chat view also contains private conversation history.

## V2520A background-display sleep investigation

The paired V2520A running 0.4.3 reproduced `TIMEOUT` after a calculator launch.
ActivityManager placed the calculator on Pal's display 10, while the main screen
remained in Pal. DisplayManager reported that background display as `OFF`;
accessibility returned an empty frame. This reproduction does not support the
earlier hypothesis that launch options were ignored and the app went to the main
screen. The dedicated Vivo's background display reported `ON` under the same flags.

A temporary shell probe called Android 16's display-scoped `PowerManager.wakeUp`.
Without relaunching or moving the calculator task, the next native observation
returned its package, activity and 53 controls in 0.558 seconds. A display-scoped
screen wake lock did not wake this OEM's display; it is not used by the fix.

Version 0.4.5 adds an owned-display wake operation to the private helper contract.
Admission to observation, query or execution wakes a sleeping Android 16 workspace
and briefly waits for accessibility window publication. The helper rejects
display 0 and any unowned display; older Android versions keep their existing
path. This introduces no global power setting, keep-awake loop or action replay.
Both physical phones were updated to 0.4.5. The V2520A successfully launched
both calculator and WeChat via the normal native adapter; ActivityManager
confirmed WeChat on Pal's display 11 while the main screen stayed in Pal.
All existing preferences and the original selected voiceprint matched their
pre-update values. No speaker re-enrollment or threshold change was performed.

The first 0.4.5 dedicated-phone stress run woke the workspace but exposed another
race: successive forced sleeps could yield one or zero controls in the first
frame. Version 0.4.6 waits for a bounded accessibility quiet period after a real
wake and uses the same app-root handle for identity and traversal. The API 36
instrumentation now drives the production Desktop admission path through five
display-scoped sleeps and requires the actual form content on the first read.
The sleep entry point belongs only to the test APK, rejects the main display
and is never added to the shipped helper or RPC protocol.

The dedicated Vivo passed three forced sleeps on 0.4.6 with 53 calculator
controls on each first read (0.488–0.528 s), and a subsequent 45-second idle
check plus home/launch operations. A separate unattended check forced both
screens off: observing the calculator woke only the workspace; the physical
main screen remained OFF (0.561 s). The personal V2520A returned all 53 controls
on multiple wakes but still exposed an empty-window race on a later cycle.
Version 0.4.7 therefore also bounds retries at the actual capture boundary;
missing application identity or an empty tree produces a typed TIMEOUT after
a two-second retry budget instead of a successful empty frame. Roots are
explicitly refreshed before traversal, and unavailable advertised children
set the existing truncation flag. No user action is replayed.

## 0.4.7 final activation and checks

Both V2339FA and V2520A now report version 0.4.7, code 11. The APK is from
`4b0af24`, SHA-256
`ef3eb58acf53a5b2fbe55034b1c354df909407fea7b0edb04b1a9e1d535828f8`.
For the slow personal-phone link, a temporary copy/data transport reconstructed
the complete signed APK from unchanged local APK entries, verified both base
and target SHA-256, and handed that exact APK to Android's normal installer.
It did not re-sign the APK or alter private application data.

[Final CI](https://github.com/OtakuNathan/pal-android/actions/runs/41427225368)
passed all five jobs: build/lint and 26 JVM tests, 21 companion/Pal integration
checks, and 14 ordinary instrumentation tests on each of API 30, 33 and 36,
plus the existing external lifecycle checks. API 36 includes five actual
workspace sleeps through the production Desktop admission path. The shell
probe is launched via a real script stream; coordinate input readback waits
for asynchronous app delivery without replaying the gesture.

The dedicated phone passed another three forced sleeps with all 53 calculator
controls on every first read (0.516–0.519 s), followed by a 45-second idle check
and successful home/launch actions. The personal phone was then validated
without power commands because it was in active human use: calculator launch,
45 seconds of natural idle, and three further observations all returned its
53 controls with `truncated=false` (0.188–0.232 s). Its workspace remained ON
during this idle interval, so this is not counted as a naturally sleeping-screen
recovery test. Returning to the workspace home also succeeded.

An earlier personal-phone OFF-to-ON main-screen comparison was inconclusive
because the operator was using the phone at the same time. It is not claimed
as either a regression or a successful isolation check. The unattended
dedicated-phone OFF-to-OFF main-screen check above remains the controlled
isolation evidence for the unchanged display-scoped wake implementation.

All original shared preferences and selected speaker-profile bytes matched
their pre-update values on both phones. The dedicated phone was restored to
the untouched first enrollment sample; no recording was started. The human
Hey Pal / voiceprint / COPY / reply / OVER acceptance remains pending.


## 0.4.8: runtime-selected avatar and pixel observation

The runtime actually selects `pal-raster-art.js`, rather than the optional
`pal-svg-avatar.js` used in 0.4.4–0.4.7. This build pins the actual selection,
layered SVG geometry, original textures and motion source in the asset manifest.
Native Canvas renders the rig without a desktop service or WebView. Reviewed
emulator PNGs show the textured shell, pupils, limbs and thinking scratch pose.

Production revision `4fab113` and Pal plugin revision `7e7df486` add
`android_screenshot` through the existing indirect capability path. The owned
ImageReader supplies PNG pixels independently of accessibility and preview
subscriptions. The tool validates correlation, dimensions and SHA-256, stores a
managed artifact and returns a compact reference. Core projects image content
for vision models. Native launch confirmation uses owned task metadata, and a
main-screen task guard also works without accessibility. Node-based text input
still requires an exposed editable control.

A new image immediately after wake can still be a transition black frame. The
capture now allows at least 300 ms after wake and 100 ms of frame quiet, bounded
by a one-second settling budget on animated pages; the fresh-frame deadline is
three seconds. It keeps the latest buffer and does not classify or discard
frames by pixel color. No accessibility operation or main-screen wake is used.

Validation:

- [Android CI](https://github.com/OtakuNathan/pal-android/actions/runs/41456583642):
  all five jobs passed, including 28 JVM tests, 47 Python companion/adapter
  checks, 14 instrumentation cases on each of API 30/33/36, native avatar PNGs,
  and external screen-off/process-death/boot recovery checks. API 36 also forces
  three sleeps with accessibility disabled and verifies the first screenshot
  contains the fixture. No instrumentation cases were skipped.
- [Pal CI](https://github.com/OtakuNathan/Pal/actions/runs/41452497434):
  all nine jobs passed. Local adapter/pairing and architecture checks passed
  45 tests; the companion integration suite passed 21 tests.
- The dedicated V2339FA has the final signed APK, SHA-256
  `c6be05fbfda4da5621b3d8e4353a72a9122532f807cb798549bcb3d84d5aa283`,
  version 0.4.8/code 12. Configuration and voiceprint fingerprints are unchanged.
  Five forced sleeps returned a nonblank first PNG in 0.460–0.472 seconds and
  preserved the main display state. Full-size 1080×1920 and resized 405×720
  images were verified; resizing retains the native viewport dimensions.
- The installed Pal plugin reports 0.4.0, ready/attached. Its owner completed
  preparation and activation; no extra reload or host restart was needed.
  A live `deepseek-v4.1-flash` turn called only the screenshot capability and
  read an unpredictable six-digit value and button label from the dedicated
  debug fixture. The expected value was omitted from the prompt. A coordinate
  tap incremented the fixture counter without replaying an uncertain action.
- The personal V2520A now has the same final signed APK and SHA-256 as the
  dedicated phone, version 0.4.8/code 12. Its ten persisted preference values
  and voiceprint fingerprint match the pre-update baseline. Full-size
  1080×1920 and resized 405×720 screenshots were verified. After 35 seconds of
  natural idle, both displays were OFF; the first screenshot returned a
  nonblank workspace frame in 0.555 seconds, restored only the workspace to ON,
  and left the main display OFF. No personal-phone sleep or power command was
  issued for this check.

All device operations used wireless ADB. No USB reset/re-enumeration, personal
phone power experiments, new enrollment or human voice-capture test was used.
The dedicated phone was returned to the first wizard sample without recording.

## 0.4.9: editor-session input, prepared without phone activation

Pal implementation `8e4c462b` (android_browser 0.5.0; documentation `cdd05562`)
and Android `a3df182` add read-only `android_focus` and the existing
`android_act` input variant `by=focus`. No global tool definitions change.
The service uses Android's API 33 accessibility input-method connection without
changing the default keyboard or clipboard. An editor lease survives unchanged
focus observations but is revoked on restart, finish or service teardown.
Writes revalidate owned task/window/workspace scope; same-package tasks on
another display/user and incomplete ownership evidence refuse input. Bounded
matching editor readback is required for an applied receipt. An unknown result
after dispatch invalidates the lease and stops the batch without replay.

This is not an Android 16 background WeChat acceptance. In the API 33 emulator,
a separate test-APK activity hides every editable accessibility node while
retaining a real EditText input connection. It accepted Chinese/emoji through
the production focused-input path and rejected the lease after leaving.
In the API 36 emulator, the same activity received window focus and a tap but
no editor connection. AOSP Android 16's
[WMS IME-client check](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/services/core/java/com/android/server/wm/WindowManagerService.java)
requires the top-focused display, whereas Pal's API 34+ display cannot steal
that global focus. The API 36 contract therefore requires unavailable focus,
rejected forged-lease input, a stopped batch and retained main-screen focus.
The implementation does not change isolation policy to obtain an editor.
At this emulator-only stage, actual Vivo/OEM and WeChat support remained
unverified; the later V2520A trial below records its result.

The earlier API 36 run also exposed a wake screenshot arriving during a
transition longer than 300 ms. Wake snapshots now wait the full bounded one
second; normal screenshot quiet detection and the three-second fresh-frame
deadline remain. There is no pixel-color filter. The existing first-frame
nonblank assertions remain in the instrumentation suite.

Local Pal adapter/pairing and architecture checks passed 53 tests; companion
integration passed 21. The full
[Pal CI](https://github.com/OtakuNathan/Pal/actions/runs/41479727075)
did not pass: three Linux sandbox suites failed to start the isolated Python
interpreter (missing `libpython3.12.so.1.0` or its executable), and fail-fast
cancelled two macOS suites. Domain typing, core-a on both systems and macOS
bunshin-a passed. This task does not change the sandbox implementation.

At initial build acceptance, the new APK/plugin were staged only. Both phones
remained on 0.4.8 and the live android_browser plugin on 0.4.0; no installation,
plugin reload, phone input, USB operation, host restart or human voice test was
performed at that stage.

Artifacts prepared from the final source:

- `Pal-Android-0.4.9-a3df182.apk` (code 13), SHA-256
  `d636498e65f4e83f8cbaa874ab5690f8ef541a1a9c315a48c75327539d3947e8`.
- `Pal-Android-browser-0.5.0.palpkg`, SHA-256
  `dc58b51cb7cb18a734564247e47b91f9cb859eb56e5ed77dd9465056bd7c12f9`.

The [final Android workflow](https://github.com/OtakuNathan/pal-android/actions/runs/41487532189)
passed all five jobs: build/lint, all 42 JVM tests (including 12 editor-session
tests), and all 55 Python companion/adapter checks. Final API 30, 33 and 36 each passed
all 14 instrumentation cases with no failures/skips, plus external screen-off,
process-death, persisted cold-boot, voice-resume and identity/preferences checks;
none replayed an input. API 33 includes real hidden-node Chinese/emoji input and
stale-lease rejection. API 36 includes the unavailable-editor/main-focus
contract and the unchanged screenshot wake assertions. The earlier `e2d77f7` API 30 and 33 runs each
passed all 14 instrumentation cases and external recovery checks; its API 36
run provided the unavailable-editor evidence described above. Final-run API 33
initially failed before tests because the NDK download was a corrupt archive;
rerunning only that job passed without source changes.

## 2026-11-03: V2520A real-device editor trial

The personal Vivo V2520A (Android 16/API 36) was updated to the exact signed
0.4.9/code 13 APK above. Its installed APK SHA-256 matched the CI artifact.
Transport reused unchanged ZIP entries from the verified 0.4.8 base and
reconstructed the complete signed APK on the phone, checked the full hash,
then used Android's normal package installer; the update was 280,783 bytes
in transit and was not re-signed. All ten persisted preference fingerprints
and the selected speaker-profile fingerprint were identical before/after.
The host, paired channel, accessibility and workspace recovered automatically.

The editor path **did not work on this phone's isolated background display**:

- The separate temporary hidden-editor fixture was installed without running
  instrumentation. It exposed zero editable accessibility nodes, showed its
  real editor/cursor in the owned screenshot, and accepted a native RPC tap.
  Three read-only focus observations returned `FOCUS_MISSING`.
- A deliberately unissued lease was rejected with `FOCUS_CHANGED/effect=none`.
  The following home action in the same batch did not execute, and the fixture
  remained current. No text was inserted.
- WeChat initially remained visible on the human screen; native launch correctly
  refused it with `APP_ON_MAIN_SCREEN`. After the user returned to the system
  launcher, native launch placed WeChat on the owned display 21. Its existing
  chat composer could be seen and tapped through screenshot coordinates, while
  its accessibility tree contained one root and no editable node. Three focus
  observations again returned `FOCUS_MISSING`. No text input or message send
  was attempted in WeChat.
- A read-only `AccessibilityManager` probe confirmed Pal's runtime service flags
  included `FLAG_INPUT_METHOD_EDITOR` (flags 32850, mask 32768). The system IME
  binding still reported display 0 (`mCurTokenDisplayId`, `mDisplayIdToShowIme`
  and the client's self-reported display), while the background application
  window had focus on display 21. This supports the global-IME-focus limitation
  found in AOSP and the API 36 emulator, rather than a missing APK flag.
- Main-screen window focus was unchanged across the controlled fixture and
  WeChat probe intervals. No display isolation flags, default keyboard,
  clipboard, power policy or accessibility-service settings were changed.

Calls used the production 0.5.0 client from the checkout against the phone's
authenticated native RPC; this was not an LLM/loaded-plugin acceptance. The
live Pal plugin remains 0.4.0 because the underlying input path was unavailable;
no plugin reload or host restart was performed. The dedicated phone remains
0.4.8. The background workspace was returned home, the temporary test APK and
transport/helper files were removed, and native accessibility/workspace readiness
was confirmed. All device access used wireless ADB; no USB re-enumeration,
phone reboot, voice enrollment or human voice-capture test was performed.
Private screenshots and diagnostic records were retained locally, not committed.

## 2026-11-03: explicit Ctrl+V fallback and final activation

Production Android revision `ae5faec` (APK 0.4.10/code 14) and Pal revision
`04925b56` (android_browser 0.6.0) add the explicit
`input(by="clipboard",package,text)` variant through the existing indirect
`android_act` capability. Global tool definitions remain unchanged. It checks
the expected foreground app, owned focused window and helper display/user/task,
temporarily supplies the text through the system clipboard and sends one
display-addressed Ctrl+V chord. It never selects all, presses Enter, changes
the default keyboard or automatically follows an uncertain input with a paste.
The clipboard must be readable and the phone unlocked. Restoration is
conditional on the last read still identifying the helper's temporary value;
the shared clipboard has no cross-app atomic compare-and-swap.

The initial wireless-ADB viability probe ran on V2520A with APK 0.4.9. It
inserted an unpredictable ASCII/Chinese/emoji marker into the hidden-node test
editor, then a separate Chinese marker into WeChat search. Both screenshots
matched their markers; the main window focus was unchanged and both probes
reported restoration of the initially empty clipboard. No Enter/message send
occurred. WeChat's search query was cleared and the temporary test APK/probe
files were removed. Several early attempts stopped before any clipboard write:
the phone had relocked, and Vivo's public ClipboardManager also tried to acquire
a Settings provider from an unregistered app_process. The final helper uses
cached, explicitly recognized clipboard Binder signatures, including the Vivo
signature verified against that phone's framework. No Mika implementation or
new runtime dependency was incorporated.

Validation of the packaged implementation:

- [Android CI](https://github.com/OtakuNathan/pal-android/actions/runs/41571530355)
  passed all five jobs: build/lint, 52 JVM tests, 62 Python companion/adapter
  checks, and all 14 instrumentation cases on each of API 30/33/36 with zero
  failures or skips. The native clipboard case checks exact Chinese/emoji
  readback from the hidden-node fixture's private test file, rejects a wrong
  target app and verifies later navigation does not execute after an
  indeterminate paste. API 36 also checks main focus retention. All three
  external screen-off/process-death/cold-boot recovery checks passed with no
  automatic input replay.
- Local Pal adapter/pairing and architecture checks passed 60 tests; the
  companion integration suite passed 21. The
  [Pal CI](https://github.com/OtakuNathan/Pal/actions/runs/41571467806) completed
  with six successful jobs and three Linux failures. The failures are the same
  isolated Python startup errors as before (missing libpython or executable
  inside bwrap); this change does not touch sandbox code. Domain contracts,
  core-a on both systems and all four macOS batches passed.
- The personal V2520A now has the exact signed CI APK, SHA-256
  `6aa58cf8c44dfcb951552f251027ccbb4027601577ff5ba72b1685f0fc546d4c`.
  Transport reconstructed and verified the complete signed APK from its
  unchanged 0.4.9 entries plus a 274,882-byte update, then used the normal
  replacement installer. All ten preference fingerprints and the original
  selected speaker-profile fingerprint matched before/after. Host/RPC,
  accessibility and workspace recovered automatically.
- After installation, an authenticated **production RPC** call on the phone
  used the 0.6.0 encoder to paste `PalRPC_14441e_中文😀` into the prepared empty
  WeChat search box. The owned screenshot showed the exact text. The receipt
  was deliberately `INPUT_UNVERIFIED/effect=unknown`, the following home step
  was not executed, and the physical main window focus was unchanged. This was
  the packaged helper/SDK path, not the temporary probe. The query was then
  cleared, the workspace returned home and staging files removed. No Enter,
  chat-message send or user clipboard contents were returned to model context.
- The running Pal installed package SHA-256
  `14fce39e4e189d18de0e22873f09470c4c9f4056c5b2b76df52bc1d79b7aabac`
  through its online package owner. Preparation/verification completed, the
  actual android_browser 0.6.0 generation 26 was attached, cleanup_pending was
  false and load/cleanup errors were absent. Installation already activated it,
  so no extra reload was issued. Its real indirect android_devices call saw
  both backends online. This was plugin activation/read-only acceptance, not
  an LLM-driven WeChat business workflow. The dedicated phone remains 0.4.8.

The APK and plugin are retained in Downloads. Large failed/old temporary build
copies were removed after preserving reports, leaving /tmp at about 32% used
(1.3 GiB available at final inspection). Private screenshots and fingerprints
remain outside the repositories. No USB reset/re-enumeration, host restart,
phone power experiment or voice enrollment was performed.
