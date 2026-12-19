#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
# Replay public speech fixtures on an arm64 test phone, outside the running app.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
: "${KOTLIN_HOME:?path to unpacked kotlinc}"
: "${R8_JAR:?path to r8.jar}"
: "${ANDROID_JAR:?path to android.jar}"
: "${VOICE_CACHE:?voice-cache containing speaker.onnx, silero.bin and kws.tar.bz2}"
: "${X_ASR:?path to X-ASR 160ms zh-en punct int8 tar.bz2}"
: "${APK:?path to the matching arm64 Pal APK}"
aar="$root/android/app/libs/sherpa-onnx-2.0.1.aar"
device=(adb -d)
if [[ -n ${ANDROID_SERIAL:-} ]]; then device=(adb -s "$ANDROID_SERIAL"); fi
[[ $("${device[@]}" shell getprop ro.product.cpu.abi) == arm64-v8a ]]
work=$(mktemp -d)
remote=
cleanup() {
    if [[ $remote =~ ^/data/local/tmp/pal-stt\.[a-zA-Z0-9]+$ ]]; then
        "${device[@]}" shell "rm -r '$remote'"
    fi
    rm -r -- "$work"
}
trap cleanup EXIT
mkdir "$work/model" "$work/samples" "$work/libs"
python3 - "$root" "$work" "$VOICE_CACHE" "$X_ASR" <<'PY'
import hashlib, io, json, pathlib, sys, tarfile, wave
root, work, cache, archive = map(pathlib.Path, sys.argv[1:])
spec = json.loads((root / "scripts/voice_models.json").read_text())

def check(path, digest):
    with path.open("rb") as f:
        if hashlib.file_digest(f, "sha256").hexdigest() != digest:
            raise ValueError(f"checksum mismatch: {path}")

check(archive, "8a6fca056e1a342546edd78be4d50274e2c01898e7b8ae8fc336f6410319c399")
for name in ("speaker.onnx", "silero.bin"):
    check(cache / name, spec["files"][name]["sha256"])
check(cache / "kws.tar.bz2", spec["archive"]["sha256"])
with tarfile.open(archive) as tar:
    for entry in tar:
        name = pathlib.Path(entry.name).name
        if entry.isfile() and name in {"tokens.txt", "encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx"}:
            (work / "model" / name).write_bytes(tar.extractfile(entry).read())
with tarfile.open(cache / "kws.tar.bz2") as tar:
    for i in range(7):
        entry = next(m for m in tar.getmembers() if m.name.endswith(f"/test_wavs/zh_{i}.wav"))
        with wave.open(io.BytesIO(tar.extractfile(entry).read())) as wav:
            if (wav.getframerate(), wav.getnchannels(), wav.getsampwidth()) != (16000, 1, 2):
                raise ValueError("Expected mono 16kHz PCM16")
            (work / "samples" / f"zh_{i}.pcm").write_bytes(wav.readframes(wav.getnframes()))
PY
unzip -qj "$aar" classes.jar -d "$work"
unzip -qj "$aar" 'jni/arm64-v8a/*.so' -d "$work/libs"
unzip -qj "$APK" lib/arm64-v8a/libpal_voice.so -d "$work/libs"
"$KOTLIN_HOME/bin/kotlinc" -cp "$work/classes.jar:$ANDROID_JAR" \
    "$root/android/app/src/main/java/dev/pal/android/Whisper.kt" "$here/Replay.kt" -d "$work/replay.jar"
java -cp "$R8_JAR" com.android.tools.r8.D8 --lib "$ANDROID_JAR" --min-api 30 \
    --output "$work/replay.zip" "$work/replay.jar" "$work/classes.jar" "$KOTLIN_HOME/lib/kotlin-stdlib.jar"
remote=$("${device[@]}" shell mktemp -d /data/local/tmp/pal-stt.XXXXXX)
[[ $remote =~ ^/data/local/tmp/pal-stt\.[a-zA-Z0-9]+$ ]]
"${device[@]}" push "$work/libs/." "$work/model" "$work/samples" "$work/replay.zip" \
    "$VOICE_CACHE/silero.bin" "$VOICE_CACHE/speaker.onnx" "$remote/"
"${device[@]}" shell "cd $remote && chmod 444 replay.zip && LD_LIBRARY_PATH=$remote CLASSPATH=$remote/replay.zip app_process /system/bin dev.pal.android.ReplayKt $remote"
