// SPDX-License-Identifier: MIT
package dev.pal.android

import kotlin.math.*

/** Persistent-state rig from the runtime-selected pal-raster animation. */
data class AvatarPose(val breathingScale:Float,val eyeOpen:Float,val lookX:Float,val lookY:Float,
    val shoulder:Float,val elbow:Float,val wrist:Float,val scratch:Boolean) {
    companion object {
        private fun ease(t:Float)=t.coerceIn(0f,1f).let { it*it*(3-2*it) }
        fun at(mode:PalMode,elapsed:Float,clock:Float,reduced:Boolean=false):AvatarPose {
            val age=elapsed*1000;val thinking=mode==PalMode.THINKING
            val scratch=thinking && age<4200 && !reduced
            fun ramp(start:Float,end:Float)=ease((age-start)/(end-start))
            val fold=if(scratch) ramp(0f,600f)*(1-ramp(3650f,4200f)) else 0f
            val lift=if(scratch) ramp(250f,950f)*(1-ramp(3100f,3750f)) else 0f
            val contact=if(scratch) ramp(950f,1150f)*(1-ramp(2850f,3100f)) else 0f
            val blink=(clock%4.9f)*1000-4585
            val open=if(reduced || blink<0) 1f else when { blink<100->1-ease(blink/100);blink<135->0f;else->ease((blink-135)/180) }
            val look=if(reduced) 1f else ease(age/700)
            return AvatarPose(if(reduced) 1f else 1+.002f-.002f*cos(clock*(2*Math.PI/4.8)).toFloat(),
                if(mode==PalMode.SLEEPING) 0f else open*(if(thinking) .72f else 1f),
                if(thinking && !reduced) 7*sin(age/650)*look else 0f,if(thinking) -10*look else 0f,
                65*lift,120*fold+5*sin(max(0f,age-1150)*Math.PI/360).toFloat()*contact,-10*fold,scratch)
        }
    }
}
