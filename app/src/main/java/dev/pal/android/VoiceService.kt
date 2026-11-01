// SPDX-License-Identifier: MIT
package dev.pal.android

import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import androidx.core.app.ServiceCompat
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.sqrt

class VoiceService:Service() {
    companion object {
        private val current=MutableStateFlow<VoicePhase>(VoicePhase.Disabled)
        val phase=current.asStateFlow()
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    @Volatile private var microphone:Microphone?=null
    override fun onCreate() {
        super.onCreate()
        val notice=Notification.Builder(this,"pal").setSmallIcon(R.drawable.ic_pal).setContentTitle("Pal：正在等待唤醒")
            .setContentIntent(PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)).setOngoing(true).build()
        ServiceCompat.startForeground(this,2,notice,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        scope.launch {
            try { AudioOwnership.use(AudioOwner.INPUT) { listen() } }
            catch(e:Exception) { if(e is CancellationException) throw e;current.value=VoicePhase.Failed(e.message ?: "录音不可用");stopSelf() }
        }
    }
    override fun onBind(intent:Intent?):IBinder?=null
    private suspend fun listen() {
        val policy=VoiceSettings(this).read()
        check(policy.recording) { "声音录入已关闭" }
        check(checkSelfPermission("android.permission.RECORD_AUDIO")==PackageManager.PERMISSION_GRANTED) { "请允许麦克风权限" }
        current.value=VoicePhase.Preparing
        ModelRepository(this).ensureBundled()
        val files=File(filesDir,"models")
        fun model(name:String)=File(files,name).also { require(it.isFile) { "缺少语音模型：$name" } }.path
        val cleanup=ArrayDeque<()->Unit>()
        try {
            val profiles=SpeakerProfiles(this)
            val profile=when(val speaker=policy.speaker) { SpeakerPolicy.Off->null;is SpeakerPolicy.Enrolled->profiles.load(speaker.profileId) }
            val kws=KeywordSpotter(config=KeywordSpotterConfig(modelConfig=OnlineModelConfig(
                transducer=OnlineTransducerModelConfig(encoder=model("encoder.onnx"),decoder=model("decoder.onnx"),joiner=model("joiner.onnx")),tokens=model("tokens.txt"),numThreads=2),
                keywordsFile=model("keywords.txt"),maxActivePaths=4,keywordsScore=1f,keywordsThreshold=.25f,numTrailingBlanks=1))
            cleanup.addFirst { kws.release() }
            val stream=kws.createStream();cleanup.addFirst { stream.release() }
            val whisper=Whisper.open(model("ggml-base.bin"));require(whisper!=0L) { "Whisper 模型加载失败" };cleanup.addFirst { Whisper.close(whisper) }
            val vad=model("silero.bin")
            val mic=Microphone();microphone=mic;cleanup.addFirst { mic.close() };mic.start()
            current.value=VoicePhase.Listening()
            val buffer=ShortArray(480);var recording:ArrayList<FloatArray>?=null;val lead=ArrayDeque<FloatArray>()
            var began=0L;var speech=0;var quiet=0;var noise=100.0
            while(currentCoroutineContext().isActive) {
                val count=mic.read(buffer);currentCoroutineContext().ensureActive()
                val channel=HostService.instance?.chat
                if(channel?.isSpeaking()==true) { recording=null;lead.clear();kws.reset(stream);continue }
                val samples=FloatArray(count) { buffer[it]/32768f }
                val rms=sqrt((0 until count).sumOf { buffer[it].toDouble()*buffer[it] }/count)
                if(recording==null) {
                    stream.acceptWaveform(samples,16000)
                    while(kws.isReady(stream)) kws.decode(stream)
                    if(kws.getResult(stream).keyword.isNotEmpty()) {
                        kws.reset(stream);recording=ArrayList();lead.clear();speech=0;quiet=0;began=SystemClock.elapsedRealtime();current.value=VoicePhase.Capturing
                    }
                    continue
                }
                lead.addLast(samples);while(lead.size>10) lead.removeFirst()
                if(rms>maxOf(380.0,noise*2.5)) {
                    if(speech==0) { recording.addAll(lead);lead.clear() } else recording.add(samples)
                    speech++;quiet=0
                } else {
                    if(speech>0) recording.add(samples)
                    quiet++;noise=.98*noise+.02*rms
                }
                val elapsed=SystemClock.elapsedRealtime()-began
                if((speech>=12 && quiet>=30) || elapsed>=30000 || (speech==0 && elapsed>=8000)) {
                    val chunks=recording;recording=null;lead.clear();kws.reset(stream)
                    if(speech<12) { current.value=VoicePhase.Listening(VoiceOutcome.Rejected("未录到完整语音"));continue }
                    val audio=FloatArray(chunks.sumOf { it.size });var offset=0
                    for(chunk in chunks) { chunk.copyInto(audio,offset);offset+=chunk.size }
                    current.value=VoicePhase.Recognizing
                    if(profile!=null) {
                        val embedding=try { profiles.extract(audio) } catch(e:Exception) {
                            currentCoroutineContext().ensureActive()
                            current.value=VoicePhase.Listening(VoiceOutcome.Rejected("本段语音不足以验证声纹"));continue
                        }
                        if(SpeakerMath.similarity(embedding,profile.embedding.toFloatArray())<.60) {
                            current.value=VoicePhase.Listening(VoiceOutcome.Rejected("声音与已录入声纹不符"));continue
                        }
                    }
                    val text=Whisper.transcribe(whisper,audio,vad).trim();currentCoroutineContext().ensureActive()
                    current.value=if(text.isEmpty()) VoicePhase.Listening(VoiceOutcome.Rejected("没有识别到文字"))
                        else if(channel?.voice(text)==true) VoicePhase.Listening(VoiceOutcome.Submitted) else VoicePhase.Listening(VoiceOutcome.Rejected("channel 未连接，本段语音未发送"))
                }
            }
        } finally { microphone=null;for(close in cleanup) runCatching(close) }
    }
    override fun onDestroy() { scope.cancel();microphone?.interrupt();if(current.value !is VoicePhase.Failed) current.value=VoicePhase.Disabled;super.onDestroy() }
}
