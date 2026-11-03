// SPDX-License-Identifier: LGPL-3.0-only
// Edge read-aloud protocol adapter, informed by rany2/edge-tts; see licenses/EDGE-TTS.txt.
package dev.pal.android

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Yunxi online voice, with the existing device-TTS fallback and half-duplex gate. */
class Speech(private val context:Context,private val scope:CoroutineScope) {
    @Volatile var speaking=false;private set
    @Volatile var lastEngine="Idle";private set
    @Volatile private var pending:CompletableFuture<*>?=null
    private val client=OkHttpClient.Builder().callTimeout(45,TimeUnit.SECONDS).build()
    private var player:MediaPlayer?=null
    private var socket:WebSocket?=null
    private var job:Job?=null
    private val playback=Mutex()
    private val ttsReady=CompletableFuture<Boolean>()
    private val tts=TextToSpeech(context) { ttsReady.complete(it==TextToSpeech.SUCCESS) }
    private fun play(block:suspend ()->Unit) {
        stop()
        job=scope.launch { playback.withLock {
            speaking=true
            try { block() }
            finally { withContext(NonCancellable+Dispatchers.Main) { player?.release();player=null;pending=null;speaking=false } }
        } }
    }
    private suspend fun audio(file:File) {
        val done=CompletableFuture<Unit>();pending=done
        withContext(Dispatchers.Main) {
            player?.release()
            player=MediaPlayer().apply {
                setDataSource(file.path);setOnCompletionListener { done.complete(Unit) }
                setOnErrorListener { _,_,_ -> done.completeExceptionally(IllegalStateException("Playback failed"));true }
                prepare();start()
            }
        }
        withContext(Dispatchers.IO) { done.get(180,TimeUnit.SECONDS) }
    }
    private suspend fun preset(name:String) {
        val file=File(context.cacheDir,"pal-radio-$name")
        context.assets.open("radio/$name").use { input->file.outputStream().use { input.copyTo(it) } }
        audio(file)
    }
    fun copy()=play {
        android.util.Log.i("PalVoice","COPY on turn.start")
        lastEngine="COPY"
        try { preset("ack-${kotlin.random.Random.nextInt(1,4)}.mp3") }
        catch(e:Exception) { if(e is CancellationException) throw e;lastEngine="COPY unavailable" }
    }
    fun say(text:String,radio:Boolean=false) {
        if(text.isBlank() && !radio) return
        play {
            var delivered=text.isBlank()
            if(text.isNotBlank()) try {
                val bytes=synthesize(text.take(12000))
                val file=File(context.cacheDir,"pal-reply.mp3");file.writeBytes(bytes)
                lastEngine="Yunxi";audio(file);delivered=true
            } catch(t:Exception) {
                if(t is CancellationException) throw t
                try {
                    if(withContext(Dispatchers.IO) { ttsReady.get(10,TimeUnit.SECONDS) }) {
                        lastEngine="System TTS (${t.cause?.javaClass?.simpleName ?: t.javaClass.simpleName})"
                        val done=CompletableFuture<Unit>();pending=done
                        tts.setOnUtteranceProgressListener(object:android.speech.tts.UtteranceProgressListener() {
                            override fun onStart(id:String?) {}
                            override fun onDone(id:String?) { done.complete(Unit) }
                            override fun onError(id:String?) { done.completeExceptionally(IllegalStateException("System TTS failed")) }
                        })
                        tts.language=java.util.Locale.SIMPLIFIED_CHINESE
                        check(tts.speak(text,TextToSpeech.QUEUE_FLUSH,null,"pal-reply")==TextToSpeech.SUCCESS)
                        withContext(Dispatchers.IO) { done.get(180,TimeUnit.SECONDS) };delivered=true
                    } else lastEngine="Unavailable"
                } catch(fallback:Exception) { if(fallback is CancellationException) throw fallback;lastEngine="Unavailable" }
            }
            if(radio && delivered) {
                try { preset("over.mp3");android.util.Log.i("PalVoice","Reply OVER played") }
                catch(e:Exception) { if(e is CancellationException) throw e;lastEngine="OVER unavailable" }
            }
        }
    }
    private suspend fun synthesize(text:String):ByteArray=withContext(Dispatchers.IO) {
        val publicClientToken="6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        val gec=EdgeToken.generate(System.currentTimeMillis()/1000)
        val id=UUID.randomUUID().toString().replace("-","")
        val output=ByteArrayOutputStream();val done=CompletableFuture<ByteArray>();pending=done
        val url="wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1?TrustedClientToken=$publicClientToken&ConnectionId=$id&Sec-MS-GEC=$gec&Sec-MS-GEC-Version=2-143.0.3650.75"
        val request=Request.Builder().url(url).header("Origin","chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0")
            .header("Cookie","muid=${UUID.randomUUID().toString().replace("-","").uppercase()};").build()
        val ws=client.newWebSocket(request,object:WebSocketListener() {
            override fun onOpen(webSocket:WebSocket,response:Response) {
                val timestamp=java.text.SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'",java.util.Locale.US).apply { timeZone=java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())
                webSocket.send("X-Timestamp:$timestamp\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}")
                val escaped=text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
                webSocket.send("X-RequestId:$id\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:${timestamp}Z\r\nPath:ssml\r\n\r\n<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='zh-CN'><voice name='zh-CN-YunxiNeural'><prosody pitch='+0Hz' rate='+0%' volume='+0%'>$escaped</prosody></voice></speak>")
            }
            override fun onMessage(webSocket:WebSocket,bytes:ByteString) {
                if(bytes.size<2) return
                val header=((bytes[0].toInt() and 255) shl 8)+(bytes[1].toInt() and 255)
                if(header+2<=bytes.size && bytes.substring(2,header+2).utf8().contains("Path:audio")) {
                    if(output.size()+bytes.size>8*1024*1024) { done.completeExceptionally(IllegalStateException("Audio too large"));webSocket.cancel() }
                    else output.write(bytes.substring(header+2).toByteArray())
                }
            }
            override fun onMessage(webSocket:WebSocket,text:String) { if(text.contains("Path:turn.end")) { if(output.size()>0) done.complete(output.toByteArray()) else done.completeExceptionally(IllegalStateException("Empty speech")) } }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) { done.completeExceptionally(if(response!=null) IllegalStateException("Cloud TTS HTTP ${response.code}") else t) }
            override fun onClosed(webSocket:WebSocket,code:Int,reason:String) { if(!done.isDone) done.completeExceptionally(IllegalStateException("Speech connection closed")) }
        })
        socket=ws
        try { done.get(45,TimeUnit.SECONDS) } finally { ws.cancel();socket=null }
    }
    fun stop() { job?.cancel();pending?.cancel(true);socket?.cancel();runCatching { player?.stop() };tts.stop() }
    fun close() { stop();tts.shutdown();client.dispatcher.executorService.shutdown() }
}
