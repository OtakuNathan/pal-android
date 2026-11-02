// SPDX-License-Identifier: MIT
package dev.pal.android

import kotlin.math.sin

/** Same persistent-state motion parameters as desktop's pal-svg-avatar.js. */
data class AvatarPose(val bodyY:Float,val headTilt:Float,val closedEyes:Boolean,val surprised:Boolean,val thought:Boolean,val sleeping:Boolean) {
    companion object {
        fun at(mode:PalMode,elapsed:Float,clock:Float,reduced:Boolean=false):AvatarPose {
            val phase=if(reduced) 0f else clock
            val x=if(reduced) 1f else (elapsed/.45f).coerceIn(0f,1f)
            val settle=x*x*(3-2*x)
            val blinkPhase=phase%4.9f
            val blink=!reduced && blinkPhase>4.66f && sin((blinkPhase-4.66f)/.24f*Math.PI)>.65
            val sleeping=mode==PalMode.SLEEPING
            val thinking=mode==PalMode.THINKING
            return AvatarPose(-sin(phase*1.3f)*.8f,
                if(sleeping) 7*settle else if(thinking) (-5+sin(phase*.7f))*settle else 0f,
                sleeping || blink,mode==PalMode.ERROR,thinking || mode==PalMode.WORKING,sleeping)
        }
    }
}
