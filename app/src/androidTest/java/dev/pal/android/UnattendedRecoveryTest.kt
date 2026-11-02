package dev.pal.android

import android.app.UiAutomation
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pal.android.helper.LocalAdbIdentity
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Invoked separately by the external emulator reboot harness, not by the normal suite. */
@RunWith(AndroidJUnit4::class)
class UnattendedRecoveryTest {
    private val instrument get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrument.targetContext
    private fun emulator() { assumeTrue("Only disposable emulators may be seeded",Build.HARDWARE in setOf("ranchu","goldfish")) }
    private fun fingerprint():String {
        val identity=LocalAdbIdentity()
        try { return MessageDigest.getInstance("SHA-256").digest(identity.getCertificate().encoded).joinToString("") { "%02x".format(it) } }
        finally { runCatching { identity.disconnect() } }
    }
    @Test fun seed() {
        emulator()
        val port=InstrumentationRegistry.getArguments().getString("recovery_port")!!.toInt()
        require(port in 1..65535)
        val ui=instrument.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        for(permission in listOf("android.permission.RECORD_AUDIO")+(if(Build.VERSION.SDK_INT>=33) listOf("android.permission.POST_NOTIFICATIONS") else emptyList()))
            ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("pm grant ${context.packageName} $permission")).use { it.readBytes() }
        context.getSharedPreferences("pal",0).edit().putBoolean("enabled",true)
            .putString("token",TOKEN).putString("channel.token",TOKEN)
            .putString("channel.url","ws://127.0.0.1:$port/v1/channel")
            .putString("acceptance.identity.sha256",fingerprint()).commit()
        VoiceSettings(context).speaker(SpeakerPolicy.Off);VoiceSettings(context).recording(true)
        TailnetRecovery(context).enabled(true)
        assertEquals(TailnetRequest.UNAVAILABLE,TailnetRecovery(context).request())
        instrument.startActivitySync(Intent(context,MainActivity::class.java).putExtra("open_settings",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val end=SystemClock.elapsedRealtime()+20000
        while(VoiceService.phase.value !is VoicePhase.Listening) {
            check(SystemClock.elapsedRealtime()<end) { voiceLabel(VoiceService.phase.value) };Thread.sleep(50)
        }
        assertTrue(VoiceSettings(context).read().recording)
    }
    @Test fun verifyIdentityAfterReboot() {
        emulator()
        assertEquals(context.getSharedPreferences("pal",0).getString("acceptance.identity.sha256",null),fingerprint())
        assertTrue(VoiceSettings(context).read().recording)
        assertEquals(TOKEN,context.getSharedPreferences("pal",0).getString("channel.token",null))
        assertTrue(TailnetRecovery(context).enabled())
    }
    companion object { const val TOKEN="disposable-emulator-fixture-not-a-user-credential" }
}
