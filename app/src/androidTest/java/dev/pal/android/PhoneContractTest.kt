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
        fun helperScript(script:String):String {
            @Suppress("UNCHECKED_CAST")
            val pipes=android.app.UiAutomation::class.java.getMethod("executeShellCommandRw",String::class.java).invoke(automation,launcher) as Array<ParcelFileDescriptor>
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use { it.write((script+"\nexit\n").toByteArray());it.flush() }
            return ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).bufferedReader().use { it.readText() }.trim()
        }
        @Suppress("UNCHECKED_CAST")
        val process=android.app.UiAutomation::class.java.getMethod("executeShellCommandRw",String::class.java).invoke(automation,launcher) as Array<ParcelFileDescriptor>
        ParcelFileDescriptor.AutoCloseOutputStream(process[1]).use { it.write(script.toByteArray());it.flush() }
        var desktop:Desktop?=null
        fun eventually(message:String,details:()->String={""},condition:()->Boolean) { val end=SystemClock.elapsedRealtime()+15000;while(!condition()) { check(SystemClock.elapsedRealtime()<end) { "$message ${details()} (helper=${HelperProvider.shell!=null}, accessibility=${ControlAccessibilityService.instance!=null})" };Thread.sleep(50) } }
        try {
            eventually("helper/accessibility startup") { HelperProvider.shell!=null && ControlAccessibilityService.instance!=null }
            val owner=HelperProvider.shell!!
            val workspace=Desktop(context).also { desktop=it;it.ensure() }
            val current=workspace.display!!
            val controller=Controller(workspace=workspace::capture)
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
            assertTrue(tap.observation is Observation.Present)
            // Gesture admission is asynchronous. Observe until the app has
            // consumed it; never replay the tap while waiting for readback.
            eventually("coordinate tap readback") { runBlocking { controller.observe().elements.any { it.text=="2" } } }
            assertTrue(runBlocking { controller.observe().elements.any { it.text=="你好 Pal" } })
            if(android.os.Build.VERSION.SDK_INT>=36) {
                val manager=context.getSystemService(android.hardware.display.DisplayManager::class.java)
                val classpath="${context.applicationInfo.sourceDir}:${instrument.context.applicationInfo.sourceDir}"
                val sleepCommand="CLASSPATH='$classpath' app_process /system/bin dev.pal.android.WorkspaceSleepProbe ${current.displayId}"
                repeat(5) {
                    val slept=helperScript("$sleepCommand 2>&1")
                    assertTrue(slept,slept.contains("WORKSPACE_ASLEEP"))
                    eventually("workspace sleep") { manager.getDisplay(current.displayId)?.state==android.view.Display.STATE_OFF }
                    val resumed=runBlocking { controller.observe() }
                    assertEquals(context.packageName,resumed.packageName)
                    assertTrue("first frame after wake must include the form",resumed.elements.any { it.text=="你好 Pal" })
                    assertTrue(resumed.elements.any { it.text=="增加" })
                }
            }
            if(android.os.Build.VERSION.SDK_INT>=34 && mainFocus!=null) assertTrue("background input stole main focus",service.windowsOnAllDisplays[0].orEmpty().any { it.id==mainFocus && it.isFocused })
            // Pixel reads must work with no accessibility service and no preview subscriber.
            val servicesWithoutPal=previous.split(':').filter { it.isNotBlank() && it!=component }.joinToString(":")
            shell("settings put secure enabled_accessibility_services '$servicesWithoutPal'")
            eventually("accessibility disabled") { ControlAccessibilityService.instance==null }
            try {
                val blindTap=runBlocking { controller.execute(Batch.of(listOf(Action.Tap(button.bounds.centerX,button.bounds.centerY)))) }
                assertEquals(StepReceipt.Applied,blindTap.steps.single());assertTrue(blindTap.observation is Observation.Unavailable)
                if(android.os.Build.VERSION.SDK_INT>=36) {
                    val manager=context.getSystemService(android.hardware.display.DisplayManager::class.java)
                    val classpath="${context.applicationInfo.sourceDir}:${instrument.context.applicationInfo.sourceDir}"
                    repeat(3) {
                        val slept=helperScript("CLASSPATH='$classpath' app_process /system/bin dev.pal.android.WorkspaceSleepProbe ${current.displayId} 2>&1")
                        assertTrue(slept,slept.contains("WORKSPACE_ASLEEP"))
                        eventually("workspace asleep without accessibility") { manager.getDisplay(current.displayId)?.state==android.view.Display.STATE_OFF }
                        val first=workspace.screenshot(720).image
                        val frame=android.graphics.BitmapFactory.decodeByteArray(first.png,0,first.png.size)
                        try {
                            val pixels=IntArray(frame.width*frame.height);frame.getPixels(pixels,0,frame.width,0,0,frame.width,frame.height)
                            assertTrue("first screenshot after wake must contain the fixture, not a transition black frame",pixels.any { pixel->pixel!=pixels[0] })
                        } finally { frame.recycle() }
                    }
                }
                val full=workspace.screenshot(1920)
                assertEquals(1080,full.image.width);assertEquals(1920,full.image.height)
                assertEquals(context.packageName,full.app?.packageName)
                assertEquals("dev.pal.android.ControlFixtureActivity",full.app?.className)
                val bitmap=android.graphics.BitmapFactory.decodeByteArray(full.image.png,0,full.image.png.size)
                assertNotNull(bitmap);assertEquals(1080,bitmap.width);assertEquals(1920,bitmap.height);bitmap.recycle()
                val small=workspace.screenshot(720);assertEquals(405,small.image.width);assertEquals(720,small.image.height)
                assertEquals(full.viewport,small.viewport)
                assertNull(current.frames.value)
                val server=RpcServer(context,workspace,"pixel-token");server.start(5000,false)
                try {
                    fun rpc(path:String,body:JSONObject?=null):JSONObject {
                        val connection=URL("http://127.0.0.1:8780$path").openConnection() as HttpURLConnection
                        connection.setRequestProperty("Authorization","Bearer pixel-token");connection.readTimeout=10000
                        if(body!=null) { connection.requestMethod="POST";connection.doOutput=true;connection.outputStream.use { it.write(body.toString().toByteArray()) } }
                        return try { JSONObject(connection.inputStream.bufferedReader().use { it.readText() }) } finally { connection.disconnect() }
                    }
                    val session=rpc("/v1/device").getString("session");val id=UUID.randomUUID().toString()
                    val reply=rpc("/v1/control",JSONObject().put("v",1).put("id",id).put("session",session).put("operation",JSONObject().put("kind","screenshot").put("max_edge",720)))
                    assertEquals(id,reply.getString("id"));assertEquals("completed",reply.getString("kind"))
                    val image=reply.getJSONObject("value").getJSONObject("image")
                    assertEquals(720,image.getInt("height"));assertEquals("image/png",image.getString("mime"))
                    val png=android.util.Base64.decode(image.getString("base64"),android.util.Base64.DEFAULT)
                    assertEquals(image.getString("sha256"),java.security.MessageDigest.getInstance("SHA-256").digest(png).joinToString("") { "%02x".format(it) })
                } finally { server.stop() }
                workspace.takeOver()
                eventually("main app guard without accessibility") { owner.isOnMainScreen(context.packageName) }
                assertEquals(IPalShell.EDITOR_AMBIGUOUS,owner.editorOwnership(current.displayId,context.packageName))
                try { workspace.screenshot(720);fail("human desktop must reject image reads") } catch(e:ControlFailure) { assertEquals(FaultCode.HUMAN_TAKEOVER,e.code) }
                workspace.returnControl()
            } finally {
                shell("settings put secure enabled_accessibility_services "+(previous.split(':').filter { it.isNotBlank() }+component).distinct().joinToString(":"))
                eventually("accessibility restored") { ControlAccessibilityService.instance!=null }
            }
            assertNull(current.frames.value)
            current.preview(true);eventually("preview image") { current.frames.value!=null };assertEquals(360,current.frames.value!!.width)
            current.preview(false);eventually("preview release") { current.frames.value==null }
            val task=owner.topTask(current.displayId);owner.moveTask(task,0);eventually("human takeover") { owner.topTask(0)==task }
            owner.moveTask(task,current.displayId);eventually("return to Pal") { owner.topTask(current.displayId)==task }
            owner.launch(current.displayId,context.packageName,"dev.pal.android.WorkspaceHomeActivity")
            val back=runBlocking { controller.execute(Batch.of(listOf(Action.Back))) };assertEquals(StepReceipt.Applied,back.steps.single())
            if(android.os.Build.VERSION.SDK_INT<33) {
                assertEquals(FaultCode.INPUT_UNSUPPORTED,(runBlocking { controller.focus() } as EditorFocus.Unavailable).fault.code)
            } else {
                val editorPackage=instrument.context.packageName
                val humanFocus=ControlAccessibilityService.instance!!.windowsOnAllDisplays[0].orEmpty().firstOrNull { it.isFocused }?.id
                owner.launch(current.displayId,editorPackage,"dev.pal.android.HiddenEditorActivity")
                eventually("hidden editor activity") { runBlocking { controller.observe().packageName==editorPackage } }
                eventually("hidden editor focused window") {
                    ControlAccessibilityService.instance!!.windowsOnAllDisplays[current.displayId].orEmpty().any { window ->
                        window.isFocused && window.root?.packageName?.toString()==editorPackage
                    }
                }
                val focusTap=runBlocking { controller.execute(Batch.of(listOf(Action.Tap(200,200)))) }
                assertEquals(StepReceipt.Applied,focusTap.steps.single())
                assertTrue("fixture must expose no editable node",runBlocking { controller.observe().elements.none { it.editable } })
                if(android.os.Build.VERSION.SDK_INT>=34) {
                    // Independent window focus is not global IME focus. AOSP 36
                    // WMS rejects input clients on a non-top-focused display.
                    // This contract must refuse, rather than steal human focus.
                    val unavailable=runBlocking { controller.focus() }
                    assertTrue("isolated display must not claim an editor: $unavailable",unavailable is EditorFocus.Unavailable)
                    val fault=(unavailable as EditorFocus.Unavailable).fault
                    assertTrue(fault.toString(),fault.code in setOf(FaultCode.FOCUS_MISSING,FaultCode.FOCUS_SCOPE))
                    val refused=runBlocking { controller.execute(Batch.of(listOf(Action.WriteFocused("unissued",editorPackage,"must not type"),Action.Home))) }
                    assertEquals(1,refused.steps.size);assertTrue(refused.steps.single() is StepReceipt.Rejected)
                    assertEquals(editorPackage,owner.topActivity(current.displayId)?.packageName)
                    if(humanFocus!=null) assertTrue("editor probing stole main focus",ControlAccessibilityService.instance!!.windowsOnAllDisplays[0].orEmpty().any { it.id==humanFocus && it.isFocused })
                } else {
                    var focused:EditorFocus=EditorFocus.Unavailable(Fault(FaultCode.FOCUS_MISSING,"starting"))
                    eventually("hidden editor input session",details={focused.toString()}) { focused=runBlocking { controller.focus() };focused is EditorFocus.Ready }
                    val ready=focused as EditorFocus.Ready
                    assertEquals(editorPackage,ready.packageName)
                    val typed=runBlocking { controller.execute(Batch.of(listOf(Action.WriteFocused(ready.editor,ready.packageName,"你好😀")))) }
                    assertEquals("input must be verified through the editor connection",StepReceipt.Applied,typed.steps.single())
                    owner.launch(current.displayId,context.packageName,"dev.pal.android.WorkspaceHomeActivity")
                    eventually("return from hidden editor") { owner.topActivity(current.displayId)?.packageName==context.packageName }
                    val stale=runBlocking { controller.execute(Batch.of(listOf(Action.WriteFocused(ready.editor,ready.packageName,"must not type")))) }
                    assertTrue("old editor lease must reject before text dispatch",stale.steps.single() is StepReceipt.Rejected)
                }
            }
            // Ctrl+V is display-addressed and does not require global IME focus.
            val clipboardPackage=instrument.context.packageName
            val mainBeforePaste=ControlAccessibilityService.instance!!.windowsOnAllDisplays[0].orEmpty().firstOrNull { it.isFocused }?.id
            owner.launch(current.displayId,clipboardPackage,"dev.pal.android.HiddenEditorActivity")
            eventually("clipboard fixture window") {
                runBlocking { controller.observe().packageName==clipboardPackage } &&
                    ControlAccessibilityService.instance!!.windowsOnAllDisplays[current.displayId].orEmpty().any { it.isFocused && it.root?.packageName?.toString()==clipboardPackage }
            }
            val focusPaste=runBlocking { controller.execute(Batch.of(listOf(Action.Tap(1000,200)))) }
            assertEquals(StepReceipt.Applied,focusPaste.steps.single())
            assertTrue(runBlocking { controller.observe().elements.none { it.editable } })
            val priorText=shell("run-as $clipboardPackage cat files/editor-value")
            val clipboardText="paste-"+UUID.randomUUID()+"-中文😀"
            val pasted=runBlocking { controller.execute(Batch.of(listOf(Action.Paste(clipboardPackage,clipboardText),Action.Home))) }
            assertEquals(1,pasted.steps.size)
            assertEquals(FaultCode.INPUT_UNVERIFIED,(pasted.steps.single() as StepReceipt.Indeterminate).fault.code)
            eventually("clipboard text readback") { shell("run-as $clipboardPackage cat files/editor-value")==priorText+clipboardText }
            assertEquals(clipboardPackage,owner.topActivity(current.displayId)?.packageName)
            val wrongApp=runBlocking { controller.execute(Batch.of(listOf(Action.Paste("com.wrong","must not paste"),Action.Home))) }
            assertEquals(1,wrongApp.steps.size);assertTrue(wrongApp.steps.single() is StepReceipt.Rejected)
            assertEquals(priorText+clipboardText,shell("run-as $clipboardPackage cat files/editor-value"))
            if(android.os.Build.VERSION.SDK_INT>=34 && mainBeforePaste!=null) assertTrue("paste stole main focus",ControlAccessibilityService.instance!!.windowsOnAllDisplays[0].orEmpty().any { it.id==mainBeforePaste && it.isFocused })
        } finally {
            desktop?.close();runCatching { HelperProvider.shell?.shutdown() }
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
