package dev.pal.android.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Transport-independent accessibility owner. Never falls back to the active main window. */
class ControlAccessibilityService : AccessibilityService() {
    companion object { @Volatile var instance: ControlAccessibilityService? = null; private set }
    private val activities=java.util.concurrent.ConcurrentHashMap<Int,Pair<String,String>>()
    fun activity(display:Int,pkg:String):String = activities[display]?.takeIf { it.first==pkg }?.second.orEmpty()
    private val changed = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onUnbind(intent:android.content.Intent?):Boolean { if(instance===this) instance=null;return super.onUnbind(intent) }
    override fun onInterrupt() {}
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        changed[event.windowId] = android.os.SystemClock.elapsedRealtime()
        if(event.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg=event.packageName?.toString();val cls=event.className?.toString()
            if(pkg!=null && cls!=null && runCatching { packageManager.getActivityInfo(android.content.ComponentName(pkg,cls),0) }.isSuccess) {
                val displays=windowsOnAllDisplays
                for(i in 0 until displays.size()) if(displays.valueAt(i).any { it.id==event.windowId }) activities[displays.keyAt(i)]=pkg to cls
            }
        }
    }
    fun changedAt(display: Int): Long = windowsOnAllDisplays[display].orEmpty().maxOfOrNull { changed[it.id] ?: 0L } ?: 0L
    fun roots(display: Int, all: Boolean = false): Pair<List<UiNode>, Boolean> {
        var remaining = 10000
        var truncated = false
        fun build(n: AccessibilityNodeInfo, depth: Int): UiNode {
            remaining--
            val bounds = Rect().also(n::getBoundsInScreen)
            val children = ArrayList<UiNode>()
            if (depth < 60) for (i in 0 until n.childCount) {
                if (remaining <= 0) { truncated = true; break }
                n.getChild(i)?.let { children.add(build(it, depth + 1)) }
            } else if (n.childCount > 0) truncated = true
            return UiNode(text=n.text?.toString().orEmpty(), id=n.viewIdResourceName.orEmpty(),
                desc=n.contentDescription?.toString().orEmpty(), cls=n.className?.toString().orEmpty(),
                pkg=n.packageName?.toString().orEmpty(), bounds=Bounds(bounds.left,bounds.top,bounds.right,bounds.bottom),
                clickable=n.isClickable,longClickable=n.isLongClickable,checkable=n.isCheckable,checked=n.isChecked,
                enabled=n.isEnabled,focused=n.isFocused,selected=n.isSelected,scrollable=n.isScrollable,
                editable=n.isEditable,password=n.isPassword,visible=n.isVisibleToUser,children=children,handle=n)
        }
        val roots = ArrayList<UiNode>()
        for (window in windowsOnAllDisplays[display].orEmpty().sortedByDescending { it.layer }) {
            if (!all && window.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && !window.isActive) continue
            if (remaining <= 0) { truncated = true; break }
            window.root?.let { roots.add(build(it, 0)) }
        }
        return roots to truncated
    }
    suspend fun gesture(display: Int, path: Path, duration: Long): Boolean = suspendCancellableCoroutine { c ->
        val gesture = GestureDescription.Builder().setDisplayId(display)
            .addStroke(GestureDescription.StrokeDescription(path,0,duration)).build()
        val accepted = dispatchGesture(gesture,object: GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if(c.isActive) c.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if(c.isActive) c.resume(false) }
        },null)
        if(!accepted && c.isActive) c.resume(false)
    }
}
