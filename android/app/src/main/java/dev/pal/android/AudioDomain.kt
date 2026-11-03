// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.AtomicFile
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.sqrt

sealed interface SpeakerPolicy { data object Off:SpeakerPolicy;data class Enrolled(val profileId:String):SpeakerPolicy }
data class VoicePolicy(val recording:Boolean,val playback:Boolean,val speaker:SpeakerPolicy)
class VoiceSettings(context:Context) {
    private val prefs=context.getSharedPreferences("pal",0)
    fun read()=VoicePolicy(prefs.getBoolean("voice.input",false),prefs.getBoolean("voice.output",false),
        prefs.getString("voice.profile",null)?.let { SpeakerPolicy.Enrolled(it) } ?: SpeakerPolicy.Off)
    fun recording(enabled:Boolean) { prefs.edit().putBoolean("voice.input",enabled).apply() }
    fun playback(enabled:Boolean) { prefs.edit().putBoolean("voice.output",enabled).apply() }
    fun speaker(policy:SpeakerPolicy) { prefs.edit().apply { when(policy) { SpeakerPolicy.Off->remove("voice.profile");is SpeakerPolicy.Enrolled->putString("voice.profile",policy.profileId) } }.apply() }
}
enum class AudioOwner { INPUT, ENROLLMENT, MODEL_IMPORT }
/** Temporary maintenance never changes the user's persisted recording choice. */
object AudioMaintenance {
    private val leases=HashMap<Any,AudioOwner>()
    private val current=MutableStateFlow<Set<AudioOwner>>(emptySet())
    val owners=current.asStateFlow()
    @Synchronized fun acquire(owner:AudioOwner):AutoCloseable {
        require(owner!=AudioOwner.INPUT)
        val key=Any();leases[key]=owner;current.value=leases.values.toSet()
        return AutoCloseable { release(key) }
    }
    @Synchronized private fun release(key:Any) {
        leases.remove(key);current.value=leases.values.toSet()
    }
}
object AudioOwnership {
    private val gate=Mutex()
    private val current=MutableStateFlow<AudioOwner?>(null)
    val owner=current.asStateFlow()
    suspend fun <T> use(owner:AudioOwner,block:suspend ()->T):T=gate.withLock {
        current.value=owner
        try { block() } finally { current.value=null }
    }
}
sealed interface VoiceOutcome {
    data object None:VoiceOutcome
    data object Submitted:VoiceOutcome
    data class Rejected(val reason:String):VoiceOutcome
}
sealed interface VoicePhase {
    data object Disabled:VoicePhase
    data object Preparing:VoicePhase
    data class Listening(val last:VoiceOutcome=VoiceOutcome.None):VoicePhase
    data object Capturing:VoicePhase
    data object Playback:VoicePhase
    data object Recognizing:VoicePhase
    data object Silenced:VoicePhase
    data class Failed(val reason:String):VoicePhase
}

/** The Android recorder is a scoped resource. Ownership is granted before construction. */
class Microphone:AutoCloseable {
    val recorder:AudioRecord
    init {
        @android.annotation.SuppressLint("MissingPermission")
        val created=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,
            maxOf(16000,AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)))
        if(created.state!=AudioRecord.STATE_INITIALIZED) { created.release();error("麦克风不可用") }
        recorder=created
    }
    fun start()=recorder.startRecording()
    @android.annotation.SuppressLint("MissingPermission") // The microphone is constructed under granted input ownership.
    fun silenced()=recorder.activeRecordingConfiguration?.isClientSilenced==true
    fun read(buffer:ShortArray):Int=recorder.read(buffer,0,buffer.size,AudioRecord.READ_BLOCKING).also { check(it>0) { "麦克风读取失败" } }
    fun interrupt() { runCatching { recorder.stop() } }
    override fun close() { interrupt();recorder.release() }
}

