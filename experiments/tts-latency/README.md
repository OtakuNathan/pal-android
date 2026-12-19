# Android TTS readiness probe

Run ./run.sh HOST_PRIVATE_IPV4 PHONE_PRIVATE_IPV4 on a trusted private network
with USB ADB attached (ANDROID_SERIAL optional). Set KOTLIN_HOME, ANDROID_JAR,
R8_JAR and PYTHON. Tested with Kotlin 2.2.21, API 28 compile jar, D8 8.7.18,
Java 21 and edge-tts 7.4.2. Target Android API 30+. Only fixed synthetic text
is sent to Edge. The temporary TCP listener admits one peer by IP. Do not
use this test protocol for real messages. No mic, APK install or playback.

The phone requests each mode over an established connection. Timing starts
after decoder setup. first, pcm, ready and end measure the first MP3 frame,
first decoded PCM, 120 ms of PCM and synthesis completion seen by the phone
in milliseconds. The buffer control replays the full stream with the same
host chunk timings and bytes, withholding decoding until end. Network jitter
can differ. Both use Android MediaCodec. This isolates buffering, excluding
MediaPlayer setup, speaker latency and model generation. simulatedGap models
a constant-rate consumer starting at ready. It cannot detect acoustic pauses
or artifacts at sentence boundaries. The probe accepts only the fixture's
24 kHz mono MPEG-2 Layer III 48 kbps unpadded frames.

V2339FA, host via Tailscale, zh-CN-YunxiNeural, ready in ms

| Mode | 1 | 2 | 3 | 4 | Audio ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| full streaming | 1337 | 1483 | 898 | 874 | 13416 |
| buffer | 3315 | 4979 | 1297 | 1309 | 13416 |
| fast streaming +20% | 1098 | 870 | 854 | 843 | 11184 |
| split streaming | 1565 | 811 | 772 | 806 | 13824 |

All simulated gaps were zero. Fast and split use separate cloud requests.
Split sends the first sentence immediately and synthesizes the rest after
the first request finishes and at least 1500 ms have elapsed. This simulates
incremental availability. Production must preserve committed reply semantics.
