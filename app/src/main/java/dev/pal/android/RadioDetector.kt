// SPDX-License-Identifier: MIT
package dev.pal.android

import com.k2fsa.sherpa.onnx.*
import java.io.File

enum class RadioSignal { WAKE, OVER }
class RadioDetector(private val files:File):AutoCloseable {
    private fun model(name:String)=File(files,name).also { require(it.isFile) { "缺少语音模型：$name" } }.path
    private val spotter=KeywordSpotter(config=KeywordSpotterConfig(modelConfig=OnlineModelConfig(
        transducer=OnlineTransducerModelConfig(encoder=model("encoder.onnx"),decoder=model("decoder.onnx"),joiner=model("joiner.onnx")),tokens=model("tokens.txt"),numThreads=2),
        keywordsFile=model("keywords.txt"),maxActivePaths=4,keywordsScore=1f,keywordsThreshold=.25f,numTrailingBlanks=1))
    private val stream=try { spotter.createStream(RadioProtocol.keywords) } catch(e:Exception) { spotter.release();throw e }
    fun accept(samples:FloatArray):List<RadioSignal> {
        stream.acceptWaveform(samples,16000)
        val signals=ArrayList<RadioSignal>()
        while(spotter.isReady(stream)) {
            spotter.decode(stream)
            when(spotter.getResult(stream).keyword) {
                ""->Unit
                RadioProtocol.OVER->signals.add(RadioSignal.OVER)
                else->signals.add(RadioSignal.WAKE)
            }
        }
        return signals
    }
    fun reset()=spotter.reset(stream)
    override fun close() { try { stream.release() } finally { spotter.release() } }
}
