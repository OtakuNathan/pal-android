// SPDX-License-Identifier: MIT
package dev.pal.android.probe

import android.media.MediaCodec
import android.media.MediaFormat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import kotlin.concurrent.thread

private const val RATE = 24000
private const val FRAME = 144 // MPEG-2 Layer III, 48 kb/s, 24 kHz mono, no padding
private const val SAMPLES = 576
private fun now() = System.nanoTime() / 1000000L

private class Wire(private val input: DataInputStream) {
    val frames = ArrayBlockingQueue<ByteArray>(2048)
    @Volatile var first = 0L
    @Volatile var end = 0L
    @Volatile var fault: Exception? = null
    fun receive() {
        try {
            var count = 0
            while (true) {
                val tag = input.readUnsignedByte()
                if (tag == 0) { end = now(); break }
                check(tag == 1 && ++count <= 2048)
                val data = ByteArray(FRAME)
                input.readFully(data)
                if (first == 0L) first = now()
                check(data[0].toInt() == -1 && data[1].toInt() == -13 &&
                      data[2].toInt() and 0xfe == 0x64 && data[3].toInt() and 0xc0 == 0xc0)
                frames.put(data)
            }
        } catch (e: InterruptedException) {
            return
        } catch (e: Exception) {
            fault = e
        }
    }
}

private fun measure(socket: Socket, mode: String) {
    val input = DataInputStream(socket.getInputStream())
    val output = DataOutputStream(socket.getOutputStream())
    val wire = Wire(input)
    val decoder = MediaCodec.createDecoderByType("audio/mpeg")
    var reader: Thread? = null
    try {
        decoder.configure(MediaFormat.createAudioFormat("audio/mpeg", RATE, 1), null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        val start = now()
        output.writeUTF(mode)
        output.flush()
        reader = thread(isDaemon=true) { wire.receive() }
        var sent = 0
        var samples = 0
        var firstPcm = 0L
        var play = 0L
        var stall = 0L
        var eos = false
        while (true) {
            check(now() - start < 60000)
            wire.fault?.let { throw it }
            if (mode == "buffer" && wire.end == 0L) { Thread.sleep(2); continue }
            if (!eos && (wire.frames.isNotEmpty() || wire.end != 0L)) {
                val index = decoder.dequeueInputBuffer(0)
                if (index >= 0) {
                    val frame = wire.frames.poll()
                    if (frame != null) decoder.getInputBuffer(index)!!.apply { clear(); put(frame) }
                    else { check(wire.end != 0L); eos = true }
                    decoder.queueInputBuffer(index, 0, frame?.size ?: 0, sent * 24000L,
                        if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    if (!eos) sent++
                }
            }
            val index = decoder.dequeueOutputBuffer(info, 3000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                check(decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) == RATE)
                check(decoder.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
            }
            if (index >= 0) {
                try {
                    if (info.size > 0) {
                        if (firstPcm == 0L) firstPcm = now()
                        val data = decoder.getOutputBuffer(index)!!
                        check(data.remaining() == info.size && info.size % 2 == 0)
                        val at = now()
                        if (play != 0L) stall = maxOf(stall, at - play - samples / 24)
                        samples += info.size / 2
                        if (play == 0L && samples >= 5 * SAMPLES) play = at
                    }
                } finally { decoder.releaseOutputBuffer(index, false) }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        check(play > 0 && samples == sent * SAMPLES)
        println("RESULT $mode first=${wire.first-start} pcm=${firstPcm-start} ready=${play-start} end=${wire.end-start} audio=${samples/24} simulatedGap=$stall")
    } finally {
        reader?.interrupt()
        decoder.release()
    }
}

fun main(args: Array<String>) {
    Socket(args[0], args[1].toInt()).use { socket ->
        socket.tcpNoDelay = true
        socket.soTimeout = 15000
        args.drop(2).forEach { measure(socket, it) }
    }
}
