#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
: "${KOTLIN_HOME:?path to kotlinc distribution}"
: "${ANDROID_JAR:?path to android.jar}"
: "${R8_JAR:?path to r8.jar}"
host=${1:?host private IPv4}
peer=${2:?phone private IPv4}
[[ $host =~ ^[0-9.]+$ && $peer =~ ^[0-9.]+$ && $host != 0.0.0.0 ]]
device=(adb -d)
if [[ -n ${ANDROID_SERIAL:-} ]]; then device=(adb -s "$ANDROID_SERIAL"); fi
work=$(mktemp -d)
remote=
pid=
cleanup() {
    if [[ -n $pid ]]; then kill "$pid" 2>/dev/null || true; fi
    if [[ $remote =~ ^/data/local/tmp/pal-tts\.[a-zA-Z0-9]+$ ]]; then
        "${device[@]}" shell "rm -r '$remote'"
    fi
    rm -r -- "$work"
}
trap cleanup EXIT
"$KOTLIN_HOME/bin/kotlinc" -cp "$ANDROID_JAR" "$here/Stream.kt" -d "$work/stream.jar"
java -cp "$R8_JAR" com.android.tools.r8.D8 --lib "$ANDROID_JAR" --min-api 30 \
    --output "$work/stream.zip" "$work/stream.jar" "$KOTLIN_HOME/lib/kotlin-stdlib.jar"
remote=$("${device[@]}" shell mktemp -d /data/local/tmp/pal-tts.XXXXXX)
[[ $remote =~ ^/data/local/tmp/pal-tts\.[a-zA-Z0-9]+$ ]]
"${device[@]}" push "$work/stream.zip" "$remote/"
"${PYTHON:-python3}" "$here/serve.py" "$host" "$peer" >"$work/log" &
pid=$!
for i in {1..50}; do test -s "$work/log" && break; sleep .2; done
port=$(head -1 "$work/log")
[[ $port =~ ^[0-9]+$ ]]
"${device[@]}" shell "cd $remote && chmod 444 stream.zip && CLASSPATH=$remote/stream.zip app_process /system/bin dev.pal.android.probe.StreamKt $host $port full buffer fast split"
wait "$pid"
pid=
