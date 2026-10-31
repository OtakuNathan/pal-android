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
        val script=java.io.File(context.getExternalFilesDir(null),"helper-test.sh")
        val nonce=dev.pal.android.helper.HelperProvider.issueNonce()
        script.writeText("CLASSPATH='${context.applicationInfo.sourceDir}' app_process /system/bin dev.pal.android.helper.HelperMain ${context.packageName} ${android.os.Process.myUid()} <<'PAL_NONCE'\n$nonce\nPAL_NONCE\n")
        val process=automation.executeShellCommand("sh ${script.path}")
        var display:dev.pal.android.helper.AgentDisplay?=null
        try {
            val until=android.os.SystemClock.elapsedRealtime()+45000
            while(dev.pal.android.helper.HelperProvider.shell==null || dev.pal.android.control.ControlAccessibilityService.instance==null) {
                check(android.os.SystemClock.elapsedRealtime()<until) { "Helper or accessibility did not start" };Thread.sleep(100)
            }
            val owner=dev.pal.android.helper.HelperProvider.shell!!
            display=dev.pal.android.helper.AgentDisplay(owner,640,960,240)
            assertTrue(display.displayId>0)
            owner.launch(display.displayId,context.packageName,"dev.pal.android.WorkspaceHomeActivity")
            val service=dev.pal.android.control.ControlAccessibilityService.instance!!
            while(service.roots(display.displayId).first.none { it.pkg==context.packageName }) {
                check(android.os.SystemClock.elapsedRealtime()<until) { "Virtual workspace is absent from accessibility windows" };Thread.sleep(100)
            }
            assertTrue(service.roots(display.displayId).first.any { it.pkg==context.packageName })
            assertEquals(640,display.width);assertEquals(960,display.height)
        } finally {
            display?.release()
            runCatching { dev.pal.android.helper.HelperProvider.shell?.shutdown() }
            val closed=android.os.SystemClock.elapsedRealtime()+3000
            while(dev.pal.android.helper.HelperProvider.shell!=null && android.os.SystemClock.elapsedRealtime()<closed) Thread.sleep(50)
            process.close();script.delete()
            shell("settings put secure enabled_accessibility_services '$previous'")
        }
    }
    @Test fun setupActivityCanOpenWithoutPairedDeviceOrModels() {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val activity=instrument.startActivitySync(Intent(instrument.targetContext,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        instrument.runOnMainSync { activity.finish() }
    }
}
