// SPDX-License-Identifier: MIT
package dev.pal.android

import dev.pal.android.control.*
import dev.pal.android.control.Target
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

sealed interface ControlRequest {
    data class Observe(val allWindows:Boolean):ControlRequest
    data class Query(val selector:Selector):ControlRequest
    data class Execute(val batch:Batch):ControlRequest
    data object Focus:ControlRequest
    data object Apps:ControlRequest
    data class Screenshot(val maxEdge:Int):ControlRequest
}
data class ControlEnvelope(val id:String,val session:String,val operation:ControlRequest)

/** The only JSON conversion boundary of the control engine. All fields are whitelisted. */
object ControlWire {
    const val VERSION=1
    private fun JSONObject.fields(vararg allowed:String) { require(keys().asSequence().all { it in allowed }) { "Unknown fields in RPC value" } }
    private fun JSONObject.text(key:String)=opt(key) as? String ?: throw IllegalArgumentException("$key must be text")
    private fun JSONObject.number(key:String,default:Int?=null):Int {
        val value=opt(key);if(value==null && default!=null) return default
        require(value is Int || value is Long) { "$key must be an integer" }
        val long=(value as Number).toLong();require(long in Int.MIN_VALUE..Int.MAX_VALUE);return long.toInt()
    }
    private fun JSONObject.flag(key:String,default:Boolean=false)=if(!has(key)) default else opt(key) as? Boolean ?: throw IllegalArgumentException("$key must be boolean")
    private fun JSONObject.objectValue(key:String)=opt(key) as? JSONObject ?: throw IllegalArgumentException("$key must be an object")
    private fun selector(p:JSONObject):Selector {
        p.fields("property","match")
        val property=when(p.text("property")) { "text"->Property.TEXT;"description"->Property.DESCRIPTION;"resource"->Property.RESOURCE_ID;"class"->Property.CLASS;else->throw IllegalArgumentException("Unknown selector property") }
        val m=p.objectValue("match");m.fields("kind","value");val value=m.text("value");require(value.isNotEmpty() && value.length<=1024)
        val match=when(m.text("kind")) { "exact"->TextMatch.Exact(value);"contains"->TextMatch.Contains(value);"pattern"->TextMatch.Pattern(Regex(value));else->throw IllegalArgumentException("Unknown match operation") }
        return Selector(property,match)
    }
    private fun target(p:JSONObject):Target {
        p.fields("selector","ordinal","wait_ms")
        return Target(selector(p.objectValue("selector")),if(p.has("ordinal")) p.number("ordinal") else null,p.number("wait_ms",5000).toLong())
    }
    fun batch(values:JSONArray):Batch=Batch.of((0 until values.length()).map { index->
        val p=values.opt(index) as? JSONObject ?: throw IllegalArgumentException("Action must be an object")
        when(p.text("kind")) {
            "launch"->{ p.fields("kind","package");Action.Launch(p.text("package")) }
            "activate"->{ p.fields("kind","target");Action.Activate(target(p.objectValue("target"))) }
            "write"->{
                p.fields("kind","target","text","mode")
                val mode=when(p.text("mode")) { "replace"->TextMode.REPLACE;"append"->TextMode.APPEND;else->throw IllegalArgumentException("Unknown text mode") }
                Action.Write(target(p.objectValue("target")),p.text("text"),mode)
            }
            "write_focused"->{ p.fields("kind","editor","package","text");Action.WriteFocused(p.text("editor"),p.text("package"),p.text("text")) }
            "paste"->{ p.fields("kind","package","text");Action.Paste(p.text("package"),p.text("text")) }
            "tap"->{ p.fields("kind","x","y");Action.Tap(p.number("x"),p.number("y")) }
            "swipe"->{ p.fields("kind","direction","duration_ms");Action.Swipe(Direction.valueOf(p.text("direction").uppercase()),p.number("duration_ms",300).toLong()) }
            "settle"->{ p.fields("kind","quiet_ms","deadline_ms");Action.Settle(p.number("quiet_ms",250).toLong(),p.number("deadline_ms",2000).toLong()) }
            "back"->{ p.fields("kind");Action.Back }
            "home"->{ p.fields("kind");Action.Home }
            else->throw IllegalArgumentException("Undeclared action")
        }
    })
    fun decode(p:JSONObject):ControlEnvelope {
        p.fields("v","id","session","operation")
        require(p.opt("v")==VERSION) { "Unsupported control protocol version" }
        val id=p.text("id").also(UUID::fromString);val session=p.text("session").also(UUID::fromString)
        val operation=p.objectValue("operation")
        val typed=when(operation.text("kind")) {
            "observe"->{ operation.fields("kind","all_windows");ControlRequest.Observe(operation.flag("all_windows")) }
            "query"->{ operation.fields("kind","selector");ControlRequest.Query(selector(operation.objectValue("selector"))) }
            "execute"->{ operation.fields("kind","actions");ControlRequest.Execute(batch(operation.opt("actions") as? JSONArray ?: throw IllegalArgumentException("actions must be an array"))) }
            "focus"->{ operation.fields("kind");ControlRequest.Focus }
            "apps"->{ operation.fields("kind");ControlRequest.Apps }
            "screenshot"->{ operation.fields("kind","max_edge");ControlRequest.Screenshot(operation.number("max_edge",1920).also { require(it in 256..1920) }) }
            else->throw IllegalArgumentException("Undeclared control operation")
        }
        return ControlEnvelope(id,session,typed)
    }
    fun element(item:Element)=JSONObject().put("index",item.index).put("parent",item.parent ?: JSONObject.NULL)
        .put("label",item.text).put("description",item.description).put("resource",item.resourceId).put("class",item.className)
        .put("rect",JSONArray(listOf(item.bounds.left,item.bounds.top,item.bounds.right,item.bounds.bottom)))
        .put("actions",JSONArray(buildList { if(item.clickable) add("activate");if(item.editable) add("write");if(item.scrollable) add("scroll") }))
        .put("state",JSONObject().put("enabled",item.enabled).put("visible",item.visible).put("checked",item.checked).put("password",item.password))
    fun frame(value:Frame)=JSONObject().put("app",JSONObject().put("package",value.packageName).put("activity",value.activity))
        .put("surface",JSONObject().put("epoch",value.epoch.value).put("width",value.viewport.width).put("height",value.viewport.height))
        .put("items",JSONArray(value.elements.map(::element))).put("truncated",value.truncated)
    fun fault(value:Fault)=JSONObject().put("code",value.code.name).put("message",value.message)
    fun screenshot(value:WorkspaceScreenshot):JSONObject {
        val image=value.image
        return JSONObject().put("surface",JSONObject().put("epoch",value.epoch.value).put("width",value.viewport.width).put("height",value.viewport.height))
            .put("app",JSONObject().put("package",value.app?.packageName.orEmpty()).put("activity",value.app?.className.orEmpty()))
            .put("image",JSONObject().put("mime","image/png").put("width",image.width).put("height",image.height)
                .put("sha256",java.security.MessageDigest.getInstance("SHA-256").digest(image.png).joinToString("") { "%02x".format(it) })
                .put("base64",android.util.Base64.encodeToString(image.png,android.util.Base64.NO_WRAP)))
            .put("frame_age_ms",image.ageMs)
    }
    fun focus(value:EditorFocus):JSONObject=when(value) {
        is EditorFocus.Ready->JSONObject().put("kind","ready").put("editor",value.editor).put("package",value.packageName).put("field_id",value.fieldId)
        is EditorFocus.Unavailable->JSONObject().put("kind","unavailable").put("fault",fault(value.fault))
    }
    fun receipt(value:BatchReceipt)=JSONObject().put("steps",JSONArray(value.steps.map { step->when(step) {
        StepReceipt.Applied->JSONObject().put("kind","applied")
        is StepReceipt.Rejected->JSONObject().put("kind","rejected").put("fault",fault(step.fault))
        is StepReceipt.Indeterminate->JSONObject().put("kind","indeterminate").put("fault",fault(step.fault))
    } })).put("observation",when(val seen=value.observation) {
        is Observation.Present->JSONObject().put("kind","snapshot").put("frame",frame(seen.frame))
        is Observation.Unavailable->JSONObject().put("kind","unavailable").put("fault",fault(seen.fault))
    })
}
