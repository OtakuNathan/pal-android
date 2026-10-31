package dev.pal.android.control

import android.graphics.Path
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** One workspace lifetime, captured at admission and checked before every operation. */
interface Workspace {
    val displayId: Int
    val generation: Long
    val width: Int
    val height: Int
    fun checkAlive()
    fun launch(packageName: String)
    fun home()
    fun gesture(x1:Int,y1:Int,x2:Int,y2:Int,duration:Long):Boolean = throw ControlFailure("GESTURE_UNSUPPORTED","Workspace has no scoped input driver")
    fun back(): Boolean
}

class ControlFailure(val code: String, message: String) : RuntimeException(message)
fun errorResult(t: Exception): JSONObject = JSONObject().put("ok",false)
    .put("error",if(t is ControlFailure) t.code else "EXECUTION_FAILED")
    .put("msg",t.message ?: t.javaClass.simpleName)

/** Serializes reads, complete action batches, settling and their resulting observation. */
class Controller(private val workspace: () -> Workspace) {
    private val mutex = Mutex()
    suspend fun barrier(action: () -> Unit) = mutex.withLock { action() }
    private fun service() = ControlAccessibilityService.instance
        ?: throw ControlFailure("NO_ACCESSIBILITY","Enable Pal accessibility service")
    suspend fun execute(command: String, args: JSONObject): JSONObject = mutex.withLock {
        try {
            val scope = workspace().also { it.checkAlive() }
            if (command == "batch") batch(scope,args) else one(scope,command,args).put("ok",true)
        } catch(t: Exception) { errorResult(t) }
    }
    private fun snapshot(w: Workspace, all: Boolean): JSONObject {
        w.checkAlive()
        val (roots,truncated) = service().roots(w.displayId,all)
        return JSONObject().put("package",roots.firstOrNull()?.pkg.orEmpty()).put("activity",service().activity(w.displayId,roots.firstOrNull()?.pkg.orEmpty()))
            .put("width",w.width).put("height",w.height).put("tree",JSONArray(roots.map { it.toJson() }))
            .put("truncated",truncated).put("workspace","pal").put("generation",w.generation)
    }
    private fun selector(p: JSONObject): Target {
        val by=p.opt("by")
        if(by is JSONObject) return Query.parse(by)
        if(by !is String || by !in Selector.KINDS || p.opt("value") !is String)
            throw ControlFailure("BAD_ARGS","Expected a supported selector and string value")
        if(by.endsWith("Matches")) Regex(p.getString("value"))
        return Selector(by,p.getString("value"))
    }
    private suspend fun target(w:Workspace,p:JSONObject):UiNode {
        val sel=selector(p)
        val until=SystemClock.elapsedRealtime()+(p.optDouble("timeout",5.0).coerceIn(0.0,10.0)*1000).toLong()
        do {
            w.checkAlive()
            Matcher.nth(service().roots(w.displayId).first,sel,p.optInt("nth",0))?.let { return it }
            if(SystemClock.elapsedRealtime()>=until) break
            delay(100)
        } while(true)
        throw ControlFailure("NOT_FOUND",sel.describe())
    }
    private suspend fun idle(w:Workspace,p:JSONObject) {
        val quiet=p.optLong("ms",250).coerceIn(100,2000)
        val started=SystemClock.elapsedRealtime()
        val end=started+(p.optDouble("timeout",2.0).coerceIn(0.1,10.0)*1000).toLong()
        while(true) {
            w.checkAlive()
            if(SystemClock.elapsedRealtime()-maxOf(started,service().changedAt(w.displayId))>=quiet) return
            if(SystemClock.elapsedRealtime()>=end) throw ControlFailure("TIMEOUT","UI did not settle")
            delay(50)
        }
    }
    private suspend fun one(w:Workspace,cmd:String,p:JSONObject):JSONObject {
        w.checkAlive()
        when(cmd) {
            "dump" -> return snapshot(w,p.optBoolean("all_windows"))
            "find_all" -> return JSONObject().put("value",JSONArray(selector(p).findAll(service().roots(w.displayId).first).map { it.toJson(false) }))
            "wait_idle" -> idle(w,p)
            "launch" -> {
                val pkg=p.getString("package");w.launch(pkg)
                val until=SystemClock.elapsedRealtime()+3000
                while(service().roots(w.displayId).first.none { it.pkg==pkg }) {
                    w.checkAlive()
                    if(SystemClock.elapsedRealtime()>=until) throw ControlFailure("LAUNCH_UNVERIFIED","App did not appear in Pal desktop; foreground confirmation may be required")
                    delay(100)
                }
            }
            "home" -> w.home()
            "back" -> if(!w.back()) throw ControlFailure("ACTION_REJECTED","Back injection rejected")
            "recents" -> throw ControlFailure("UNSUPPORTED_ON_WORKSPACE","Launch an app by package instead")
            "touch" -> {
                val node=target(w,p)
                val target=if(node.clickable) node else Matcher.clickableAncestor(node) ?: node
                val handle=target.handle as AccessibilityNodeInfo
                if(!handle.refresh() || !handle.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    throw ControlFailure("ACTION_REJECTED","Control refused click; observe before continuing")
            }
            "input" -> {
                val n=Matcher.editableTarget(target(w,p)); val handle=n.handle as AccessibilityNodeInfo
                if(!handle.refresh()) throw ControlFailure("STALE_TARGET","Input control disappeared")
                if(n.password && p.optBoolean("append")) throw ControlFailure("INPUT_UNSUPPORTED","Cannot append to an unreadable password; replace it explicitly")
                val wanted=(if(p.optBoolean("append")) handle.text?.toString().orEmpty() else "")+p.getString("text")
                if(!handle.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,wanted)
                })) throw ControlFailure("INPUT_UNSUPPORTED","Field does not support accessibility text input")
                delay(100)
                if(!n.password && (!handle.refresh() || handle.text?.toString().orEmpty()!=wanted))
                    throw ControlFailure("INPUT_UNVERIFIED","Text action was issued but readback did not match")
            }
            "tap","swipe" -> {
                val path=Path()
                if(cmd=="tap") {
                    val x=p.getInt("x"); val y=p.getInt("y")
                    if(x !in 0 until w.width || y !in 0 until w.height) throw ControlFailure("BAD_ARGS","Coordinates outside workspace")
                    path.moveTo(x.toFloat(),y.toFloat())
                } else {
                    val cx=w.width/2f;val cy=w.height/2f
                    when(p.getString("x1")) {
                        "up" -> { path.moveTo(cx,w.height*.8f);path.lineTo(cx,w.height*.2f) }
                        "down" -> { path.moveTo(cx,w.height*.2f);path.lineTo(cx,w.height*.8f) }
                        "left" -> { path.moveTo(w.width*.8f,cy);path.lineTo(w.width*.2f,cy) }
                        "right" -> { path.moveTo(w.width*.2f,cy);path.lineTo(w.width*.8f,cy) }
                        else -> throw ControlFailure("BAD_ARGS","Unsupported swipe direction")
                    }
                }
                val measure=android.graphics.PathMeasure(path,false)
                val start=FloatArray(2);val end=FloatArray(2)
                if(cmd=="tap") { start[0]=p.getInt("x").toFloat();start[1]=p.getInt("y").toFloat();start.copyInto(end) }
                else { measure.getPosTan(0f,start,null);measure.getPosTan(measure.length,end,null) }
                if(!w.gesture(start[0].toInt(),start[1].toInt(),end[0].toInt(),end[1].toInt(),if(cmd=="tap") 50 else p.optLong("ms",300).coerceIn(100,2000)))
                    throw ControlFailure("ACTION_REJECTED","Gesture cancelled or rejected")
            }
            else -> throw ControlFailure("UNKNOWN_CMD",cmd)
        }
        w.checkAlive()
        return JSONObject()
    }
    private suspend fun batch(w:Workspace,p:JSONObject):JSONObject {
        val steps=p.getJSONArray("steps")
        if(steps.length() !in 1..8) throw ControlFailure("BAD_ARGS","Batch must contain 1–8 steps")
        val allowed=setOf("launch","touch","input","tap","swipe","back","home","recents","wait_idle")
        // Validate the whole command vocabulary before any side effects.
        for(i in 0 until steps.length()) if(steps.getJSONObject(i).optString("cmd") !in allowed)
            throw ControlFailure("BAD_ARGS","Unsupported batch step")
        val results=JSONArray()
        for(i in 0 until steps.length()) {
            val step=steps.getJSONObject(i)
            val result=try { one(w,step.getString("cmd"),step).put("ok",true) } catch(t:Exception) { errorResult(t) }
            results.put(result)
            if(!result.getBoolean("ok")) break
        }
        val out=JSONObject().put("ok",true).put("results",results).put("screen",JSONObject.NULL).put("snapshot_error",JSONObject.NULL)
        try {
            try { idle(w,JSONObject()) } catch(_:ControlFailure) { }
            out.put("screen",snapshot(w,false))
        } catch(t:Exception) { out.put("snapshot_error",t.message ?: "Workspace unavailable") }
        return out
    }
}
