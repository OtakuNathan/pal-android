package dev.pal.android

import org.junit.Assert.*
import org.junit.Test

class AvatarPoseTest {
    @Test fun persistentStatesUseTheRuntimeRasterRig() {
        val standby=AvatarPose.at(PalMode.STANDBY,1f,0f)
        val thinking=AvatarPose.at(PalMode.THINKING,1f,0f)
        val working=AvatarPose.at(PalMode.WORKING,1f,0f)
        val sleeping=AvatarPose.at(PalMode.SLEEPING,1f,0f)
        assertEquals(1f,standby.eyeOpen,0f);assertFalse(standby.scratch)
        assertEquals(.72f,thinking.eyeOpen,0f);assertEquals(-10f,thinking.lookY,0f);assertTrue(thinking.scratch)
        assertEquals(65f,thinking.shoulder,0f);assertEquals(-10f,thinking.wrist,0f)
        assertEquals(1f,working.eyeOpen,0f);assertFalse(working.scratch)
        assertEquals(0f,sleeping.eyeOpen,0f)
        assertFalse(AvatarPose.at(PalMode.THINKING,5f,0f).scratch)
    }
    @Test fun blinkingDoesNotChangeSleepAndReducedMotionKeepsASettledPose() {
        assertEquals(1f,AvatarPose.at(PalMode.STANDBY,1f,0f).eyeOpen,0f)
        assertEquals(0f,AvatarPose.at(PalMode.STANDBY,1f,4.70f).eyeOpen,0f)
        val fixed=AvatarPose.at(PalMode.THINKING,0f,4.78f,true)
        assertEquals(.72f,fixed.eyeOpen,0f);assertEquals(1f,fixed.breathingScale,0f);assertFalse(fixed.scratch)
        assertEquals(0f,AvatarPose.at(PalMode.SLEEPING,0f,0f,true).eyeOpen,0f)
    }
}
