package dev.pal.android

import org.junit.Assert.*
import org.junit.Test

class RecoveryTest {
    @Test fun oldMaintenanceCleanupCannotResumeAnotherOwnersMicrophone() {
        val enrollment=AudioMaintenance.acquire(AudioOwner.ENROLLMENT)
        val importer=AudioMaintenance.acquire(AudioOwner.MODEL_IMPORT)
        try {
            enrollment.close();enrollment.close()
            assertEquals(setOf(AudioOwner.MODEL_IMPORT),AudioMaintenance.owners.value)
            assertEquals(VoiceRecovery.PAUSED,voiceRecovery(true,AudioMaintenance.owners.value.isNotEmpty(),VoicePhase.Disabled))
        } finally { enrollment.close();importer.close() }
        assertTrue(AudioMaintenance.owners.value.isEmpty())
        assertEquals(VoiceRecovery.OPEN_APP,voiceRecovery(true,false,VoicePhase.Disabled))
    }
    @Test fun twoWizardsMustBothFinishBeforeInputCanResume() {
        val first=AudioMaintenance.acquire(AudioOwner.ENROLLMENT)
        val second=AudioMaintenance.acquire(AudioOwner.ENROLLMENT)
        try { first.close();assertEquals(setOf(AudioOwner.ENROLLMENT),AudioMaintenance.owners.value) }
        finally { first.close();second.close() }
        assertTrue(AudioMaintenance.owners.value.isEmpty())
    }
    @Test fun disabledInputRemainsOffAfterMaintenanceAndRestart() {
        for(phase in listOf(VoicePhase.Disabled,VoicePhase.Preparing,VoicePhase.Failed("test"))) {
            assertEquals(VoiceRecovery.OFF,voiceRecovery(false,false,phase))
            assertEquals(VoiceRecovery.OFF,voiceRecovery(false,true,phase))
        }
    }
    @Test fun configuredButUnboundAccessibilityCannotReportReady() {
        val recovery=AccessibilityRecovery()
        assertEquals(AccessibilityHealth.CONNECTING,recovery.observe(true,false,100))
        assertEquals(AccessibilityHealth.RECONNECT,recovery.observe(true,false,5100))
        assertFalse(PhoneReadiness(true,AccessibilityHealth.RECONNECT,VoiceRecovery.OFF).caption.contains("已就绪"))
        assertEquals(AccessibilityHealth.READY,recovery.observe(true,true,6000))
        assertEquals(AccessibilityHealth.CONNECTING,recovery.observe(true,false,6100))
        assertEquals(AccessibilityHealth.DISABLED,recovery.observe(false,false,12000))
    }
    @Test fun bootRecoveryIsActionableAndMicDenialDoesNotClaimListening() {
        val ready=AccessibilityHealth.READY
        assertTrue(PhoneReadiness(true,ready,VoiceRecovery.OPEN_APP).caption.contains("点开 Pal"))
        assertEquals(VoiceRecovery.BLOCKED,voiceRecovery(true,false,VoicePhase.Silenced))
        assertEquals(VoiceRecovery.BLOCKED,voiceRecovery(true,false,VoicePhase.Failed("permission")))
        assertEquals(VoiceRecovery.ACTIVE,voiceRecovery(true,false,VoicePhase.Listening()))
    }
}
