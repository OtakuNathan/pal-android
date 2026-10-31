// SPDX-License-Identifier: MIT
package dev.pal.android

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@JvmInline value class InputId(val value:String) { init { UUID.fromString(value) } }
data class ChatMessage(val id:String,val role:Role,val text:String,val phase:InputPhase=InputPhase.COMPLETE)
enum class Role { USER, ASSISTANT }
enum class InputPhase { SENDING, QUEUED, ADMITTED, ROUTED, COMPLETE, UNKNOWN }
enum class InputSource { TEXT, VOICE }
sealed interface LinkState { data object Connecting:LinkState;data object Online:LinkState;data class Offline(val reason:String):LinkState }
data class ChatView(val link:LinkState=LinkState.Offline("尚未连接"),val messages:List<ChatMessage> = emptyList())
sealed interface CompanionFrame {
    data class History(val messages:List<ChatMessage>):CompanionFrame
    data class Queued(val input:InputId):CompanionFrame
    data class Admitted(val input:InputId):CompanionFrame
    data class Routed(val input:InputId,val endpoint:String):CompanionFrame
    data class Reply(val request:String,val inputs:Set<InputId>,val status:String,val text:String,val truncated:Boolean):CompanionFrame
    data class Notice(val text:String):CompanionFrame
    data class Error(val code:String,val message:String):CompanionFrame
}
data class ReceivedFrame(val value:CompanionFrame,val delivery:String?)

/** JSON is only a framing adapter. Renderers and voice code consume the closed union. */
object CompanionWire {
    private fun JSONObject.text(name:String)=opt(name) as? String ?: error("$name must be text")
    private fun JSONObject.input()=InputId(text("input_id"))
    fun hello(device:String)=JSONObject().put("v",1).put("type","hello").put("device_id",device).toString()
    fun input(id:InputId,text:String,source:InputSource)=JSONObject().put("v",1).put("type","input").put("input_id",id.value).put("text",text).put("source",source.name.lowercase()).toString()
    fun ack(delivery:String)=JSONObject().put("v",1).put("type","ack").put("delivery_id",delivery).toString()
    fun decode(raw:String):ReceivedFrame {
        require(raw.length<=65536)
        val p=JSONObject(raw);require(p.opt("v")==1) { "Unsupported native channel protocol" }
        val value=when(p.text("type")) {
            "history"->{ val rows=p.getJSONArray("messages");require(rows.length()<=100);CompanionFrame.History((0 until rows.length()).map { val m=rows.getJSONObject(it);ChatMessage(m.text("id"),Role.valueOf(m.text("role").uppercase()),m.text("text"),when(m.text("phase")) { "complete"->InputPhase.COMPLETE;"unknown"->InputPhase.UNKNOWN;else->error("Unknown history phase") }) }) }
            "queued"->CompanionFrame.Queued(p.input())
            "admitted"->CompanionFrame.Admitted(p.input())
            "routed"->CompanionFrame.Routed(p.input(),p.text("endpoint_id"))
            "reply"->{ val ids=p.getJSONArray("input_ids");require(ids.length()<=16);CompanionFrame.Reply(p.text("request_id"),(0 until ids.length()).map { InputId(ids.getString(it)) }.toSet(),p.text("status"),p.text("text"),p.getBoolean("truncated")) }
            "notice"->CompanionFrame.Notice(p.text("text"))
            "error"->CompanionFrame.Error(p.text("code"),p.text("message"))
            else->error("Unknown native channel frame")
        }
        val delivery=if(p.has("delivery_id")) p.text("delivery_id").also(UUID::fromString) else null
        return ReceivedFrame(value,delivery)
    }
}
