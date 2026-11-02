// SPDX-License-Identifier: MIT
package dev.pal.android

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.*
import kotlinx.coroutines.*

/** Enrollment is explicit and transactional: three consistent samples, review, then commit. */
class VoiceWizardActivity:Activity() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    private val enrollment=Enrollment()
    private var work:Job?=null
    private var maintenance:AutoCloseable?=null
    @Volatile private var microphone:Microphone?=null
    private lateinit var body:LinearLayout
    private lateinit var message:TextView
    private val phrases=listOf("你好 Pal，这是我的第一段声音样本。", "请记住我的声音，以后由我来与你交谈。", "声纹录入即将完成，现在请确认这是我的声音。")
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        maintenance=AudioMaintenance.acquire(AudioOwner.ENROLLMENT)
        stopService(Intent(this,VoiceService::class.java))
        body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(40,100,40,48) }
        setContentView(ScrollView(this).apply { addView(body) })
        body.addView(TextView(this).apply { text="正在准备本地语音模型…";textSize=20f })
        scope.launch {
        try {
            withContext(Dispatchers.IO) { AudioOwnership.use(AudioOwner.MODEL_IMPORT) { ModelRepository(this@VoiceWizardActivity).ensureBundled() } }
        if(!java.io.File(filesDir,"models/speaker.onnx").isFile) {
            body.removeAllViews()
            body.addView(TextView(this@VoiceWizardActivity).apply { text="请先在声音设置中导入声纹模型，再录入声纹。";textSize=20f })
            button("返回设置") { finish() }
        } else render()
        } catch(e:Exception) { if(e is CancellationException) throw e;body.removeAllViews();body.addView(TextView(this@VoiceWizardActivity).apply { text=e.message ?: "本地模型准备失败" });button("返回设置") { finish() } }
        }
    }
    private fun button(text:String,action:()->Unit) { body.addView(Button(this).apply { this.text=text;setOnClickListener { action() } }) }
    private fun render(note:String="") {
        body.removeAllViews()
        body.addView(TextView(this).apply { text="录入你的声纹";textSize=25f })
        body.addView(TextView(this).apply { text="用正常音量读三段话。原始录音不保存，声纹仅保存在本机。完成前不会覆盖已有声纹。\n日常唤醒暂时暂停，退出后按原开关恢复。";textSize=16f })
        message=TextView(this).apply { text=note;setPadding(0,24,0,24) };body.addView(message)
        when(val state=enrollment.state) {
            is EnrollmentState.Collecting->{
                body.addView(TextView(this).apply { text="第 ${state.samples.size+1} / 3 段\n\n${phrases[state.samples.size]}";textSize=21f })
                button("开始录音（4 秒）") {
                    if(checkSelfPermission("android.permission.RECORD_AUDIO")!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf("android.permission.RECORD_AUDIO"),1) else record()
                }
                if(state.samples.isEmpty() && SpeakerProfiles(this).legacyExists()) button("导入这台手机旧版已保存的声纹") {
                    work=scope.launch {
                        try { val profile=withContext(Dispatchers.IO) { AudioOwnership.use(AudioOwner.ENROLLMENT) { SpeakerProfiles(this@VoiceWizardActivity).migrateLegacy() } };done(profile.id) }
                        catch(e:Exception) { if(e is CancellationException) throw e;render(e.message ?: "导入失败") }
                    }
                }
            }
            is EnrollmentState.Review->{
                body.addView(TextView(this).apply { text="三段样本一致，可以保存。";textSize=20f })
                button("确认保存声纹") {
                    work=scope.launch {
                        try {
                            val profile=withContext(Dispatchers.IO) { SpeakerProfiles(this@VoiceWizardActivity).commit(enrollment.average()) }
                            enrollment.committed(profile.id);done(profile.id)
                        } catch(e:Exception) { if(e is CancellationException) throw e;render(e.message ?: "保存失败") }
                    }
                }
            }
            is EnrollmentState.Saved->done(state.profileId)
        }
        button("取消，保留原声纹") { work?.cancel();finish() }
    }
    private fun record() {
        if(work?.isActive==true) return
        work=scope.launch {
            try {
                body.removeAllViews();message=TextView(this@VoiceWizardActivity).apply { text="正在等待麦克风…";textSize=22f };body.addView(message)
                button("取消本段录音") {
                    val pending=work;pending?.cancel();microphone?.interrupt()
                    body.removeAllViews();body.addView(TextView(this@VoiceWizardActivity).apply { text="正在结束本段录音…" })
                    scope.launch { pending?.join();render("本段未保存") }
                }
                val embedding=withContext(Dispatchers.IO) {
                    AudioOwnership.use(AudioOwner.ENROLLMENT) {
                        Microphone().use { recorder ->
                            microphone=recorder
                            val audio=FloatArray(64000);val buffer=ShortArray(480);var offset=0
                            recorder.start()
                            while(offset<audio.size) {
                                currentCoroutineContext().ensureActive()
                                val count=recorder.read(buffer);val copied=minOf(count,audio.size-offset)
                                for(i in 0 until copied) audio[offset+i]=buffer[i]/32768f
                                offset+=copied
                                if(offset%4800<480) withContext(Dispatchers.Main) { message.text="请朗读第 ${(enrollment.state as EnrollmentState.Collecting).samples.size+1} 段\n剩余 ${(audio.size-offset+15999)/16000} 秒" }
                            }
                            require(audio.sumOf { it.toDouble()*it }/audio.size>1e-6) { "声音太轻或没有录到人声，请重录" }
                            SpeakerProfiles(this@VoiceWizardActivity).extract(audio)
                        }
                    }
                }
                enrollment.accept(embedding);render()
            } catch(e:Exception) { if(e is CancellationException) return@launch;render(e.message ?: "录音失败，请重试") }
            finally { microphone=null }
        }
    }
    private fun done(profile:String) {
        if(intent.getBooleanExtra("enable_input",false)) VoiceSettings(this).recording(true)
        val resume=if(VoiceSettings(this).read().recording) "完成后恢复日常唤醒。" else "声音录入仍然关闭，可在设置中开启。"
        body.removeAllViews();body.addView(TextView(this).apply { text="声纹已保存\n$resume\n以后可以在设置中重新录入或关闭过滤。";textSize=22f })
        button("完成") { setResult(RESULT_OK);finish() }
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,results:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,results)
        if(requestCode==1 && results.firstOrNull()==PackageManager.PERMISSION_GRANTED) record() else render("需要麦克风权限才能录入声纹")
    }
    override fun onDestroy() { scope.cancel();microphone?.interrupt();maintenance?.close();maintenance=null;super.onDestroy() }
}
