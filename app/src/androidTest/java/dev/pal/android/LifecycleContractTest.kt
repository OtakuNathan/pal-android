package dev.pal.android

import android.app.Activity
import android.app.UiAutomation
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.widget.Button
import android.view.View
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LifecycleContractTest {
    private val instrument get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrument.targetContext
    private fun emulator() { assumeTrue("Uses disposable emulator voice settings",Build.HARDWARE in setOf("ranchu","goldfish")) }
    private fun shell(command:String):String {
        val ui=instrument.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        return ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).bufferedReader().use { it.readText() }.trim()
    }
    private fun eventually(message:String,condition:()->Boolean) {
        val until=SystemClock.elapsedRealtime()+20000
        while(!condition()) { check(SystemClock.elapsedRealtime()<until) { message };Thread.sleep(50) }
    }
    private fun close(main:Activity,child:Activity?=null) {
        VoiceSettings(context).recording(false)
        instrument.runOnMainSync { child?.finish();main.finish() }
        context.stopService(Intent(context,VoiceService::class.java));context.stopService(Intent(context,HostService::class.java))
        eventually("audio owner did not close") { AudioMaintenance.owners.value.isEmpty() && AudioOwnership.owner.value==null && HostService.instance==null }
        instrument.runOnMainSync { }
        context.getSharedPreferences("pal",0).edit().putBoolean("enabled",false).commit()
    }
    @Test fun cancelWizardRestoresThePersistedChoiceAndListening() {
        emulator();shell("pm grant ${context.packageName} android.permission.RECORD_AUDIO")
        val settings=VoiceSettings(context);settings.recording(false)
        val main=instrument.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        var wizard:Activity?=null
        try {
            settings.recording(true)
            wizard=instrument.startActivitySync(Intent(context,VoiceWizardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            eventually("wizard did not acquire maintenance") { AudioOwner.ENROLLMENT in AudioMaintenance.owners.value }
            assertTrue(settings.read().recording)
            instrument.runOnMainSync { checkNotNull(wizard).finish() }
            eventually("cancel did not restore listening") { VoiceService.phase.value is VoicePhase.Listening }
            assertTrue(settings.read().recording)
        } finally { close(main,wizard) }
    }
    @Test fun cancelWizardKeepsDisabledInputOff() {
        emulator();val settings=VoiceSettings(context);settings.recording(false)
        val main=instrument.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        var wizard:Activity?=null
        try {
            wizard=instrument.startActivitySync(Intent(context,VoiceWizardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            eventually("wizard did not pause") { AudioMaintenance.owners.value.isNotEmpty() }
            instrument.runOnMainSync { checkNotNull(wizard).finish() }
            eventually("wizard pause leaked") { AudioMaintenance.owners.value.isEmpty() }
            assertFalse(settings.read().recording);assertFalse(VoiceService.phase.value is VoicePhase.Listening)
        } finally { close(main,wizard) }
    }
    private fun button(view:View,text:String):Button? {
        if(view is Button && view.text.toString()==text) return view
        if(view is ViewGroup) for(i in 0 until view.childCount) button(view.getChildAt(i),text)?.let { return it }
        return null
    }
    @Test fun cancellingTheModelPickerDoesNotDisableVoiceIntent() {
        emulator();shell("pm grant ${context.packageName} android.permission.RECORD_AUDIO")
        val settings=VoiceSettings(context);settings.recording(false)
        val main=instrument.startActivitySync(Intent(context,MainActivity::class.java).putExtra("open_settings",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        try {
            settings.recording(true)
            instrument.runOnMainSync { checkNotNull(button(main.window.decorView,"更换语音模型（高级）")).performClick() }
            eventually("picker did not pause input") { AudioOwner.MODEL_IMPORT in AudioMaintenance.owners.value }
            assertTrue(settings.read().recording)
            eventually("document picker did not open") {
                instrument.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).rootInActiveWindow?.packageName?.toString()?.contains("documentsui")==true
            }
            shell("input keyevent 4")
            eventually("picker cancellation did not restore listening") { AudioMaintenance.owners.value.isEmpty() && VoiceService.phase.value is VoicePhase.Listening }
            assertTrue(settings.read().recording)
        } finally { close(main) }
    }
}
