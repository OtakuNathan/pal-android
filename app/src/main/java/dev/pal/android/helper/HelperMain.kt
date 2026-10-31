package dev.pal.android.helper

import android.app.ActivityOptions
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.net.Uri
import android.os.*
import android.view.*

/** Shell-only privilege boundary, adapted from Mika's virtual display mechanism. */
object HelperMain {
    @JvmStatic fun main(args:Array<String>) {
        require(Process.myUid()==2000)
        val pkg=args[0]; val uid=args[1].toInt()
        val nonce=System.`in`.bufferedReader().readLine() ?: return
        Looper.prepareMainLooper()
        val context=ShellContext.create()
        val service=object:IPalShell.Stub() {
            var display:VirtualDisplay?=null
            fun check() { check(Binder.getCallingUid()==uid) }
            @android.annotation.SuppressLint("WrongConstant") // Includes AOSP shell-only display flags.
            override fun createDisplay(surface:Surface,width:Int,height:Int,dpi:Int):Int {
                check(); require(width in 320..2400 && height in 320..4000 && dpi in 120..640)
                display?.release()
                var flags=(1 shl 0) or (1 shl 3) or (1 shl 6) or (1 shl 7) or (1 shl 8)
                if(Build.VERSION.SDK_INT>=33) flags=flags or (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 13)
                if(Build.VERSION.SDK_INT>=34) flags=flags or (1 shl 14) or (1 shl 16)
                val manager=DisplayManager::class.java.getDeclaredConstructor(android.content.Context::class.java).apply { isAccessible=true }.newInstance(context)
                display=manager.createVirtualDisplay("Pal desktop",width,height,dpi,surface,flags)
                val id=display!!.display.displayId
                val wm=Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
                try {
                    if(Build.VERSION.SDK_INT>=31) wm.javaClass.getMethod("setDisplayImePolicy",Int::class.java,Int::class.java).invoke(wm,id,0)
                    else wm.javaClass.getMethod("setShouldShowIme",Int::class.java,Boolean::class.java).invoke(wm,id,true)
                } catch(t:Throwable) {
                    if(Build.VERSION.SDK_INT>=34) { display?.release();display=null;throw t }
                    android.util.Log.w("PalHelper","IME isolation unavailable in compatibility mode",t)
                }
                return id
            }
            override fun shutdown() { check();display?.release();display=null;Handler(Looper.getMainLooper()).post { kotlin.system.exitProcess(0) } }
            override fun releaseDisplay() { check(); display?.release();display=null }
            fun own(id:Int) { check();check(display?.display?.displayId==id) }
            override fun gesture(displayId:Int,x1:Int,y1:Int,x2:Int,y2:Int,duration:Long):Boolean {
                own(displayId);require(duration in 1..2000)
                val type=runCatching { Class.forName("android.hardware.input.InputManagerGlobal") }.getOrElse { Class.forName("android.hardware.input.InputManager") }
                val manager=type.getMethod("getInstance").invoke(null)
                val inject=type.getMethod("injectInputEvent",InputEvent::class.java,Int::class.java)
                val down=SystemClock.uptimeMillis()
                fun event(action:Int,x:Float,y:Float):Boolean {
                    val properties=arrayOf(MotionEvent.PointerProperties().apply { id=0;toolType=MotionEvent.TOOL_TYPE_FINGER })
                    val coordinates=arrayOf(MotionEvent.PointerCoords().apply { this.x=x;this.y=y;pressure=1f;size=1f })
                    val motion=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,1,properties,coordinates,0,0,1f,1f,0,0,InputDevice.SOURCE_TOUCHSCREEN,0)
                    try {
                        motion.source=InputDevice.SOURCE_TOUCHSCREEN
                        InputEvent::class.java.getMethod("setDisplayId",Int::class.java).invoke(motion,displayId)
                        return inject.invoke(manager,motion,0) as Boolean
                    } finally { motion.recycle() }
                }
                if(!event(MotionEvent.ACTION_DOWN,x1.toFloat(),y1.toFloat())) return false
                var completed=true
                try {
                    val count=maxOf(2,(duration/16).toInt())
                    for(i in 1 until count) {
                        val fraction=i.toFloat()/count
                        val target=down+duration*i/count
                        val wait=target-SystemClock.uptimeMillis();if(wait>0) Thread.sleep(wait)
                        val ease=fraction*fraction*(3-2*fraction)
                        if(!event(MotionEvent.ACTION_MOVE,x1+(x2-x1)*ease,y1+(y2-y1)*ease)) { completed=false;break }
                    }
                    val wait=down+duration-SystemClock.uptimeMillis();if(wait>0) Thread.sleep(wait)
                } finally { completed=event(MotionEvent.ACTION_UP,x2.toFloat(),y2.toFloat()) && completed }
                return completed
            }
            override fun key(displayId:Int,code:Int):Boolean {
                own(displayId);require(code==KeyEvent.KEYCODE_BACK)
                val type=runCatching { Class.forName("android.hardware.input.InputManagerGlobal") }.getOrElse { Class.forName("android.hardware.input.InputManager") }
                val manager=type.getMethod("getInstance").invoke(null)
                var ok=true
                for(action in listOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)) {
                    val now=SystemClock.uptimeMillis();val event=KeyEvent(now,now,action,code,0)
                    InputEvent::class.java.getMethod("setDisplayId",Int::class.java).invoke(event,displayId)
                    ok=(type.getMethod("injectInputEvent",InputEvent::class.java,Int::class.java).invoke(manager,event,0) as Boolean) && ok
                }
                return ok
            }
            override fun launch(displayId:Int,packageName:String,component:String) {
                own(displayId)
                val intent=if(component.isEmpty()) context.packageManager.getLaunchIntentForPackage(packageName)
                    else Intent().setComponent(android.content.ComponentName(packageName,component))
                require(intent!=null) { "App has no launchable activity" }
                val componentName=intent.component?.flattenToString() ?: error("No resolved activity")
                val process=ProcessBuilder("/system/bin/am","start","--display",displayId.toString(),"-n",componentName).redirectErrorStream(true).start()
                if(!process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS)) { process.destroyForcibly();error("Activity launch timed out") }
                val output=process.inputStream.bufferedReader().readText()
                check(process.exitValue()==0 && !output.contains("Error:")) { output.take(4096) }
            }
            override fun topTask(displayId:Int):Int {
                check();require(displayId==0 || displayId==display?.display?.displayId)
                val atm=Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
                val methods=atm.javaClass.methods.filter { it.name=="getTasks" }
                val withDisplay=methods.firstOrNull { it.parameterTypes.size==4 }
                val tasks=(if(withDisplay!=null) withDisplay.invoke(atm,100,false,false,displayId)
                    else methods.first { it.parameterTypes.size==3 }.invoke(atm,100,false,false)) as List<*>
                val type=Class.forName("android.app.TaskInfo")
                val task=tasks.filterNotNull().firstOrNull { type.getField("displayId").getInt(it)==displayId } ?: return -1
                return type.getField("taskId").getInt(task)
            }
            override fun moveTask(taskId:Int,displayId:Int) {
                check();require(displayId==0 || displayId==display?.display?.displayId)
                val atm=Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
                atm.javaClass.getMethod("moveRootTaskToDisplay",Int::class.java,Int::class.java).invoke(atm,taskId,displayId)
            }
        }
        val response=try { handoff(pkg,uid,nonce,service) } catch(t:Throwable) {
            android.util.Log.e("PalHelper","Provider handoff failed",t);return
        } ?: return
        val owner=response.getBinder("owner") ?: return
        owner.linkToDeath({ service.display?.release(); kotlin.system.exitProcess(0) },0)
        Looper.loop()
    }
    private fun handoff(pkg:String,uid:Int,nonce:String,service:IPalShell):Bundle? {
        // A system Context's ContentResolver attributes calls to android/uid1000.
        // Use the shell-attributed provider path, as Mika does, for uid2000.
        val am=Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val lease=Binder();val authority="$pkg.helper";val user=uid/100000
        val holder=am.javaClass.getMethod("getContentProviderExternal",String::class.java,Int::class.java,IBinder::class.java,String::class.java)
            .invoke(am,authority,user,lease,"PalHelper") ?: return null
        try {
            val info=holder.javaClass.getField("info").get(holder) as android.content.pm.ProviderInfo
            check(info.packageName==pkg && info.applicationInfo.uid==uid)
            val provider=holder.javaClass.getField("provider").get(holder)!!
            val extras=Bundle().apply { putString("nonce",nonce);putBinder("shell",service.asBinder()) }
            if(Build.VERSION.SDK_INT>=31) {
                val method=provider.javaClass.methods.first { it.name=="call" && it.parameterTypes.size==5 && it.parameterTypes[0]==android.content.AttributionSource::class.java }
                val caller=android.content.AttributionSource.Builder(2000).setPackageName("com.android.shell").build()
                return method.invoke(provider,caller,authority,"attach",null,extras) as Bundle?
            }
            val method=provider.javaClass.methods.first { it.name=="call" && it.parameterTypes[0]==String::class.java && it.parameterTypes.size in 5..6 }
            return (if(method.parameterTypes.size==6) method.invoke(provider,"com.android.shell",null,authority,"attach",null,extras)
                else method.invoke(provider,"com.android.shell",authority,"attach",null,extras)) as Bundle?
        } finally {
            am.javaClass.getMethod("removeContentProviderExternalAsUser",String::class.java,IBinder::class.java,Int::class.java).invoke(am,authority,lease,user)
        }
    }
}
