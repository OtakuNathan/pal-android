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
enum class PalMode { UNKNOWN, STANDBY, THINKING, WORKING, SLEEPING, ERROR }
data class PalActivity(val mode:PalMode=PalMode.UNKNOWN,val tool:String="") {
    val caption get()=when(mode) { PalMode.UNKNOWN->"等待运行状态";PalMode.STANDBY->"Pal 正在待命";PalMode.THINKING->"Pal 正在思考";PalMode.WORKING->if(tool.isBlank()) "Pal 正在使用工具" else "Pal 正在使用 $tool";PalMode.SLEEPING->"Pal 正在睡觉";PalMode.ERROR->"Pal 正在处理故障" }
}
data class SlashCommand(val command:String,val description:String)
data class ChatView(val link:LinkState=LinkState.Offline("尚未连接"),val messages:List<ChatMessage> = emptyList(),val activity:PalActivity=PalActivity(),val commands:List<SlashCommand> = emptyList())
sealed interface CompanionFrame {
    data class History(val messages:List<ChatMessage>):CompanionFrame
    data class Queued(val input:InputId):CompanionFrame
    data class Admitted(val input:InputId):CompanionFrame
    data class TurnStarted(val request:String,val inputs:Set<InputId>):CompanionFrame
    data class Routed(val input:InputId,val endpoint:String):CompanionFrame
    data class Reply(val request:String,val inputs:Set<InputId>,val status:String,val text:String,val truncated:Boolean,val stream:Boolean=false):CompanionFrame
    data class Notice(val text:String):CompanionFrame
    data class Error(val code:String,val message:String):CompanionFrame
    data class Activity(val value:PalActivity):CompanionFrame
    data class Commands(val values:List<SlashCommand>):CompanionFrame
}
data class ReceivedFrame(val value:CompanionFrame,val delivery:String?)

/** JSON is only a framing adapter. Renderers and voice code consume the closed union. */
object CompanionWire {
    private fun JSONObject.text(name:String)=opt(name) as? String ?: error("$name must be text")
    private fun JSONObject.input()=InputId(text("input_id"))
    fun hello(device:String)=JSONObject().put("v",1).put("type","hello").put("device_id",device).put("features",JSONArray(listOf("activity.v1","commands.v1","radio.v1"))).toString()
    fun input(id:InputId,text:String,source:InputSource)=JSONObject().put("v",1).put("type","input").put("input_id",id.value).put("text",text).put("source",source.name.lowercase()).toString()
    const val SPEECH="yunxi-mp3-v1"
    fun stopSpeech(delivery:String)=JSONObject().put("v",1).put("type","speech_stop").put("delivery_id",delivery).toString()
    fun ack(delivery:String,play:Boolean=false)=JSONObject().put("v",1).put("type",if(play) "speech_ack" else "ack").put("delivery_id",delivery).toString()
    fun decode(raw:String):ReceivedFrame {
        require(raw.length<=65536)
        val p=JSONObject(raw);require(p.opt("v")==1) { "Unsupported native channel protocol" }
        val value=when(p.text("type")) {
            "history"->{ val rows=p.getJSONArray("messages");require(rows.length()<=100);CompanionFrame.History((0 until rows.length()).map { val m=rows.getJSONObject(it);ChatMessage(m.text("id"),Role.valueOf(m.text("role").uppercase()),m.text("text"),when(m.text("phase")) { "complete"->InputPhase.COMPLETE;"unknown"->InputPhase.UNKNOWN;else->error("Unknown history phase") }) }) }
            "queued"->CompanionFrame.Queued(p.input())
            "admitted"->CompanionFrame.Admitted(p.input())
            "turn_started"->{val ids=p.getJSONArray("input_ids");require(ids.length()<=16);CompanionFrame.TurnStarted(p.text("request_id"),(0 until ids.length()).map { InputId(ids.getString(it)) }.toSet())}
            "routed"->CompanionFrame.Routed(p.input(),p.text("endpoint_id"))
            "reply"->{ val ids=p.getJSONArray("input_ids");require(ids.length()<=16);CompanionFrame.Reply(p.text("request_id"),(0 until ids.length()).map { InputId(ids.getString(it)) }.toSet(),p.text("status"),p.text("text"),p.getBoolean("truncated"),p.opt("speech")==SPEECH) }
            "notice"->CompanionFrame.Notice(p.text("text"))
            "error"->CompanionFrame.Error(p.text("code"),p.text("message"))
            "activity"->{ val tool=p.text("tool");require(tool.length<=96);CompanionFrame.Activity(PalActivity(PalMode.valueOf(p.text("mode").uppercase()),tool)) }
            "commands"->{val commands=p.getJSONArray("commands");require(commands.length()<=100);CompanionFrame.Commands((0 until commands.length()).map { val row=commands.getJSONObject(it);val name=row.text("command");val description=row.text("description");require(name.matches(Regex("[a-z0-9_]{1,32}")) && description.length<=256);SlashCommand(name,description) })}
            else->error("Unknown native channel frame")
        }
        val delivery=if(p.has("delivery_id")) p.text("delivery_id").also(UUID::fromString) else null
        return ReceivedFrame(value,delivery)
    }
}
