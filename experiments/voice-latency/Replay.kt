// SPDX-License-Identifier: MIT
package dev.pal.android

import com.k2fsa.sherpa.onnx.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

// Offline benchmark. Only reads fixed, public KWS test fixtures. No microphone or chat.
private fun now() = System.nanoTime() / 1_000_000L

private fun samples(file: File): FloatArray {
    val buffer = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    return FloatArray(buffer.remaining() / 2) { buffer.short / 32768f }
}

private fun embedding(extractor: SpeakerEmbeddingExtractor, audio: FloatArray): FloatArray {
    val stream = extractor.createStream()
    try {
        stream.acceptWaveform(audio, 16000)
        stream.inputFinished()
        check(extractor.isReady(stream))
        val vector = extractor.compute(stream)
        val norm = sqrt(vector.sumOf { it.toDouble() * it })
        check(norm > 1e-8)
        return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
    } finally {
        stream.release()
    }
}

private fun streamText(rec: OnlineRecognizer, pcm: FloatArray, start: Long?): Pair<String, Long> {
    val stream = rec.createStream()
    try {
        // Release the two-second wake pre-roll at once, then 30 ms at a time.
        var pos = 0
        while (pos < pcm.size) {
            val end = minOf(pcm.size, pos + 480)
            val remaining = if (start == null) 0 else start + maxOf(0, end - 32000) / 16 - now()
            if (remaining > 0) Thread.sleep(remaining)
            stream.acceptWaveform(pcm.copyOfRange(pos, end), 16000)
            while (rec.isReady(stream)) rec.decode(stream)
            pos = end
        }
        // Simulated OVER at EOF. Synthetic silence is decoded, never slept.
        stream.acceptWaveform(FloatArray(24000), 16000)
        stream.inputFinished()
        while (rec.isReady(stream)) rec.decode(stream)
        return rec.getResult(stream).text to now()
    } finally {
        stream.release()
    }
}

fun main(args: Array<String>) {
    val root = args.single()
    val model = "$root/model"
    val worker = Executors.newSingleThreadExecutor()
    val rec = OnlineRecognizer(config = OnlineRecognizerConfig(
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = "$model/encoder.int8.onnx", decoder = "$model/decoder.onnx",
                joiner = "$model/joiner.int8.onnx"
            ),
            tokens = "$model/tokens.txt", numThreads = 2
        ), enableEndpoint = false
    ))
    val extractor = SpeakerEmbeddingExtractor(config = SpeakerEmbeddingExtractorConfig(
        model = "$root/speaker.onnx", numThreads = 2
    ))
    try {
        for (i in 0..6) {
            val pcm = samples(File("$root/samples/zh_$i.pcm"))
            val vad = "$root/silero.bin"
            // Self-match measures gate cost only, never speaker recognition accuracy.
            val reference = embedding(extractor, Whisper.speech(pcm, vad))
            val batchStart = now()
            val (batchText, batchDone) = streamText(rec, pcm, null)
            val start = now()
            val over = start + maxOf(0, pcm.size - 32000) / 16
            val text = worker.submit<Pair<String, Long>> { streamText(rec, pcm, start) }
            val remaining = over - now()
            if (remaining > 0) Thread.sleep(remaining)
            val audio = Whisper.speech(pcm, vad)
            val vadDone = now()
            val vector = embedding(extractor, audio)
            check(vector.indices.sumOf { vector[it].toDouble() * reference[it] } >= 0.60)
            val verified = now()
            val (result, decoded) = text.get()
            val latency = now() - over
            println("batch $i ${batchDone-batchStart} ${batchText == result} $batchText")
            println("row $i ${vadDone-over} ${verified-vadDone} ${decoded-over} $latency $result")
        }
    } finally {
        worker.shutdown()
        // Never release the model while the worker owns a stream.
        check(worker.awaitTermination(60, TimeUnit.SECONDS))
        extractor.release()
        rec.release()
    }
}
