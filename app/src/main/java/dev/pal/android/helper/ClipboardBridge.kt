// SPDX-License-Identifier: MIT
package dev.pal.android.helper

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.os.IBinder
import android.os.PersistableBundle
import android.os.SystemClock
import java.util.UUID

/** Cached Binder contracts; avoids OEM ClipboardManager calls into app providers. */
@android.annotation.SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class ClipboardBridge(private val context:Context,private val user:Int) {
    private val service=Class.forName("android.content.IClipboard\$Stub").getMethod("asInterface",IBinder::class.java)
        .call(null,Class.forName("android.os.ServiceManager").getMethod("getService",String::class.java).call(null,"clipboard"))!!
    private val string=String::class.java
    private val integer=Int::class.javaPrimitiveType!!
    private val boolean=Boolean::class.javaPrimitiveType!!
    // Known AOSP scope signatures and the observed Vivo 36 variant. No inferred arguments.
    private val scopeTypes=listOf(arrayOf(string,string,integer,integer),arrayOf(string,string,integer),arrayOf(string,integer))
        .firstOrNull { types->runCatching { service.javaClass.getMethod("clearPrimaryClip",*types) }.isSuccess }
        ?: error("Unsupported clipboard scope contract")
    private fun scope():Array<Any?> = when(scopeTypes.size) {
        4->arrayOf(ShellPlatform.PACKAGE,null,user,0)
        3->arrayOf(ShellPlatform.PACKAGE,null,user)
        else->arrayOf(ShellPlatform.PACKAGE,user)
    }
    private val read=runCatching { service.javaClass.getMethod("getPrimaryClip",*scopeTypes) }.getOrNull()
    private val vivoRead=if(read==null) service.javaClass.getMethod("getPrimaryClip",string,string,string,string,integer,integer,boolean) else null
    private val write=runCatching { service.javaClass.getMethod("setPrimaryClip",ClipData::class.java,*scopeTypes) }.getOrNull()
    private val vivoWrite=if(write==null) service.javaClass.getMethod("setPrimaryClip",ClipData::class.java,string,string,integer,integer,boolean) else null
    private val clear=service.javaClass.getMethod("clearPrimaryClip",*scopeTypes)
    private val present=service.javaClass.getMethod("hasPrimaryClip",*scopeTypes)
    private val description=service.javaClass.getMethod("getPrimaryClipDescription",*scopeTypes)
    private fun read():ClipData? = (read?.call(service,*scope())
        ?: if(read==null) vivoRead!!.call(service,ShellPlatform.PACKAGE,"Shell","Pal clipboard paste",null,user,0,false) else null) as? ClipData
    private fun put(value:ClipData?) {
        if(value==null) { clear.call(service,*scope());return }
        if(write!=null) write.call(service,value,*scope())
        else vivoWrite!!.call(service,value,ShellPlatform.PACKAGE,null,user,0,false)
    }
    fun paste(text:String,checkTarget:()->Unit,dispatch:()->Unit) {
        require(text.length in 1..16384)
        check(context.checkSelfPermission("android.permission.READ_CLIPBOARD_IN_BACKGROUND")==android.content.pm.PackageManager.PERMISSION_GRANTED) { "Shell clipboard read permission is unavailable" }
        check(!context.getSystemService(KeyguardManager::class.java).isDeviceLocked) { "Clipboard paste requires an unlocked phone" }
        checkTarget()
        val marker="Pal paste "+UUID.randomUUID()
        val clip=ClipData.newPlainText(marker,text)
        clip.description.extras=PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE",true) }
        val slot=object:ClipboardSlot<ClipData> {
            override fun read()=this@ClipboardBridge.read()
            override fun present()=this@ClipboardBridge.present.call(service,*scope()) as Boolean
            override fun described()=description.call(service,*scope()) is ClipDescription
            override fun put(value:ClipData?)=this@ClipboardBridge.put(value)
            override fun ours(value:ClipData)=value.description.label?.toString()==marker && value.itemCount==1 && value.getItemAt(0).text?.toString()==text
        }
        withPasteClipboard(slot,clip) {
            checkTarget()
            dispatch()
            // Injection waits for delivery; allow short deferred clipboard reads too.
            SystemClock.sleep(600)
        }
    }
}
