// SPDX-License-Identifier: MIT
package dev.pal.android

import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import android.util.Log
import android.annotation.SuppressLint
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class VoiceService:Service() {
    companion object {
        private const val DIAGNOSTIC_TAG="PalVoiceDiagnostic"
        private val current=MutableStateFlow<VoicePhase>(VoicePhase.Disabled)
        val phase=current.asStateFlow()
        fun unavailable(reason:String) { current.value=VoicePhase.Failed(reason) }
        private val cancellations=AtomicLong()
        fun cancelCapture() { cancellations.incrementAndGet() }
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    @Volatile private var microphone:Microphone?=null
    @Volatile private var wake:PowerManager.WakeLock?=null
    @Volatile private var started=false
    private fun notice(phase:VoicePhase)=Notification.Builder(this,"pal").setSmallIcon(R.drawable.ic_pal)
        .setContentTitle("Pal：语音").setContentText(voiceLabel(phase))
        .setContentIntent(PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)).setOnlyAlertOnce(true).setOngoing(true).build()
    override fun onCreate() {
        super.onCreate()
        if(!VoiceSettings(this).read().recording) { current.value=VoicePhase.Disabled;stopSelf();return }
        current.value=VoicePhase.Preparing
        try { ServiceCompat.startForeground(this,2,notice(current.value),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
        catch(e:SecurityException) { unavailable("麦克风权限或前台条件不满足，请打开应用恢复语音");stopSelf();return }
        catch(e:IllegalStateException) { unavailable("系统暂时不允许启动录音，请打开应用恢复语音");stopSelf();return }
        started=true
        scope.launch { phase.collect { value->
            Log.i("PalVoice",voiceLabel(value))
            if(Build.VERSION.SDK_INT<33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS")==PackageManager.PERMISSION_GRANTED)
                getSystemService(NotificationManager::class.java).notify(2,notice(value))
        } }
        scope.launch {
            try { AudioOwnership.use(AudioOwner.INPUT) { listen() } }
            catch(e:Exception) { currentCoroutineContext().ensureActive();current.value=VoicePhase.Failed(e.message ?: "录音不可用");stopSelf() }
        }
    }
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(!started || !VoiceSettings(this).read().recording) { stopSelf();return START_NOT_STICKY }
        return START_STICKY
    }
    @SuppressLint("WakelockTimeout") // Owned by the active microphone and released in both teardown paths.
    private fun keepListening() {
        check(started)
        wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Pal:voice-input").apply { setReferenceCounted(false);acquire() }
    }
    private fun releaseWake() { wake?.let { runCatching { if(it.isHeld) it.release() } };wake=null }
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
            val detector=RadioDetector(files);cleanup.addFirst { detector.close() }
            val whisper=Whisper.open(model("ggml-base.bin"));require(whisper!=0L) { "Whisper 模型加载失败" };cleanup.addFirst { Whisper.close(whisper) }
            val vad=model("silero.bin")
            val mic=Microphone();microphone=mic;cleanup.addFirst { mic.close() };mic.start()
            currentCoroutineContext().ensureActive();keepListening();cleanup.addFirst { releaseWake() }
            current.value=VoicePhase.Listening()
            val buffer=ShortArray(480);var recording:RadioCapture?=null
            val lead=RadioLead();var cancellation=cancellations.get()
            while(currentCoroutineContext().isActive) {
                val count=mic.read(buffer);currentCoroutineContext().ensureActive()
                if(mic.silenced()) { recording=null;lead.clear();detector.reset();current.value=VoicePhase.Silenced;continue }
                if(current.value is VoicePhase.Silenced) current.value=VoicePhase.Listening()
                if(cancellations.get()!=cancellation) {
                    cancellation=cancellations.get();recording=null;lead.clear();detector.reset()
                    current.value=VoicePhase.Listening(VoiceOutcome.Rejected("录音已取消"))
                }
                val channel=HostService.instance?.chat
                if(channel?.isSpeaking()==true) { recording=null;lead.clear();detector.reset();current.value=VoicePhase.Playback;continue }
                if(current.value is VoicePhase.Playback) current.value=VoicePhase.Listening()
                val samples=FloatArray(count) { buffer[it]/32768f }
                if(recording==null) lead.append(samples) else recording.append(samples)
                var ended=false
                for(signal in detector.accept(samples)) {
                    if(recording==null && signal==RadioSignal.WAKE) {
                        Log.i("PalVoice","Wake detected")
                        recording=RadioCapture(lead.take());current.value=VoicePhase.Capturing
                    } else if(recording!=null && signal==RadioSignal.OVER) {
                        Log.i("PalVoice","OVER received")
                        ended=true;break
                    }
                }
                if(!ended) continue
                val captured=recording!!.finish();recording=null;lead.clear();detector.reset()
                current.value=VoicePhase.Recognizing
                // Pauses retain the user's floor, but are not speaker evidence.
                val audio=Whisper.speech(captured,vad);currentCoroutineContext().ensureActive()
                if(audio.isEmpty()) { current.value=VoicePhase.Listening(VoiceOutcome.Rejected("没有检测到有效语音"));continue }
                if(profile!=null) {
                    val embedding=try { profiles.extract(audio) } catch(e:Exception) {
                        currentCoroutineContext().ensureActive()
                        current.value=VoicePhase.Listening(VoiceOutcome.Rejected("本段语音不足以验证声纹"));continue
                    }
                    val similarity=SpeakerMath.similarity(embedding,profile.embedding.toFloatArray())
                    if(Log.isLoggable(DIAGNOSTIC_TAG,Log.DEBUG)) {
                        Log.d(DIAGNOSTIC_TAG,"speaker seconds=${audio.size/16000.0} cosine=$similarity threshold=0.6")
                    }
                    if(similarity<.60) {
                        current.value=VoicePhase.Listening(VoiceOutcome.Rejected("声音与已录入声纹不符"));continue
                    }
                }
                val text=RadioProtocol.content(Whisper.transcribeSpeech(whisper,audio));currentCoroutineContext().ensureActive()
                current.value=if(text.isEmpty()) VoicePhase.Listening(VoiceOutcome.Rejected("没有识别到文字"))
                    else if(channel?.voice(text)==true) VoicePhase.Listening(VoiceOutcome.Submitted) else VoicePhase.Listening(VoiceOutcome.Rejected("channel 未连接，本段语音未发送"))
            }
        } finally { microphone=null;for(close in cleanup) runCatching(close) }
    }
    override fun onDestroy() { started=false;scope.cancel();microphone?.interrupt();releaseWake();if(current.value !is VoicePhase.Failed) current.value=VoicePhase.Disabled;super.onDestroy() }
}
