package dev.pal.android

import org.junit.Assert.*
import org.junit.Test

class AvatarPoseTest {
    @Test fun persistentStatesUseTheDesktopSvgPoses() {
        val standby=AvatarPose.at(PalMode.STANDBY,1f,0f)
        val thinking=AvatarPose.at(PalMode.THINKING,1f,0f)
        val working=AvatarPose.at(PalMode.WORKING,1f,0f)
        val sleeping=AvatarPose.at(PalMode.SLEEPING,1f,0f)
        assertEquals(0f,standby.headTilt,0f);assertFalse(standby.thought)
        assertEquals(-5f,thinking.headTilt,0f);assertTrue(thinking.thought)
        assertEquals(0f,working.headTilt,0f);assertTrue(working.thought)
        assertEquals(7f,sleeping.headTilt,0f);assertTrue(sleeping.closedEyes);assertTrue(sleeping.sleeping)
        assertTrue(AvatarPose.at(PalMode.ERROR,1f,0f).surprised)
    }
    @Test fun blinkingDoesNotChangeSleepAndReducedMotionKeepsASettledPose() {
        assertFalse(AvatarPose.at(PalMode.STANDBY,1f,0f).closedEyes)
        assertTrue(AvatarPose.at(PalMode.STANDBY,1f,4.78f).closedEyes)
        val fixed=AvatarPose.at(PalMode.THINKING,0f,4.78f,true)
        assertFalse(fixed.closedEyes);assertEquals(0f,fixed.bodyY,0f);assertEquals(-5f,fixed.headTilt,0f)
        assertTrue(AvatarPose.at(PalMode.SLEEPING,0f,0f,true).closedEyes)
    }
}
