// SPDX-License-Identifier: MIT
package dev.pal.android.helper

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent

/** Reflection is resolved once. Each gesture owns its reusable pointer storage. */
@android.annotation.SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class DisplayInput {
    private val type=runCatching { Class.forName("android.hardware.input.InputManagerGlobal") }.getOrElse { Class.forName("android.hardware.input.InputManager") }
    private val manager=type.getMethod("getInstance").call(null)
    private val inject=type.getMethod("injectInputEvent",InputEvent::class.java,Int::class.java)
    private val setDisplay=InputEvent::class.java.getMethod("setDisplayId",Int::class.java)
    private fun send(display:Int,event:InputEvent,wait:Boolean=false):Boolean {
        require(display>0);setDisplay.call(event,display);return inject.call(manager,event,if(wait) 2 else 0) as Boolean
    }
    fun paste(display:Int) {
        val down=SystemClock.uptimeMillis()
        pasteChord { action,code,meta ->
            send(display,KeyEvent(down,SystemClock.uptimeMillis(),action,code,0,meta,android.view.KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,InputDevice.SOURCE_KEYBOARD),true)
        }
    }
    fun back(display:Int):Boolean {
        val down=SystemClock.uptimeMillis()
        val pressed=send(display,KeyEvent(down,down,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BACK,0))
        val released=send(display,KeyEvent(down,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,KeyEvent.KEYCODE_BACK,0))
        return pressed && released
    }
    fun gesture(display:Int,x1:Int,y1:Int,x2:Int,y2:Int,duration:Long):Boolean {
        require(duration in 1..2000)
        val pointer=arrayOf(MotionEvent.PointerProperties().apply { id=0;toolType=MotionEvent.TOOL_TYPE_FINGER })
        val coordinates=arrayOf(MotionEvent.PointerCoords().apply { pressure=1f;size=1f })
        val down=SystemClock.uptimeMillis()
        fun emit(action:Int,x:Float,y:Float):Boolean {
            coordinates[0].x=x;coordinates[0].y=y
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,1,pointer,coordinates,0,0,1f,1f,0,0,InputDevice.SOURCE_TOUCHSCREEN,0)
            return try { send(display,event) } finally { event.recycle() }
        }
        if(!emit(MotionEvent.ACTION_DOWN,x1.toFloat(),y1.toFloat())) return false
        var accepted=true
        try {
            val frames=maxOf(1,(duration/16).toInt())
            for(i in 1 until frames) {
                val wait=down+duration*i/frames-SystemClock.uptimeMillis();if(wait>0) Thread.sleep(wait)
                val t=i.toFloat()/frames;val eased=t*t*(3-2*t)
                if(!emit(MotionEvent.ACTION_MOVE,x1+(x2-x1)*eased,y1+(y2-y1)*eased)) { accepted=false;break }
            }
            val wait=down+duration-SystemClock.uptimeMillis();if(wait>0) Thread.sleep(wait)
        } finally { accepted=emit(MotionEvent.ACTION_UP,x2.toFloat(),y2.toFloat()) && accepted }
        return accepted
    }
}
