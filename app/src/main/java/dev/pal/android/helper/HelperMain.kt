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
                display=context.getSystemService(DisplayManager::class.java).createVirtualDisplay("Pal desktop",width,height,dpi,surface,flags)
                val id=display!!.display.displayId
                val wm=Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
                wm.javaClass.getMethod("setDisplayImePolicy",Int::class.java,Int::class.java).invoke(wm,id,0)
                return id
            }
            override fun shutdown() { check();display?.release();display=null;Handler(Looper.getMainLooper()).post { kotlin.system.exitProcess(0) } }
            override fun releaseDisplay() { check(); display?.release();display=null }
            fun own(id:Int) { check();check(display?.display?.displayId==id) }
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
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),ActivityOptions.makeBasic().apply { launchDisplayId=displayId }.toBundle())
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
        val response=context.contentResolver.call(Uri.parse("content://$pkg.helper"),"attach",null,Bundle().apply {
            putString("nonce",nonce);putBinder("shell",service)
        }) ?: return
        val owner=response.getBinder("owner") ?: return
        owner.linkToDeath({ service.display?.release(); kotlin.system.exitProcess(0) },0)
        Looper.loop()
    }
}