data class SpeakerProfile(val id:String,val modelSha256:String,val embedding:List<Float>,val createdAt:Long) {
    init { UUID.fromString(id);require(modelSha256.matches(Regex("[0-9a-f]{64}")));require(embedding.size in 16..4096 && embedding.all { it.isFinite() });require(embedding.sumOf { it.toDouble()*it }>0) }
}
object SpeakerMath {
    fun normalize(values:FloatArray):FloatArray {
        require(values.isNotEmpty() && values.all { it.isFinite() })
        val norm=sqrt(values.sumOf { it.toDouble()*it });require(norm>1e-8)
        return FloatArray(values.size) { (values[it]/norm).toFloat() }
    }
    fun similarity(a:FloatArray,b:FloatArray):Double {
        require(a.size==b.size)
        val aa=normalize(a);val bb=normalize(b)
        return aa.indices.sumOf { aa[it].toDouble()*bb[it] }
    }
}
sealed interface EnrollmentState {
    data class Collecting(val samples:List<List<Float>>):EnrollmentState { init { require(samples.size<3) } }
    data class Review(val samples:List<List<Float>>):EnrollmentState { init { require(samples.size==3) } }
    data class Saved(val profileId:String):EnrollmentState
}
class Enrollment {
    var state:EnrollmentState=EnrollmentState.Collecting(emptyList());private set
    fun accept(embedding:FloatArray) {
        val collecting=state as? EnrollmentState.Collecting ?: error("录入已结束")
        val value=SpeakerMath.normalize(embedding)
        require(collecting.samples.all { it.size==value.size && SpeakerMath.similarity(it.toFloatArray(),value)>=0.60 }) { "这段声音与前面的样本不一致，请重录" }
        val samples=collecting.samples+listOf(value.toList())
        state=if(samples.size==3) EnrollmentState.Review(samples) else EnrollmentState.Collecting(samples)
    }
    fun average():FloatArray {
        val review=state as? EnrollmentState.Review ?: error("需要完成三段录音")
        return SpeakerMath.normalize(FloatArray(review.samples.first().size) { i->review.samples.sumOf { it[i].toDouble() }.toFloat()/3 })
    }
    fun committed(id:String) { check(state is EnrollmentState.Review);state=EnrollmentState.Saved(id) }
}
class SpeakerProfiles(private val context:Context) {
    private val file=AtomicFile(File(context.filesDir,"voice/speaker-profile.v1.json"))
    private val model=File(context.filesDir,"models/speaker.onnx")
    fun modelFingerprint():String {
        require(model.isFile) { "请先导入 speaker.onnx 声纹模型" }
        val digest=MessageDigest.getInstance("SHA-256");model.inputStream().use { input->val b=ByteArray(65536);while(true) { val n=input.read(b);if(n<0) break;digest.update(b,0,n) } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    fun load(id:String):SpeakerProfile {
        val p=JSONObject(String(file.readFully(),Charsets.UTF_8));require(p.getInt("v")==1)
        val vector=p.getJSONArray("embedding")
        val profile=SpeakerProfile(p.getString("id"),p.getString("model_sha256"),(0 until vector.length()).map { vector.getDouble(it).toFloat() },p.getLong("created_at"))
        require(profile.id==id && profile.modelSha256==modelFingerprint()) { "声纹与当前模型不匹配，请重新录入" }
        return profile
    }
    fun commit(vector:FloatArray):SpeakerProfile {
        val validator=SpeakerEmbeddingExtractor(config=SpeakerEmbeddingExtractorConfig(model=model.path,numThreads=1))
        try { require(vector.size==validator.dim()) { "声纹维度与模型不一致" } } finally { validator.release() }
        val profile=SpeakerProfile(UUID.randomUUID().toString(),modelFingerprint(),SpeakerMath.normalize(vector).toList(),System.currentTimeMillis())
        file.baseFile.parentFile!!.mkdirs()
        val bytes=JSONObject().put("v",1).put("id",profile.id).put("model_sha256",profile.modelSha256).put("created_at",profile.createdAt).put("embedding",JSONArray(profile.embedding)).toString().toByteArray()
        val out=file.startWrite()
        try { out.write(bytes);file.finishWrite(out) } catch(e:Exception) { file.failWrite(out);throw e }
        VoiceSettings(context).speaker(SpeakerPolicy.Enrolled(profile.id));return profile
    }
    fun legacyExists()=File(context.filesDir,"models/voiceprint.json").isFile
    fun migrateLegacy():SpeakerProfile {
        val old=JSONObject(File(context.filesDir,"models/voiceprint.json").readText()).getJSONArray("embedding")
        return commit(FloatArray(old.length()) { old.getDouble(it).toFloat() })
    }
    fun extract(samples:FloatArray):FloatArray {
        require(samples.size>=16000) { "录音太短，请说完整的一句话" }
        val extractor=SpeakerEmbeddingExtractor(config=SpeakerEmbeddingExtractorConfig(model=model.path,numThreads=2))
        try {
            val stream=extractor.createStream()
            try { stream.acceptWaveform(samples,16000);stream.inputFinished();require(extractor.isReady(stream)) { "没有检测到足够的人声" };return SpeakerMath.normalize(extractor.compute(stream)) }
            finally { stream.release() }
        } finally { extractor.release() }
    }
}
