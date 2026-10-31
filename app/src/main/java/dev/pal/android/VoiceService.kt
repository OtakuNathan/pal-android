package dev.pal.android

import android.app.*
import android.content.Intent
import android.media.*
import android.os.*
import androidx.core.app.ServiceCompat
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.sqrt

/** Local KWS -> energy VAD -> optional speaker gate -> Whisper, with no host audio. */
class VoiceService:Service() {
    companion object { @Volatile var state="Stopped";private set }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    @Volatile private var recorder:AudioRecord?=null
    override fun onCreate() {
        super.onCreate()
        val notification=Notification.Builder(this,"pal").setSmallIcon(R.drawable.ic_pal).setContentTitle("Hey Pal is listening")
            .setContentIntent(PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)).setOngoing(true).build()
        ServiceCompat.startForeground(this,2,notification,if(Build.VERSION.SDK_INT>=30) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        scope.launch { try { listen() } catch(t:Exception) { if(t is CancellationException) throw t;currentCoroutineContext().ensureActive();state="Voice failed: ${t.message ?: t.javaClass.simpleName}";stopSelf() } }
    }
    override fun onBind(intent:Intent?):IBinder?=null
    private suspend fun listen() {
        check(checkSelfPermission("android.permission.RECORD_AUDIO")==android.content.pm.PackageManager.PERMISSION_GRANTED) { "Grant microphone permission to enable Hey Pal" }
        val cleanup=ArrayDeque<() -> Unit>()
        try {
        val dir=File(filesDir,"models")
        fun path(name:String)=File(dir,name).also { require(it.isFile) { "Import voice models first: $name missing" } }.path
        for(name in listOf("encoder.onnx","decoder.onnx","joiner.onnx","tokens.txt","keywords.txt","ggml-base.bin","silero.bin")) path(name)
        val kws=KeywordSpotter(config=KeywordSpotterConfig(modelConfig=OnlineModelConfig(
            transducer=OnlineTransducerModelConfig(encoder=path("encoder.onnx"),decoder=path("decoder.onnx"),joiner=path("joiner.onnx")),
            tokens=path("tokens.txt"),numThreads=2),keywordsFile=path("keywords.txt"),maxActivePaths=4,keywordsScore=1.0f,keywordsThreshold=0.25f,numTrailingBlanks=1))
        cleanup.addFirst { kws.release() }
        val stream=kws.createStream()
        cleanup.addFirst { stream.release() }
        val whisper=Whisper.open(path("ggml-base.bin"));cleanup.addFirst { Whisper.close(whisper) };require(whisper!=0L) { "Whisper model failed to load" }
        val vad=path("silero.bin")
        val profileFile=File(dir,"voiceprint.json")
        val profile=if(profileFile.isFile) org.json.JSONObject(profileFile.readText()).getJSONArray("embedding") else null
        val extractor=if(profile!=null) SpeakerEmbeddingExtractor(config=SpeakerEmbeddingExtractorConfig(model=path("speaker.onnx"),numThreads=2)) else null
        if(extractor!=null) cleanup.addFirst { extractor.release() }
        if(profile!=null) require(profile.length()==extractor!!.dim()) { "Voiceprint model dimension mismatch" }
        val record=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,
            maxOf(16000,AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)))
        cleanup.addFirst { runCatching { record.stop() };record.release() }
        recorder=record
        require(record.state==AudioRecord.STATE_INITIALIZED) { "Microphone unavailable" }
        val frame=ShortArray(480)
        val pre=ArrayDeque<FloatArray>()
        var utterance:ArrayList<FloatArray>?=null
        var armedAt=0L;var spoken=0;var silent=0;var noise=100.0
            record.startRecording();state="Listening for Hey Pal"
            while(currentCoroutineContext().isActive) {
                val n=record.read(frame,0,frame.size,AudioRecord.READ_BLOCKING)
                if(n<=0) throw IllegalStateException("Microphone read failed")
                val chat=HostService.instance?.chat
                if(chat?.isSpeaking()==true) { utterance=null;pre.clear();kws.reset(stream);continue }
                val floats=FloatArray(n) { frame[it]/32768f }
                val rms=sqrt(frame.take(n).sumOf { it.toDouble()*it }/n)
                if(utterance==null) {
                    stream.acceptWaveform(floats,16000)
                    while(kws.isReady(stream)) kws.decode(stream)
                    if(kws.getResult(stream).keyword.isNotEmpty()) {
                        kws.reset(stream);utterance=ArrayList();armedAt=SystemClock.elapsedRealtime();spoken=0;silent=0;pre.clear();state="Speak now"
                    }
                } else {
                    val active=rms>maxOf(380.0,noise*2.5)
                    pre.addLast(floats);while(pre.size>10) pre.removeFirst()
                    if(active) { if(spoken==0) { utterance.addAll(pre);pre.clear() } else utterance.add(floats);spoken++;silent=0 }
                    else { if(spoken>0) utterance.add(floats);silent++;noise=.98*noise+.02*rms }
                    val elapsed=SystemClock.elapsedRealtime()-armedAt
                    if((spoken>=12 && silent>=30) || elapsed>=30000 || (spoken==0 && elapsed>=8000)) {
                        val chunks=utterance;utterance=null
                        if(spoken>=12) {
                            state="Recognizing"
                            val samples=FloatArray(chunks.sumOf { it.size });var offset=0
                            for(chunk in chunks) { chunk.copyInto(samples,offset);offset+=chunk.size }
                            var accepted=true
                            if(extractor!=null && profile!=null) {
                                val speakerStream=extractor.createStream()
                                try {
                                    speakerStream.acceptWaveform(samples,16000);speakerStream.inputFinished()
                                    accepted=extractor.isReady(speakerStream)
                                    if(accepted) {
                                        val embedding=extractor.compute(speakerStream)
                                        var dot=0.0;var aa=0.0;var bb=0.0
                                        for(i in embedding.indices) { val a=embedding[i].toDouble();val b=profile.getDouble(i);dot+=a*b;aa+=a*a;bb+=b*b }
                                        accepted=aa>0 && bb>0 && dot/sqrt(aa*bb)>=0.60
                                    }
                                } finally { speakerStream.release() }
                            }
                            val text=if(accepted) Whisper.transcribe(whisper,samples,vad).trim() else ""
                            state=if(!accepted) "Speaker not recognized; listening for Hey Pal"
                                else if(text.isEmpty()) "No speech recognized; listening for Hey Pal"
                                else if(chat?.voice(text)==true) "Sent to Pal" else "Offline: speech was not sent"
                        }
                        kws.reset(stream);pre.clear()
                    }
                }
            }
        } finally { recorder=null;for(close in cleanup) runCatching(close) }
    }
    override fun onDestroy() { if(!state.startsWith("Voice failed:")) state="Stopped";scope.cancel();runCatching { recorder?.stop() };super.onDestroy() }
}
