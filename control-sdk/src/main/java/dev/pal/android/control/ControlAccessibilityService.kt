// SPDX-License-Identifier: MIT
package dev.pal.android.control

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.ConcurrentHashMap

/** Owns Android node handles. They never cross the SDK's value contract. */
class ControlAccessibilityService:AccessibilityService() {
    companion object { @Volatile var instance:ControlAccessibilityService?=null;private set }
    internal data class Capture(val elements:List<Element>,val handles:Map<Int,AccessibilityNodeInfo>,val packageName:String,val truncated:Boolean) {
        @Suppress("DEPRECATION") fun release() { if(android.os.Build.VERSION.SDK_INT<33) handles.values.forEach { it.recycle() } }
    }
    private val changes=ConcurrentHashMap<Int,Long>()
    private val activities=ConcurrentHashMap<Int,Pair<String,String>>()
    override fun onServiceConnected() { instance=this }
    override fun onDestroy() { if(instance===this) instance=null;super.onDestroy() }
    override fun onUnbind(intent:android.content.Intent?):Boolean { if(instance===this) instance=null;return super.onUnbind(intent) }
    override fun onInterrupt() {}
    override fun onAccessibilityEvent(event:AccessibilityEvent) {
        changes[event.windowId]=android.os.SystemClock.elapsedRealtime()
        if(event.eventType!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg=event.packageName?.toString() ?: return
        val cls=event.className?.toString() ?: return
        if(runCatching { packageManager.getActivityInfo(android.content.ComponentName(pkg,cls),0) }.isFailure) return
        val windows=windowsOnAllDisplays
        for(i in 0 until windows.size()) if(windows.valueAt(i).any { it.id==event.windowId }) activities[windows.keyAt(i)]=pkg to cls
    }
    internal fun activity(display:DisplayId,pkg:String)=activities[display.value]?.takeIf { it.first==pkg }?.second.orEmpty()
    internal fun changedAt(display:DisplayId)=windowsOnAllDisplays[display.value].orEmpty().maxOfOrNull { changes[it.id] ?: 0 } ?: 0
    /** Power readiness precedes window publication; admission after wake waits for both. */
    fun awaitWindowAfterWake(display:DisplayId) {
        val started=android.os.SystemClock.elapsedRealtime()
        do {
            val now=android.os.SystemClock.elapsedRealtime()
            if(now-maxOf(started,changedAt(display))>=300 && windowsOnAllDisplays[display.value].orEmpty().any { it.type==AccessibilityWindowInfo.TYPE_APPLICATION && it.root!=null }) return
            android.os.SystemClock.sleep(20)
        } while(android.os.SystemClock.elapsedRealtime()-started<1500)
    }
    internal fun capture(display:DisplayId,all:Boolean):Capture {
        val items=ArrayList<Element>();val handles=HashMap<Int,AccessibilityNodeInfo>();var truncated=false;var pkg=""
        fun visit(node:AccessibilityNodeInfo,parent:Int?,depth:Int) {
            if(items.size>=10000 || depth>60) { truncated=true;@Suppress("DEPRECATION") if(android.os.Build.VERSION.SDK_INT<33) node.recycle();return }
            val index=items.size;val r=android.graphics.Rect();node.getBoundsInScreen(r)
            val password=node.isPassword
            items+=Element(index,parent,if(password) "[password]" else node.text?.toString().orEmpty(),
                if(password) "[password]" else node.contentDescription?.toString().orEmpty(),node.viewIdResourceName.orEmpty(),node.className?.toString().orEmpty(),
                Rect(r.left,r.top,r.right,r.bottom),node.isClickable,node.isEditable,password,node.isScrollable,node.isEnabled,node.isVisibleToUser,node.isChecked)
            handles[index]=node
            if(pkg.isEmpty()) pkg=node.packageName?.toString().orEmpty()
            for(child in 0 until node.childCount) {
                if(items.size>=10000) { truncated=true;break }
                val next=node.getChild(child)
                if(next==null) truncated=true else visit(next,index,depth+1)
            }
        }
        fun liveRoot(window:AccessibilityWindowInfo):AccessibilityNodeInfo? {
            val root=window.root ?: return null
            if(root.refresh()) return root
            @Suppress("DEPRECATION") if(android.os.Build.VERSION.SDK_INT<33) root.recycle()
            return null
        }
        val windows=windowsOnAllDisplays[display.value].orEmpty().sortedByDescending { it.layer }
        // App identity belongs to an application window, not a keyboard or
        // system overlay that happens to occupy a higher surface layer.
        val appWindow=windows.firstOrNull { it.type==AccessibilityWindowInfo.TYPE_APPLICATION }
        val appRoot=appWindow?.let(::liveRoot)
        pkg=appRoot?.packageName?.toString().orEmpty()
        for(window in windows) {
            if(!all && window.type!=AccessibilityWindowInfo.TYPE_APPLICATION && !window.isActive) continue
            // Read the app root once: a resume transition can replace it
            // between identity lookup and traversal of the same window.
            (if(window.id==appWindow?.id) appRoot else liveRoot(window))?.let { visit(it,null,0) }
        }
        return Capture(items,handles,pkg,truncated)
    }
}
class AndroidUiPort:UiPort {
    private var capture:ControlAccessibilityService.Capture?=null
    private var epoch:Epoch?=null
    private fun service()=ControlAccessibilityService.instance ?: throw ControlFailure(FaultCode.NO_ACCESSIBILITY,"Enable Pal accessibility")
    override fun observe(workspace:Workspace,allWindows:Boolean):Frame {
        workspace.checkAlive();val s=service()
        val until=android.os.SystemClock.elapsedRealtime()+2000
        var current=s.capture(workspace.displayId,allWindows)
        while(current.packageName.isEmpty() || current.elements.isEmpty()) {
            current.release();workspace.checkAlive()
            if(android.os.SystemClock.elapsedRealtime()>=until) throw ControlFailure(FaultCode.TIMEOUT,"Workspace accessibility window is not ready; observe again")
            android.os.SystemClock.sleep(25)
            current=s.capture(workspace.displayId,allWindows)
        }
        workspace.checkAlive();capture?.release();capture=current;epoch=workspace.epoch
        return Frame(current.packageName,s.activity(workspace.displayId,current.packageName),workspace.viewport,workspace.epoch,current.elements,current.truncated)
    }
    private fun handle(w:Workspace,item:Element):AccessibilityNodeInfo {
        w.checkAlive()
        if(epoch!=w.epoch) throw ControlFailure(FaultCode.WORKSPACE_LOST,"Node belongs to a different workspace generation")
        return capture?.handles?.get(item.index)?.takeIf { it.refresh() } ?: throw ControlFailure(FaultCode.NOT_FOUND,"Control disappeared")
    }
    override fun activate(workspace:Workspace,element:Element):Boolean {
        var item=element
        while(!item.clickable && item.parent!=null) item=capture!!.elements[item.parent!!]
        return handle(workspace,item).performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }
    override fun write(workspace:Workspace,element:Element,text:String)=handle(workspace,element).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text) })
    override fun changedAt(workspace:Workspace)=service().changedAt(workspace.displayId)
}
