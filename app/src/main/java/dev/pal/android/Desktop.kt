package dev.pal.android

import android.content.Context
import dev.pal.android.control.*
import dev.pal.android.helper.*

class Desktop(private val context:Context) {
    @Volatile var display:AgentDisplay?=null;private set
    @Volatile var paused=false;private set
    private var generation=0L
    private var displayOwner:IPalShell?=null
    @Volatile var handedTask=-1
    @Volatile var handedDisplay=-1
    @Synchronized fun ensure() {
        if(HelperProvider.shell==null) { display?.release();display=null;throw ControlFailure("NO_HELPER","Pair wireless debugging to start Pal desktop") }
        val owner=HelperProvider.shell!!
        if(display!=null && displayOwner!==owner) { display?.release();display=null;displayOwner=null;generation++ }
        if(display==null) {
            display=AgentDisplay(owner,1080,1920,320);displayOwner=owner;generation++
            HelperProvider.shell!!.launch(display!!.displayId,context.packageName,"dev.pal.android.WorkspaceHomeActivity")
        }
    }
    @Synchronized fun capture():Workspace {
        val owner=displayOwner ?: throw ControlFailure("NO_HELPER","Pal desktop is not initialized; check device readiness")
        val current=display ?: throw ControlFailure("WORKSPACE_STARTING","Desktop initialization is pending")
        val epoch=generation
        return object:Workspace {
            override val displayId=current.displayId
            override val generation=epoch
            override val width=current.width
            override val height=current.height
            override fun checkAlive() {
                if(paused) throw ControlFailure("HUMAN_TAKEOVER","Desktop is paused for human control")
                if(display!==current || HelperProvider.shell!==owner || !owner.asBinder().isBinderAlive)
                    throw ControlFailure("WORKSPACE_LOST","Desktop lifetime ended; observe after recovery")
            }
            override fun launch(packageName:String) {
                checkAlive()
                if(packageName==context.packageName) { home();return }
                val main=ControlAccessibilityService.instance?.windowsOnAllDisplays?.get(0).orEmpty()
                if(packageName!=context.packageName && main.any { it.root?.packageName?.toString()==packageName })
                    throw ControlFailure("APP_ON_MAIN_SCREEN","App is visible on the human screen; close or explicitly hand it over")
                owner.launch(displayId,packageName,"")
            }
            override fun home() { checkAlive();owner.launch(displayId,context.packageName,"dev.pal.android.WorkspaceHomeActivity") }
            override fun gesture(x1:Int,y1:Int,x2:Int,y2:Int,duration:Long):Boolean { checkAlive();return owner.gesture(displayId,x1,y1,x2,y2,duration) }
            override fun back():Boolean { checkAlive();return owner.key(displayId,android.view.KeyEvent.KEYCODE_BACK) }
        }
    }
    fun pause() { paused=true }
    fun resume() { paused=false }
    @Synchronized fun close() { display?.release();display=null;displayOwner=null;generation++ }
}
