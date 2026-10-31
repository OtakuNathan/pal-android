package dev.pal.android

import android.content.Context
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import java.util.UUID

/** Owns the sole channel socket; WebView is a replaceable renderer. Never resends user input. */
class ChatConnection(context:Context,private val scope:CoroutineScope) {
    private val client=OkHttpClient.Builder().pingInterval(25,java.util.concurrent.TimeUnit.SECONDS).build()
    private val speech=Speech(context,scope)
    private val prefs=context.getSharedPreferences("pal",0)
    private var socket:WebSocket?=null
    @Volatile var connected=false;private set
    @Volatile var observer:((String)->Unit)?=null
    private var stopped=false
    private var activeUrl=""
    private var supportsViewSync=false
    private val projection=ArrayDeque<String>()
    private var projectionBytes=0
    private val voiceInputs=mutableSetOf<String>()
    private val pendingVoice=mutableSetOf<String>()
    @Synchronized fun connect() {
        if(stopped) return
        val url=prefs.getString("chat_url","").orEmpty()
        if(!url.startsWith("ws://") && !url.startsWith("wss://")) return
        if(socket!=null && activeUrl==url) return
        socket?.cancel();socket=null;connected=false
        if(activeUrl!=url) { projection.clear();projectionBytes=0;pendingVoice.clear();voiceInputs.clear();supportsViewSync=false }
        activeUrl=url
        socket=client.newWebSocket(Request.Builder().url(url).build(),object:WebSocketListener() {
            override fun onOpen(webSocket:WebSocket,response:Response) { connected=true;observer?.invoke("{\"type\":\"native_connection\",\"connected\":true}") }
            override fun onMessage(webSocket:WebSocket,text:String) {
                val frame=runCatching { JSONObject(text) }.getOrNull() ?: return
                synchronized(this@ChatConnection) {
                    if(frame.optString("type")=="avatar_state" && frame.optBoolean("supports_view_sync")) supportsViewSync=true
                    if(frame.optString("type")=="chat_history" && frame.optString("mode")=="replace") { projection.clear();projectionBytes=0 }
                    projection.addLast(text);projectionBytes+=text.length
                    while(projectionBytes>4*1024*1024 && projection.isNotEmpty()) projectionBytes-=projection.removeFirst().length
                    if(frame.optString("type")=="chat_accepted") {
                        if(pendingVoice.remove(frame.optString("client_message_id"))) voiceInputs.add(frame.optString("request_id"))
                    }
                    if(frame.optString("type")=="reply_complete") {
                        val ids=frame.optJSONArray("source_request_ids")
                        val relevant=(0 until (ids?.length() ?: 0)).any { voiceInputs.contains(ids!!.getString(it)) }
                        if(relevant) {
                            for(i in 0 until (ids?.length() ?: 0)) voiceInputs.remove(ids!!.getString(i))
                            val id=frame.optString("request_id")
                            if(frame.optString("status")=="success" && prefs.getString("spoken_reply","")!=id) {
                                prefs.edit().putString("spoken_reply",id).apply()
                                speech.say(frame.optString("text"))
                            }
                        }
                    }
                }
                observer?.invoke(text)
                frame.optString("_avatar_delivery_id").takeIf { it.isNotEmpty() }?.let {
                    webSocket.send(JSONObject().put("type","browser_delivery_ack").put("delivery_id",it).toString())
                }
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?)=disconnected(webSocket)
            override fun onClosed(webSocket:WebSocket,code:Int,reason:String)=disconnected(webSocket)
        })
    }
    @Synchronized private fun disconnected(old:WebSocket) {
        if(socket!==old) return
        socket=null;connected=false;supportsViewSync=false
        observer?.invoke("{\"type\":\"native_connection\",\"connected\":false}")
        // A lost acceptance receipt must not cause a second utterance submission.
        pendingVoice.clear();voiceInputs.clear()
        scope.launch { delay(3000);connect() }
    }
    @Synchronized fun attach(callback:(String)->Unit) { observer=callback;callback(JSONObject().put("type","native_connection").put("connected",connected).toString());projection.forEach(callback);if(connected && supportsViewSync) send("{\"type\":\"sync_view\"}") }
    @Synchronized fun send(raw:String):Boolean {
        if(!connected) return false
        val frame=runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if(frame.optString("type")=="chat_message" && !frame.has("client_message_id")) frame.put("client_message_id",UUID.randomUUID().toString())
        return socket?.send(frame.toString())==true
    }
    @Synchronized fun voice(text:String):Boolean {
        if(!connected) return false
        val id=UUID.randomUUID().toString();pendingVoice.add(id)
        val sent=send(JSONObject().put("type","chat_message").put("text",text).put("client_message_id",id).toString())
        if(!sent) pendingVoice.remove(id)
        return sent
    }
    fun testSpeech()=speech.say("你好，我是 Pal。语音播放测试完成。")
    fun speechEngine()=speech.lastEngine
    fun isSpeaking()=speech.speaking
    fun stopSpeech()=speech.stop()
    @Synchronized fun close() { stopped=true;socket?.cancel();socket=null;connected=false;observer=null;speech.close();client.dispatcher.executorService.shutdown() }
}
