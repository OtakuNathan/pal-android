// SPDX-License-Identifier: MIT
package dev.pal.android

import dev.pal.android.control.*
import org.json.JSONArray
import org.json.JSONObject

/** Compatibility conversion at HTTP ingress/egress. SDK never imports org.json. */
object ControlWire {
    private fun JSONObject.fields(vararg allowed:String) {
        val foreign=keys().asSequence().filter { it !in allowed && it!="offline_wait" }.toList()
        require(foreign.isEmpty()) { "Unknown fields: ${foreign.joinToString()}" }
        if(has("offline_wait")) require(integer("offline_wait")==0) { "Offline action waiting is unsupported" }
    }
    private fun JSONObject.string(key:String):String=(opt(key) as? String) ?: throw IllegalArgumentException("$key must be a string")
    private fun JSONObject.integer(key:String,default:Int?=null):Int {
        val value=opt(key)
        if(value==null && default!=null) return default
        require(value is Int || value is Long) { "$key must be an integer" }
        val number=(value as Number).toLong();require(number in Int.MIN_VALUE..Int.MAX_VALUE);return number.toInt()
    }
    private fun JSONObject.flag(key:String,default:Boolean=false):Boolean = if(!has(key)) default else (opt(key) as? Boolean) ?: throw IllegalArgumentException("$key must be boolean")
    fun selector(p:JSONObject):Selector {
        val property:Property;val kind:String
        when(p.string("by")) {
            "id"->{ property=Property.RESOURCE_ID;kind="exact" }
            "text"->{ property=Property.TEXT;kind="exact" }
            "textContains"->{ property=Property.TEXT;kind="contains" }
            "textMatches"->{ property=Property.TEXT;kind="pattern" }
            "desc"->{ property=Property.DESCRIPTION;kind="exact" }
            "descContains"->{ property=Property.DESCRIPTION;kind="contains" }
            "descMatches"->{ property=Property.DESCRIPTION;kind="pattern" }
            "class"->{ property=Property.CLASS;kind="exact" }
            else->throw IllegalArgumentException("Unsupported selector attribute")
        }
        val value=p.string("value");require(value.isNotEmpty() && value.length<=1024)
        return Selector(property,when(kind) { "exact"->TextMatch.Exact(value);"contains"->TextMatch.Contains(value);else->TextMatch.Pattern(Regex(value)) })
    }
    private fun seconds(p:JSONObject,default:Double):Long {
        val raw=p.opt("timeout")
        if(raw==null) return (default*1000).toLong()
        require(raw is Number && raw.toDouble().isFinite() && raw.toDouble() in 0.0..10.0) { "timeout must be 0–10 seconds" }
        return (raw.toDouble()*1000).toLong()
    }
    private fun target(p:JSONObject)=Target(selector(p),if(p.has("nth")) p.integer("nth") else null,seconds(p,5.0))
    fun batch(p:JSONObject):Batch {
        p.fields("steps","stop_on_error");require(p.flag("stop_on_error",true)) { "Batches always stop at the first failure" }
        val steps=p.opt("steps") as? JSONArray ?: throw IllegalArgumentException("steps must be an array")
        return Batch.of((0 until steps.length()).map { index->
            val step=steps.opt(index) as? JSONObject ?: throw IllegalArgumentException("Every step must be an object")
            when(val kind=step.string("cmd")) {
                "launch"->{ step.fields("cmd","package");Action.Launch(step.string("package")) }
                "touch"->{ step.fields("cmd","by","value","nth","timeout");Action.Activate(target(step)) }
                "input"->{ step.fields("cmd","by","value","nth","timeout","text","append");Action.Write(target(step),step.string("text"),if(step.flag("append")) TextMode.APPEND else TextMode.REPLACE) }
                "tap"->{ step.fields("cmd","x","y");Action.Tap(step.integer("x"),step.integer("y")) }
                "swipe"->{ step.fields("cmd","x1","ms");Action.Swipe(Direction.valueOf(step.string("x1").uppercase()),step.integer("ms",300).toLong()) }
                "back"->{ step.fields("cmd");Action.Back }
                "home"->{ step.fields("cmd");Action.Home }
                "wait_idle"->{ step.fields("cmd","ms","timeout");Action.Settle(step.integer("ms",250).toLong(),seconds(step,2.0)) }
                else->throw IllegalArgumentException("Unsupported action: $kind")
            }
        })
    }
    fun element(item:Element,children:List<JSONObject> = emptyList())=JSONObject().apply {
        put("text",item.text);put("desc",item.description);put("id",item.resourceId);put("class",item.className)
        put("bounds",JSONArray(listOf(item.bounds.left,item.bounds.top,item.bounds.right,item.bounds.bottom)))
        put("clickable",item.clickable);put("editable",item.editable);put("password",item.password);put("scrollable",item.scrollable)
        put("enabled",item.enabled);put("visible",item.visible);put("checked",item.checked)
        if(children.isNotEmpty()) put("children",JSONArray(children))
    }
    fun frame(frame:Frame):JSONObject {
        val children=frame.elements.groupBy { it.parent }
        fun node(item:Element):JSONObject=element(item,children[item.index].orEmpty().map(::node))
        return JSONObject().put("package",frame.packageName).put("activity",frame.activity)
            .put("width",frame.viewport.width).put("height",frame.viewport.height).put("workspace","pal").put("generation",frame.epoch.value)
            .put("truncated",frame.truncated).put("tree",JSONArray(children[null].orEmpty().map(::node)))
    }
    fun fault(fault:Fault)=JSONObject().put("ok",false).put("error",fault.code.name).put("msg",fault.message)
    fun failure(error:Exception)=fault(if(error is IllegalArgumentException) Fault(FaultCode.BAD_ARGS,error.message.orEmpty()) else error.asFault())
    fun receipt(result:BatchReceipt):JSONObject=JSONObject().put("ok",true).put("results",JSONArray(result.steps.map {
        when(it) { StepReceipt.Applied->JSONObject().put("ok",true).put("effect","applied");is StepReceipt.Rejected->fault(it.fault).put("effect","none");is StepReceipt.Indeterminate->fault(it.fault).put("effect","unknown") }
    })).apply {
        when(val observed=result.observation) {
            is Observation.Present->{ put("screen",frame(observed.frame));put("snapshot_error",JSONObject.NULL) }
            is Observation.Unavailable->{ put("screen",JSONObject.NULL);put("snapshot_error",observed.fault.message) }
        }
    }
    suspend fun dispatch(controller:Controller,command:String,args:JSONObject):JSONObject=when(command) {
        "dump"->{ args.fields("all_windows");frame(controller.observe(args.flag("all_windows"))).put("ok",true) }
        "find_all"->{ args.fields("by","value","timeout");require(seconds(args,0.0)==0L) { "Queries do not wait" };JSONObject().put("ok",true).put("value",JSONArray(controller.query(selector(args)).map { element(it) })) }
        "batch"->receipt(controller.execute(batch(args)))
        "wait_idle"->{ args.fields("ms","timeout");receipt(controller.execute(Batch.of(listOf(Action.Settle(args.integer("ms",250).toLong(),seconds(args,2.0)))))) }
        else->throw ControlFailure(FaultCode.UNKNOWN_CMD,"Unsupported operation: $command")
    }
}
