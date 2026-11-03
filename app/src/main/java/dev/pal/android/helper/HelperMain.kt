// SPDX-License-Identifier: MIT
package dev.pal.android.helper

import android.hardware.display.VirtualDisplay
import android.os.*
import android.view.Surface

/** A single owned background surface; every operation checks the bound app UID. */
object HelperMain {
    @JvmStatic fun main(args:Array<String>) {
        require(Process.myUid()==ShellPlatform.UID && args.size==2)
        val pkg=args[0];val uid=args[1].toInt()
        val nonce=System.`in`.bufferedReader().readLine() ?: return
        require(nonce.matches(Regex("[0-9a-f]{64}")))
        Looper.prepareMainLooper()
        val platform=ShellPlatform(uid/100000)
        val service=object:IPalShell.Stub() {
            var surface:VirtualDisplay?=null
            fun authorized() { check(Binder.getCallingUid()==uid) }
            fun owned(id:Int) { authorized();check(id>0 && surface?.display?.displayId==id) }
            @Synchronized @android.annotation.SuppressLint("WrongConstant")
            override fun createDisplay(output:Surface,width:Int,height:Int,dpi:Int):Int {
                authorized();require(width in 320..2400 && height in 320..4000 && dpi in 120..640)
                surface?.release();surface=null
                var flags=(1 shl 0) or (1 shl 3) or (1 shl 6) or (1 shl 7) or (1 shl 8)
                if(Build.VERSION.SDK_INT>=33) flags=flags or (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 13)
                if(Build.VERSION.SDK_INT>=34) flags=flags or (1 shl 14) or (1 shl 16)
                val created=platform.displays.createVirtualDisplay("Pal workspace",width,height,dpi,output,flags)
                try { platform.isolateIme(created.display.displayId) }
                catch(e:Exception) {
                    if(Build.VERSION.SDK_INT>=34) { created.release();throw e }
                    android.util.Log.w("PalHelper","Compatibility IME policy unavailable",e)
                }
                surface=created;return created.display.displayId
            }
            @Synchronized override fun releaseDisplay() { authorized();surface?.release();surface=null }
            @Synchronized override fun gesture(id:Int,x1:Int,y1:Int,x2:Int,y2:Int,duration:Long):Boolean { owned(id);return platform.input.gesture(id,x1,y1,x2,y2,duration) }
            @Synchronized override fun key(id:Int,code:Int):Boolean { owned(id);require(code==android.view.KeyEvent.KEYCODE_BACK);return platform.input.back(id) }
            @Synchronized override fun launch(id:Int,packageName:String,component:String) { owned(id);platform.tasks.launch(id,packageName,component) }
            @Synchronized override fun topTask(id:Int):Int { authorized();require(id==0 || id==surface?.display?.displayId);return platform.tasks.top(id) }
            @Synchronized override fun moveTask(task:Int,id:Int) { authorized();require(id==0 || id==surface?.display?.displayId);platform.tasks.move(task,id) }
            @Synchronized override fun wake(id:Int):Boolean { owned(id);return platform.wake(id) }
            @Synchronized override fun isOnMainScreen(packageName:String):Boolean { authorized();check(surface!=null);return platform.tasks.isOnMainScreen(packageName) }
            @Synchronized override fun editorOwnership(id:Int,packageName:String):Int { owned(id);return platform.tasks.editorOwnership(id,packageName) }
            @Synchronized override fun topActivity(id:Int):android.content.ComponentName? { owned(id);return platform.tasks.topActivity(id) }
            @Synchronized override fun pasteText(id:Int,packageName:String,text:String) {
                owned(id)
                platform.clipboard.paste(text,{ platform.tasks.requirePasteTarget(id,packageName) },{ platform.input.paste(id) })
            }
            @Synchronized override fun shutdown() { authorized();surface?.release();surface=null;Handler(Looper.getMainLooper()).post { kotlin.system.exitProcess(0) } }
        }
        val response=try { handoff(platform,pkg,uid,nonce,service) } catch(e:Exception) { android.util.Log.e("PalHelper","Authenticated handoff failed",e);return } ?: return
        val owner=response.getBinder("owner") ?: return
        owner.linkToDeath({ service.surface?.release();kotlin.system.exitProcess(0) },0)
        Looper.loop()
    }
    private fun handoff(platform:ShellPlatform,pkg:String,uid:Int,nonce:String,service:IPalShell):Bundle? {
        val authority="$pkg.helper"
        val info=platform.context.packageManager.resolveContentProvider(authority,0) ?: error("Owner provider is missing")
        check(info.packageName==pkg && info.applicationInfo.uid==uid)
        val request=Bundle().apply { putString("nonce",nonce);putBinder("shell",service.asBinder()) }
        return ShellProviderGateway(platform).attach(authority,request)
    }
}
