package dev.pal.android

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pal.android.adb.AndroidAdb
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class PhoneContractTest {
    @Test fun rpcRejectsUnauthenticatedAndUnavailableWorkspace() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val server=RpcServer(context,Desktop(context),"instrumentation-token")
        server.start(5000,false)
        try {
            val unauth=URL("http://127.0.0.1:8780/devices").openConnection() as HttpURLConnection
            try { assertEquals(401,unauth.responseCode) } finally { unauth.disconnect() }
            val read=URL("http://127.0.0.1:8780/devices/_/dump").openConnection() as HttpURLConnection
            read.requestMethod="POST";read.setRequestProperty("Authorization","Bearer instrumentation-token");read.doOutput=true
            read.setFixedLengthStreamingMode(2)
            read.outputStream.use { it.write("{}".toByteArray()) }
            try {
                val result=JSONObject(read.inputStream.bufferedReader().use { it.readText() })
                assertFalse(result.getBoolean("ok"));assertEquals("NO_HELPER",result.getString("error"))
            } finally { read.disconnect() }
        } finally { server.stop() }
    }
    @Test fun wirelessAdbTlsExporterWorksOnThisAndroidVersion() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val identity=AndroidAdb.identity(context);val tls=AndroidAdb.tls(identity)
        val server=tls.context.serverSocketFactory.createServerSocket(0) as SSLServerSocket
        server.enabledProtocols=arrayOf("TLSv1.3");server.needClientAuth=true;server.soTimeout=10000
        val pool=Executors.newSingleThreadExecutor()
        try {
            val remote=pool.submit<ByteArray> { (server.accept() as SSLSocket).use { socket ->
                socket.enabledProtocols=arrayOf("TLSv1.3");socket.startHandshake()
                AndroidAdb.exporter.export(socket,"pal-test",32)
            } }
            val exported=tls.connect("127.0.0.1",server.localPort,10000).use { AndroidAdb.exporter.export(it,"pal-test",32) }
            assertArrayEquals(exported,remote.get(10,TimeUnit.SECONDS))
        } finally { server.close();pool.shutdownNow() }
    }
    @Test fun backgroundDisplayHasItsOwnAccessibilitySnapshot() {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val context=instrument.targetContext
        val automation=instrument.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val component="${context.packageName}/dev.pal.android.control.ControlAccessibilityService"
        fun shell(command:String):String = android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }
        val previous=shell("settings get secure enabled_accessibility_services").trim().takeUnless { it=="null" }.orEmpty()
        val services=(previous.split(':').filter { it.isNotBlank() }+component).distinct().joinToString(":")
        shell("settings put secure enabled_accessibility_services $services")
        shell("settings put secure accessibility_enabled 1")
        val nonce=dev.pal.android.helper.HelperProvider.issueNonce()
        val script="CLASSPATH='${context.applicationInfo.sourceDir}' app_process /system/bin dev.pal.android.helper.HelperMain ${context.packageName} ${android.os.Process.myUid()} <<'PAL_NONCE'\n$nonce\nPAL_NONCE\n"
        val launcher=if(shell("id -u").trim()=="0") "su 2000 sh" else "sh"
        // The two-way test API exists on API 30 but was absent from its public SDK.
        // Stream the launcher over stdin: Android 11 denies shell Android/data access.
        @Suppress("UNCHECKED_CAST")
        val process=android.app.UiAutomation::class.java.getMethod("executeShellCommandRw",String::class.java)
            .invoke(automation,launcher) as Array<android.os.ParcelFileDescriptor>
        android.os.ParcelFileDescriptor.AutoCloseOutputStream(process[1]).use { it.write(script.toByteArray());it.flush() }
        var display:dev.pal.android.helper.AgentDisplay?=null
        try {
            val until=android.os.SystemClock.elapsedRealtime()+45000
            while(dev.pal.android.helper.HelperProvider.shell==null || dev.pal.android.control.ControlAccessibilityService.instance==null) {
                check(android.os.SystemClock.elapsedRealtime()<until) { "Helper=${dev.pal.android.helper.HelperProvider.shell!=null}, accessibility=${dev.pal.android.control.ControlAccessibilityService.instance!=null}" };Thread.sleep(100)
            }
            val owner=dev.pal.android.helper.HelperProvider.shell!!
            display=dev.pal.android.helper.AgentDisplay(owner,640,960,240)
            assertTrue(display.displayId>0)
            val mainFocus=dev.pal.android.control.ControlAccessibilityService.instance!!.windowsOnAllDisplays[0].orEmpty().firstOrNull { it.isFocused }?.id
            owner.launch(display.displayId,context.packageName,"dev.pal.android.ControlFixtureActivity")
            val service=dev.pal.android.control.ControlAccessibilityService.instance!!
            while(service.roots(display.displayId).first.none { it.pkg==context.packageName }) {
                check(android.os.SystemClock.elapsedRealtime()<until) { "Virtual workspace is absent from accessibility windows" };Thread.sleep(100)
            }
            assertTrue(service.roots(display.displayId).first.any { it.pkg==context.packageName })
            assertEquals(640,display.width);assertEquals(960,display.height)
            val current=display
            val controller=dev.pal.android.control.Controller {
                object:dev.pal.android.control.Workspace {
                    override val displayId=current.displayId
                    override val generation=1L
                    override val width=640
                    override val height=960
                    override fun checkAlive() { check(owner.asBinder().isBinderAlive) }
                    override fun launch(packageName:String) { owner.launch(displayId,packageName,"") }
                    override fun home() {}
                    override fun back()=owner.key(displayId,android.view.KeyEvent.KEYCODE_BACK)
                    override fun gesture(x1:Int,y1:Int,x2:Int,y2:Int,duration:Long)=owner.gesture(displayId,x1,y1,x2,y2,duration)
                }
            }
            val input=kotlinx.coroutines.runBlocking { controller.execute("batch",JSONObject("""{"steps":[{"cmd":"input","by":"class","value":"android.widget.EditText","text":"你好 Pal"},{"cmd":"touch","by":"text","value":"增加"}]}""")) }
            assertTrue(input.toString(),input.getJSONArray("results").getJSONObject(0).getBoolean("ok"))
            assertTrue(input.toString(),input.getJSONArray("results").getJSONObject(1).getBoolean("ok"))
            val button=dev.pal.android.control.Selector("text","增加").findAll(service.roots(current.displayId).first).single()
            val tap=kotlinx.coroutines.runBlocking { controller.execute("batch",JSONObject().put("steps",org.json.JSONArray().put(JSONObject().put("cmd","tap").put("x",button.bounds.cx).put("y",button.bounds.cy)))) }
            assertTrue(tap.toString(),tap.getJSONArray("results").getJSONObject(0).getBoolean("ok"))
            assertTrue(tap.toString(),tap.getJSONObject("screen").getJSONArray("tree").toString().contains("你好 Pal"))
            assertTrue(dev.pal.android.control.Selector("text","2").findAll(service.roots(current.displayId).first).isNotEmpty())
            if(android.os.Build.VERSION.SDK_INT>=34 && mainFocus!=null)
                assertTrue("Background input stole physical display focus",service.windowsOnAllDisplays[0].orEmpty().any { it.id==mainFocus && it.isFocused })
        } finally {
            display?.release()
            runCatching { dev.pal.android.helper.HelperProvider.shell?.shutdown() }
            val closed=android.os.SystemClock.elapsedRealtime()+3000
            while(dev.pal.android.helper.HelperProvider.shell!=null && android.os.SystemClock.elapsedRealtime()<closed) Thread.sleep(50)
            process[0].close()
            shell("settings put secure enabled_accessibility_services '$previous'")
        }
    }
    @Test(timeout=30000) fun importedVoiceModelsTranscribeKnownChineseAudio() {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val models=java.io.File(instrument.targetContext.filesDir,"models")
        org.junit.Assume.assumeTrue("Private voice models are installed only for device acceptance",java.io.File(models,"ggml-base.bin").isFile)
        val bytes=instrument.context.assets.open("voice-fixture.wav").use { it.readBytes() }
        val buffer=java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var offset=12;var samples=FloatArray(0)
        while(offset+8<=bytes.size) {
            val name=String(bytes,offset,4,Charsets.US_ASCII);val size=buffer.getInt(offset+4)
            require(size>=0 && offset+8+size<=bytes.size)
            if(name=="data") {
                samples=FloatArray(size/2) { buffer.getShort(offset+8+it*2)/32768f };break
            }
            offset+=8+size+(size%2)
        }
        require(samples.isNotEmpty())
        val handle=Whisper.open(java.io.File(models,"ggml-base.bin").path)
        assertTrue(handle!=0L)
        try {
            val text=Whisper.transcribe(handle,samples,java.io.File(models,"silero.bin").path)
            assertTrue("Known Chinese fixture was not transcribed: $text",text.contains("手机") || text.contains("手機"))
        } finally { Whisper.close(handle) }
    }
    @Test fun setupActivityCanOpenWithoutPairedDeviceOrModels() {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        instrument.runOnMainSync { activity.finish() }
    }
}
