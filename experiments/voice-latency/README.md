# Android streaming STT replay

A standalone experiment for a dedicated arm64 Android phone. It does not install
an APK, use the microphone, read an enrolled profile, submit a turn, or change
the running service. The app still uses Whisper Base.

Run `./replay.sh` from a machine with Python 3.11+, unzip, JDK 17+ and adb.
Choose the test phone with ANDROID_SERIAL or connect just one USB device.
Use the repository's pinned sherpa-onnx 2.0.1 AAR in `android/app/libs`.
Point these environment variables at absolute paths.

- KOTLIN_HOME — unpacked Kotlin compiler (tested with 2.2.21)
- R8_JAR — R8 distribution (8.7.18)
- ANDROID_JAR — Android SDK platform jar
- APK — matching Pal Android APK containing arm64 libpal_voice.so
- VOICE_CACHE — verified inputs from scripts/voice_models.json under the
  filenames kws.tar.bz2, silero.bin and speaker.onnx
- X_ASR — [X-ASR 160 ms bilingual punctuated int8 archive](https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-160ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2).
  The archive hash is pinned in the script. No new weights ship with the app.

## Reading the output

The seven public Mandarin KWS fixtures (3.55–8.03 seconds) are replayed
twice per file. `batch` reports index, unpaced decode milliseconds, exact
agreement with streaming, and text. `row` reports index, VAD milliseconds,
speaker milliseconds, decoder completion relative to simulated OVER,
elapsed milliseconds from OVER until both checks finish, and text.

The streaming worker receives the two-second wake pre-roll immediately,
then 30 ms chunks at audio rate. EOF simulates OVER. A 1.5-second zero
tail flushes the decoder without waiting in real time. The main thread
runs Silero and a reused CAM++ extractor while the worker finishes.
Each reference embedding comes from the very same fixture. This measures
verification cost only. The equality check measures streaming consistency,
not word accuracy. There is no wake detector, actual radio framing, playback,
network request or enrollment in this replay.

## First paired run on V2339FA

| Fixture | X-ASR batch decode (ms) | Streaming tail including gate (ms) | Exact match |
| --- | ---: | ---: | --- |
| zh_0 | 812 | 231 | yes |
| zh_1 | 778 | 195 | yes |
| zh_2 | 677 | 194 | yes |
| zh_3 | 1154 | 203 | yes |
| zh_4 | 737 | 215 | yes |
| zh_5 | 640 | 209 | yes |
| zh_6 | 587 | 183 | yes |
| Median | 737 | 203 | |

Additional one-off measurements used the same fixtures. The existing APK's
Whisper Base and per-utterance speaker extractor took a median 3346 ms
including VAD. On a Ryzen 5 7640HS, Whisper Base alone took 621 ms on
the phone's VAD output. Sending those PCM16 clips after verification
over an established Tailscale TCP connection to host X-ASR (two threads)
and reading the transcript took 612 ms median including inference. That
network figure excludes verification. Only the public fixtures were used.
Changing the model and reusing the extractor both affect the comparison.

Before production use, measure mixed Chinese/English wake and OVER phrases,
false accepts and rejects, punctuation, long speech, cancellation, thermal
load and battery life. Partial hypotheses must stay private until OVER and
successful speaker verification. Discard them on cancellation or rejection.
