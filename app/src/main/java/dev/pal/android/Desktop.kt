// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.Context
import dev.pal.android.control.*
import dev.pal.android.helper.*

/** The sole workspace state owns its resources; pause/generation/owner cannot disagree. */
class Desktop(private val context:Context) {
    private data class Session(val shell:IPalShell,val display:DesktopDisplay,val epoch:Epoch)
    private sealed interface State {
        data object Dormant:State
        data class Running(val session:Session):State
        data class Human(val session:Session,val task:Int):State
    }
    private var state:State=State.Dormant
    private var sequence=0L
    private fun session()=when(val s=state) { State.Dormant->null;is State.Running->s.session;is State.Human->s.session }
    val display:DesktopDisplay? @Synchronized get()=session()?.display
    val paused:Boolean @Synchronized get()=state is State.Human
    @Synchronized fun ensure() {
        val owner=HelperProvider.shell
        if(owner==null) { close();throw ControlFailure(FaultCode.NO_HELPER,"请完成本机无线 ADB 配对") }
        val old=session()
        if(old!=null && old.shell===owner && owner.asBinder().isBinderAlive) return
        close()
        val created=DesktopDisplay(owner,1080,1920,320)
        try { owner.launch(created.displayId,context.packageName,"dev.pal.android.WorkspaceHomeActivity") }
        catch(e:Exception) { created.close();throw e }
        state=State.Running(Session(owner,created,Epoch(++sequence)))
    }
    @Synchronized fun capture():Workspace {
        val current=when(val s=state) {
            State.Dormant->throw ControlFailure(FaultCode.NO_HELPER,"后台桌面尚未就绪")
            is State.Human->throw ControlFailure(FaultCode.HUMAN_TAKEOVER,"桌面正由人操作")
            is State.Running->s.session
        }
        if(current.shell.wake(current.display.displayId)) {
            // Power state precedes the accessibility window publication. Wait
            // only after a real wake, so an idle model turn cannot yield a
            // stale empty snapshot of an app that is already on this display.
            val until=android.os.SystemClock.uptimeMillis()+1000
            while(ControlAccessibilityService.instance?.windowsOnAllDisplays?.get(current.display.displayId).orEmpty().none { it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION } && android.os.SystemClock.uptimeMillis()<until)
                android.os.SystemClock.sleep(20)
        }
        return object:Workspace {
            override val displayId=DisplayId.background(current.display.displayId)
            override val epoch=current.epoch
            override val viewport=Viewport(current.display.width,current.display.height)
            override fun checkAlive() { synchronized(this@Desktop) {
                val active=state
                if(active is State.Human) throw ControlFailure(FaultCode.HUMAN_TAKEOVER,"桌面正由人操作")
                if(active !is State.Running || active.session!==current || HelperProvider.shell!==current.shell || !current.shell.asBinder().isBinderAlive)
                    throw ControlFailure(FaultCode.WORKSPACE_LOST,"后台桌面的生命周期已经结束，请重新观察")
            } }
            override fun launch(packageName:String) {
                checkAlive()
                if(packageName==context.packageName) { home();return }
                val human=ControlAccessibilityService.instance?.windowsOnAllDisplays?.get(0).orEmpty()
                if(human.any { it.root?.packageName?.toString()==packageName }) throw ControlFailure(FaultCode.APP_ON_MAIN_SCREEN,"应用正在主屏显示，请先关闭或明确交接")
                current.shell.launch(displayId.value,packageName,"")
            }
            override fun home() { checkAlive();current.shell.launch(displayId.value,context.packageName,"dev.pal.android.WorkspaceHomeActivity") }
            override fun back():Boolean { checkAlive();return current.shell.key(displayId.value,android.view.KeyEvent.KEYCODE_BACK) }
            override fun gesture(x1:Int,y1:Int,x2:Int,y2:Int,durationMs:Long):Boolean { checkAlive();return current.shell.gesture(displayId.value,x1,y1,x2,y2,durationMs) }
        }
    }
    /** Caller holds the same Controller exclusive gate used by RPC batches. */
    @Synchronized fun takeOver() {
        val active=state as? State.Running ?: throw ControlFailure(FaultCode.HUMAN_TAKEOVER,"当前没有可交接的后台应用")
        val task=active.session.shell.topTask(active.session.display.displayId)
        require(task>=0) { "后台桌面没有可接管的任务" }
        state=State.Human(active.session,task)
        // On an ambiguous Binder failure remain paused with the exact task lease retained.
        active.session.shell.moveTask(task,0)
    }
    @Synchronized fun returnControl() {
        val human=state as? State.Human ?: return
        check(HelperProvider.shell===human.session.shell) { "提权进程已更换，请等待桌面恢复" }
        human.session.shell.moveTask(human.task,human.session.display.displayId)
        state=State.Running(human.session)
    }
    @Synchronized fun close() { val old=session();state=State.Dormant;old?.display?.close() }
}
