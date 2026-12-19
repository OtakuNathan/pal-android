// SPDX-License-Identifier: MIT
package dev.pal.android

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okio.ByteString
import java.nio.ByteBuffer
import java.util.UUID

private const val RATE = 24000
private const val FRAME = 144
private const val SAMPLES = 576

/** One connection-local offer. Only the socket callback produces audio. */
internal class StreamSpeech(id: String, private val cancelRemote: () -> Unit) {
    private val key = UUID.fromString(id)
    private val chunks = Channel<ByteArray>(4096)
    private var bytes = 0
    @Volatile private var complete = false
    @Volatile var started = false
        private set

    fun receive(message: ByteString) {
        if (complete || message.size !in 17..8209) return
        val data = message.asByteBuffer()
        if (data.long != key.mostSignificantBits || data.long != key.leastSignificantBits) return
        when (data.get().toInt()) {
            0 -> if (!data.hasRemaining() && bytes > 0 && bytes % FRAME == 0) {
                complete = true
                chunks.close()
            } else fail()
            1 -> {
                bytes += data.remaining()
                if (!data.hasRemaining() || bytes > 16 * 1024 * 1024 ||
                    !chunks.trySend(ByteArray(data.remaining()).also { data.get(it) }).isSuccess) fail()
            }
            else -> fail()
        }
    }

    fun fail() { chunks.close(IllegalStateException("Companion audio unavailable")) }

    fun dispose() {
        chunks.cancel()
        if (!complete) cancelRemote()
    }

    @Suppress("DEPRECATION")
    suspend fun play() = withContext(Dispatchers.IO) {
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0)
        val track = AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 14400), AudioTrack.MODE_STREAM)
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED)
            var samples = 0
            decode { data ->
                var deadline = SystemClock.elapsedRealtime() + 5000
                while (data.hasRemaining()) {
                    currentCoroutineContext().ensureActive()
                    val n = track.write(data, data.remaining(), AudioTrack.WRITE_NON_BLOCKING)
                    check(n >= 0 && n % 2 == 0)
                    if (n == 0) {
                        check(SystemClock.elapsedRealtime() < deadline)
                        delay(5)
                    } else {
                        samples += n / 2
                        deadline = SystemClock.elapsedRealtime() + 5000
                    }
                }
                if (!started && samples >= 5 * SAMPLES) {
                    track.play()
                    started = true
                }
            }
            check(samples > 0)
            if (!started) { track.play(); started = true }
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (track.playbackHeadPosition < samples) {
                check(SystemClock.elapsedRealtime() < deadline)
                delay(10)
            }
        } finally {
            track.release()
        }
    }

    // MPEG-2 layer III, mono, 48 kbps, 24 kHz. WS boundaries need not align.
    internal suspend fun decode(consume: suspend (ByteBuffer) -> Unit) {
        val codec = MediaCodec.createDecoderByType("audio/mpeg")
        try {
            codec.configure(MediaFormat.createAudioFormat("audio/mpeg", RATE, 1), null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val frame = ByteArray(FRAME)
            var input = ByteBuffer.allocate(0)
            var filled = 0
            var sent = 0
            var decoded = 0
            var ended = false
            var eos = false
            var deadline = SystemClock.elapsedRealtime() + 15000
            while (true) {
                currentCoroutineContext().ensureActive()
                check(SystemClock.elapsedRealtime() < deadline)
                while (!ended && filled < FRAME) {
                    if (!input.hasRemaining()) {
                        val part = chunks.tryReceive()
                        part.exceptionOrNull()?.let { throw it }
                        if (part.isClosed) { check(filled == 0); ended = true; break }
                        input = ByteBuffer.wrap(part.getOrNull() ?: break)
                    }
                    val count = minOf(input.remaining(), FRAME - filled)
                    input.get(frame, filled, count)
                    filled += count
                }
                if (!eos && (filled == FRAME || ended)) {
                    val index = codec.dequeueInputBuffer(0)
                    if (index >= 0) {
                        if (!ended) {
                            check(frame[0].toInt() == -1 && frame[1].toInt() == -13 &&
                                frame[2].toInt() and 0xfe == 0x64 && frame[3].toInt() and 0xc0 == 0xc0)
                            codec.getInputBuffer(index)!!.apply { clear(); put(frame) }
                        }
                        codec.queueInputBuffer(index, 0, filled, sent * 24000L,
                            if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (ended) eos = true else sent++
                        filled = 0
                        deadline = SystemClock.elapsedRealtime() + 15000
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 3000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val format = codec.outputFormat
                    check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == RATE &&
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
                }
                if (index >= 0) {
                    try {
                        if (info.size > 0) {
                            val data = codec.getOutputBuffer(index)!!
                            check(data.remaining() == info.size && info.size % 2 == 0)
                            decoded += info.size / 2
                            consume(data)
                        }
                    } finally { codec.releaseOutputBuffer(index, false) }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            check(sent > 0 && decoded == sent * SAMPLES)
        } finally { codec.release() }
    }
}
