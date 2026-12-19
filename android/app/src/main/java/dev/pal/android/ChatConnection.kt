// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.*
import java.util.UUID

/** One native channel connection; accepted input is never automatically resubmitted. */
class ChatConnection(context:Context,private val scope:CoroutineScope) {
    private val settings=context.getSharedPreferences("pal",0)
    private val client=OkHttpClient.Builder().pingInterval(20,java.util.concurrent.TimeUnit.SECONDS).build()
    private val speech=Speech(context,scope)
    private val view=MutableStateFlow(ChatView())
    val state=view.asStateFlow()
    private var socket:WebSocket?=null
    private var configuration=""
    private var closed=false
    private val voiceInputs=HashSet<InputId>()
    private val acknowledgements=RadioAcknowledgements()
    private val received=LinkedHashSet<String>()
    private val spoken=LinkedHashSet<String>().apply { addAll(settings.getStringSet("channel.spoken",emptySet()).orEmpty()) }
    private val device=settings.getString("device",null) ?: UUID.randomUUID().toString().also { settings.edit().putString("device",it).apply() }
    val connected get()=view.value.link is LinkState.Online
    @Synchronized fun connect() {
        if(closed) return
        val url=settings.getString("channel.url","").orEmpty();val token=settings.getString("channel.token","").orEmpty()
        if(url.isBlank() || token.isBlank()) { view.value=view.value.copy(link=LinkState.Offline("请在设置中配置手机 channel"));return }
        val key=url+"\u0000"+token
        if(socket!=null && key==configuration) return
        speech.disconnected();socket?.cancel();socket=null;configuration=key;voiceInputs.clear()
        view.value=view.value.copy(link=LinkState.Connecting)
        val request=runCatching { Request.Builder().url(url).header("X-Pal-Speech",CompanionWire.SPEECH).header("Authorization","Bearer $token").build() }.getOrElse { view.value=view.value.copy(link=LinkState.Offline("channel 地址无效"));return }
        socket=client.newWebSocket(request,object:WebSocketListener() {
            override fun onOpen(ws:WebSocket,response:Response) { synchronized(this@ChatConnection) { if(socket!==ws) return;ws.send(CompanionWire.hello(device));view.value=view.value.copy(link=LinkState.Online) } }
            override fun onMessage(ws:WebSocket,bytes:okio.ByteString) { synchronized(this@ChatConnection) {
                if(socket===ws) speech.receive(bytes)
            } }
            override fun onMessage(ws:WebSocket,text:String) { synchronized(this@ChatConnection) {
                if(socket!==ws) return
                val packet=runCatching { CompanionWire.decode(text) }.getOrElse { ws.close(1008,"invalid channel frame");return }
                var play=false
                if(packet.delivery==null || received.add(packet.delivery)) {
                    play=apply(packet.value,packet.delivery,ws)
                    while(received.size>256) received.remove(received.first())
                }
                packet.delivery?.let { ws.send(CompanionWire.ack(it,play)) }
            } }
            override fun onFailure(ws:WebSocket,t:Throwable,response:Response?)=disconnect(ws,if(response?.code==401) "channel 配对 token 不正确" else "连接断开")
            override fun onClosed(ws:WebSocket,code:Int,reason:String)=disconnect(ws,if(code==1008) reason else "连接断开")
        })
    }
    private fun apply(frame:CompanionFrame,delivery:String?,ws:WebSocket):Boolean {
        when(frame) {
            is CompanionFrame.History->view.value=view.value.copy(messages=frame.messages)
            is CompanionFrame.Queued->phase(frame.input,InputPhase.QUEUED)
            is CompanionFrame.Admitted->phase(frame.input,InputPhase.ADMITTED)
            is CompanionFrame.TurnStarted->{
                if(settings.getBoolean("voice.output",false) && acknowledgements.accept(frame,voiceInputs)) {
                    speech.copy()
                }
            }
            is CompanionFrame.Routed->{ voiceInputs.remove(frame.input);phase(frame.input,InputPhase.ROUTED) }
            is CompanionFrame.Reply->{
                val relevant=frame.inputs.any(voiceInputs::contains)
                frame.inputs.forEach { voiceInputs.remove(it);phase(it,InputPhase.COMPLETE) }
                append(ChatMessage(frame.request,Role.ASSISTANT,frame.text))
                if(relevant && !frame.truncated && frame.status=="success" && settings.getBoolean("voice.output",false) && spoken.add(frame.request)) {
                    while(spoken.size>64) spoken.remove(spoken.first())
                    settings.edit().putStringSet("channel.spoken",spoken.toSet()).apply()
                    val text=RadioProtocol.reply(frame.text)
                    if(frame.stream && delivery!=null && text.isNotBlank()) {
                        speech.sayStream(text,StreamSpeech(delivery) { ws.send(CompanionWire.stopSpeech(delivery)) })
                        return true
                    }
                    speech.say(text,radio=true)
                }
            }
            is CompanionFrame.Notice->append(ChatMessage(UUID.randomUUID().toString(),Role.ASSISTANT,frame.text))
            is CompanionFrame.Error->append(ChatMessage(UUID.randomUUID().toString(),Role.ASSISTANT,"${frame.code}: ${frame.message}"))
            is CompanionFrame.Activity->view.value=view.value.copy(activity=frame.value)
            is CompanionFrame.Commands->view.value=view.value.copy(commands=frame.values)
        }
        return false
    }
    private fun phase(id:InputId,value:InputPhase) { view.value=view.value.copy(messages=view.value.messages.map { if(it.id==id.value) it.copy(phase=value) else it }) }
    private fun append(message:ChatMessage) { if(view.value.messages.none { it.id==message.id }) view.value=view.value.copy(messages=(view.value.messages+message).takeLast(100)) }
    @Synchronized fun text(text:String)=submit(text,InputSource.TEXT)
    @Synchronized fun voice(text:String)=submit(text,InputSource.VOICE)
    private fun submit(text:String,source:InputSource):Boolean {
        if(!connected || text.isBlank() || text.length>8192) return false
        val id=InputId(UUID.randomUUID().toString())
        if(source==InputSource.VOICE) voiceInputs.add(id)
        val sent=socket?.send(CompanionWire.input(id,text,source))==true
        append(ChatMessage(id.value,Role.USER,text,if(sent) InputPhase.SENDING else InputPhase.UNKNOWN))
        if(!sent) voiceInputs.remove(id)
        return sent
    }
    @Synchronized private fun disconnect(ws:WebSocket,reason:String) {
        if(socket!==ws) return
        speech.disconnected();socket=null;voiceInputs.clear()
        view.value=view.value.copy(link=LinkState.Offline(reason),activity=PalActivity(),commands=emptyList(),messages=view.value.messages.map { if(it.role==Role.USER && it.phase in setOf(InputPhase.SENDING,InputPhase.QUEUED,InputPhase.ADMITTED)) it.copy(phase=InputPhase.UNKNOWN) else it })
        if(!closed) scope.launch { delay(3000);connect() }
    }
    fun testSpeech() { if(settings.getBoolean("voice.output",false)) speech.say("你好，我是 Pal。语音播放已开启。") }
    fun speechEngine()=speech.lastEngine
    fun isSpeaking()=speech.speaking
    fun stopSpeech()=speech.stop()
    @Synchronized fun close() { closed=true;socket?.cancel();socket=null;voiceInputs.clear();speech.close();client.dispatcher.executorService.shutdown() }
}
