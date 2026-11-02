package dev.pal.android

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pal.android.control.*
import dev.pal.android.helper.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PhoneContractTest {
    @Test fun rpcRejectsUnauthenticatedAndUnavailableWorkspace() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val server=RpcServer(context,Desktop(context),"instrumentation-token");server.start(5000,false)
        try {
            val unauth=URL("http://127.0.0.1:8780/v1/device").openConnection() as HttpURLConnection
            try { assertEquals(401,unauth.responseCode) } finally { unauth.disconnect() }
            val descriptor=URL("http://127.0.0.1:8780/v1/device").openConnection() as HttpURLConnection
            descriptor.setRequestProperty("Authorization","Bearer instrumentation-token")
            val session=try { JSONObject(descriptor.inputStream.bufferedReader().use { it.readText() }).getString("session") } finally { descriptor.disconnect() }
            val body=JSONObject().put("v",1).put("id",UUID.randomUUID().toString()).put("session",session).put("operation",JSONObject().put("kind","observe")).toString().toByteArray()
            val read=URL("http://127.0.0.1:8780/v1/control").openConnection() as HttpURLConnection
            read.requestMethod="POST";read.setRequestProperty("Authorization","Bearer instrumentation-token");read.doOutput=true;read.setFixedLengthStreamingMode(body.size)
            read.outputStream.use { it.write(body) }
            try { val result=JSONObject(read.inputStream.bufferedReader().use { it.readText() });assertEquals("rejected",result.getString("kind"));assertEquals("none",result.getString("effect"));assertEquals("NO_HELPER",result.getJSONObject("fault").getString("code")) }
            finally { read.disconnect() }
        } finally { server.stop() }
    }
    @Test fun nativeBackgroundDisplayAndOnDemandPreview() {
        val instrument=InstrumentationRegistry.getInstrumentation();val context=instrument.targetContext
        val previous=android.provider.Settings.Secure.getString(context.contentResolver,"enabled_accessibility_services").orEmpty()
        val automation=instrument.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun shell(command:String)=ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }.trim()
        val component="${context.packageName}/dev.pal.android.control.ControlAccessibilityService"
        shell("settings put secure enabled_accessibility_services "+(previous.split(':').filter { it.isNotBlank() }+component).distinct().joinToString(":"));shell("settings put secure accessibility_enabled 1")
        val nonce=HelperProvider.issueNonce()
        val script="CLASSPATH='${context.applicationInfo.sourceDir}' app_process /system/bin dev.pal.android.helper.HelperMain ${context.packageName} ${android.os.Process.myUid()} <<'PAL_NONCE'\n$nonce\nPAL_NONCE\n"
        val launcher=if(shell("id -u")=="0") "su 2000 sh" else "sh"
        @Suppress("UNCHECKED_CAST")
        val process=android.app.UiAutomation::class.java.getMethod("executeShellCommandRw",String::class.java).invoke(automation,launcher) as Array<ParcelFileDescriptor>
        ParcelFileDescriptor.AutoCloseOutputStream(process[1]).use { it.write(script.toByteArray());it.flush() }
        var display:DesktopDisplay?=null
        fun eventually(message:String,condition:()->Boolean) { val end=SystemClock.elapsedRealtime()+15000;while(!condition()) { check(SystemClock.elapsedRealtime()<end) { "$message (helper=${HelperProvider.shell!=null}, accessibility=${ControlAccessibilityService.instance!=null})" };Thread.sleep(50) } }
        try {
            eventually("helper/accessibility startup") { HelperProvider.shell!=null && ControlAccessibilityService.instance!=null }
            val owner=HelperProvider.shell!!
            display=DesktopDisplay(owner,640,960,240);val current=display
            val lease=object:Workspace {
                override val displayId=DisplayId.background(current.displayId)
                override val epoch=Epoch(1)
                override val viewport=Viewport(640,960)
                override fun checkAlive() { check(owner.asBinder().isBinderAlive) }
                override fun launch(packageName:String) { owner.launch(displayId.value,packageName,"") }
                override fun home() {}
                override fun back()=owner.key(displayId.value,android.view.KeyEvent.KEYCODE_BACK)
                override fun gesture(x1:Int,y1:Int,x2:Int,y2:Int,durationMs:Long)=owner.gesture(displayId.value,x1,y1,x2,y2,durationMs)
            }
            val controller=Controller(workspace={owner.wake(current.displayId);lease})
            assertTrue("helper must reject waking the user's main display",runCatching { owner.wake(0) }.isFailure)
            val service=ControlAccessibilityService.instance!!
            val mainFocus=service.windowsOnAllDisplays[0].orEmpty().firstOrNull { it.isFocused }?.id
            val started=SystemClock.elapsedRealtimeNanos()
            owner.launch(current.displayId,context.packageName,"dev.pal.android.ControlFixtureActivity")
            android.util.Log.i("PalPerformance","direct_activity_launch_ns=${SystemClock.elapsedRealtimeNanos()-started}")
            eventually("background app visibility") { runBlocking { controller.observe().packageName==context.packageName } }
            assertTrue(owner.topTask(current.displayId)>=0)
            val result=runBlocking { controller.execute(ControlWire.batch(JSONArray("""[{"kind":"write","target":{"selector":{"property":"class","match":{"kind":"exact","value":"android.widget.EditText"}}},"text":"你好 Pal","mode":"replace"},{"kind":"activate","target":{"selector":{"property":"text","match":{"kind":"exact","value":"增加"}}}}]"""))) }
            assertTrue(result.steps.all { it is StepReceipt.Applied })
            val target=Selector(Property.TEXT,TextMatch.Exact("增加"))
            val button=runBlocking { controller.query(target) }.single()
            val tap=runBlocking { controller.execute(Batch.of(listOf(Action.Tap(button.bounds.centerX,button.bounds.centerY)))) }
            assertEquals(StepReceipt.Applied,tap.steps.single())
            assertTrue((tap.observation as Observation.Present).frame.elements.any { it.text=="2" })
            assertTrue(runBlocking { controller.observe().elements.any { it.text=="你好 Pal" } })
            assertNull(current.frames.value)
            current.preview(true);eventually("preview image") { current.frames.value!=null };assertEquals(360,current.frames.value!!.width)
            current.preview(false);eventually("preview release") { current.frames.value==null }
            if(android.os.Build.VERSION.SDK_INT>=34 && mainFocus!=null) assertTrue("background input stole main focus",service.windowsOnAllDisplays[0].orEmpty().any { it.id==mainFocus && it.isFocused })
            val task=owner.topTask(current.displayId);owner.moveTask(task,0);eventually("human takeover") { owner.topTask(0)==task }
            owner.moveTask(task,current.displayId);eventually("return to Pal") { owner.topTask(current.displayId)==task }
            owner.launch(current.displayId,context.packageName,"dev.pal.android.WorkspaceHomeActivity")
            val back=runBlocking { controller.execute(Batch.of(listOf(Action.Back))) };assertEquals(StepReceipt.Applied,back.steps.single())
        } finally {
            display?.close();runCatching { HelperProvider.shell?.shutdown() }
            val end=SystemClock.elapsedRealtime()+3000;while(HelperProvider.shell!=null && SystemClock.elapsedRealtime()<end) Thread.sleep(50)
            process[0].close();shell("settings put secure enabled_accessibility_services '$previous'")
        }
    }
    // Full CPU inference now runs on every emulator because models ship in the
    // APK. The former 30-second private-device budget was skipped in CI.
    @Test(timeout=180000) fun bundledVoiceModelsTranscribeKnownChineseAudio() {
        val instrument=InstrumentationRegistry.getInstrumentation();val models=java.io.File(instrument.targetContext.filesDir,"models")
        ModelRepository(instrument.targetContext).ensureBundled()
        assertTrue(java.io.File(models,"ggml-base.bin").isFile)
        val bytes=instrument.context.assets.open("voice-fixture.wav").use { it.readBytes() };val b=java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var offset=12;var samples=FloatArray(0)
        while(offset+8<=bytes.size) {
            val name=String(bytes,offset,4,Charsets.US_ASCII);val length=b.getInt(offset+4);require(length>=0 && offset+8+length<=bytes.size)
            if(name=="data") { samples=FloatArray(length/2) { b.getShort(offset+8+it*2)/32768f };break };offset+=8+length+(length%2)
        }
        require(samples.isNotEmpty());val handle=Whisper.open(java.io.File(models,"ggml-base.bin").path);assertTrue(handle!=0L)
        try { val text=Whisper.transcribe(handle,samples,java.io.File(models,"silero.bin").path);assertTrue(text,text.contains("手机") || text.contains("手機")) } finally { Whisper.close(handle) }
    }
    @Test fun localIdentityCanSignTls13AuthenticationWithoutExportingPrivateKey() {
        val identity=LocalAdbIdentity()
        val privateKey=identity.getPrivateKey();assertNull(privateKey.encoded)
        val payload="Pal local ADB identity".toByteArray()
        val signer=java.security.Signature.getInstance("SHA256withRSA/PSS")
        signer.initSign(privateKey);signer.update(payload);val signature=signer.sign()
        val verifier=java.security.Signature.getInstance("SHA256withRSA/PSS")
        verifier.initVerify(identity.getCertificate().publicKey);verifier.update(payload);assertTrue(verifier.verify(signature))
    }
    @Test fun nativeSetupCanOpenWithoutDesktopAvatarOrModels() {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        instrument.runOnMainSync { activity.finish() }
    }
}
