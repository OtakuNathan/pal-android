// SPDX-License-Identifier: MIT
package dev.pal.android

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.*
import org.json.JSONObject
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class PalHost(val name:String,val port:Int=8767) {
    val origin get()="ws://$name:$port"
    companion object {
        fun parse(text:String):PalHost {
            val uri=URI("ws://"+text.trim())
            val host=uri.host?.lowercase()?.trimEnd('.') ?: error("请填写 Tailscale 主机名")
            require(uri.rawUserInfo==null && uri.rawQuery==null && uri.rawFragment==null && uri.rawPath.isNullOrEmpty()) { "只需填写主机名，可附带端口" }
            require(host.length<=253 && ('.' !in host || host.endsWith(".ts.net")) && host.split('.').all { it.matches(Regex("[a-z][a-z0-9-]{0,62}")) || it.matches(Regex("[0-9][a-z0-9-]{0,62}")) } && !host.all { it.isDigit() }) { "请填写 MagicDNS 主机名" }
            val port=if(uri.port==-1) 8767 else uri.port
            require(port in 1..65535) { "端口无效" }
            return PalHost(host,port)
        }
    }
}

data class PalPairingReceipt(val channelPath:String,val channelToken:String,val phoneHost:String)

object PalPairingWire {
    fun request(device:String,name:String,code:String,rpcToken:String):String {
        UUID.fromString(device)
        require(code.matches(Regex("[0-9]{8}"))) { "请输入八位配对码" }
        require(name.isNotBlank() && name.length<=80 && rpcToken.matches(Regex("[0-9a-f]{64}")))
        return JSONObject().put("v",1).put("type","pair").put("device_id",device).put("name",name).put("code",code).put("rpc_token",rpcToken).toString()
    }
    fun receipt(raw:String,device:String):PalPairingReceipt {
        require(raw.length<=4096) { "配对响应过大" }
        val value=JSONObject(raw)
        require(value.opt("v")==1)
        if(value.optString("type")=="pair_error") error("配对未完成，请确认 Tailscale 连接并重新获取配对码")
        require(value.keys().asSequence().toSet()==setOf("v","type","device_id","channel_path","channel_token","phone_host") && value.getString("type")=="paired")
        require(value.getString("device_id")==device && value.getString("channel_path")=="/v1/channel/$device") { "配对设备不一致" }
        val token=value.getString("channel_token");require(token.matches(Regex("[A-Za-z0-9_-]{32,128}")))
        val phoneHost=value.getString("phone_host");require(phoneHost.endsWith(".ts.net"))
        return PalPairingReceipt(value.getString("channel_path"),token,phoneHost)
    }
}

object PalPairing {
    suspend fun connect(host:PalHost,device:String,name:String,code:String,rpcToken:String):PalPairingReceipt {
        val request=PalPairingWire.request(device,name,code,rpcToken)
        val client=OkHttpClient.Builder().connectTimeout(5,TimeUnit.SECONDS).readTimeout(10,TimeUnit.SECONDS).build()
        try {
            return withTimeout(20000) { suspendCancellableCoroutine { continuation ->
                val completed=AtomicBoolean(false)
                val socket=client.newWebSocket(Request.Builder().url(host.origin+"/v1/pair").build(),object:WebSocketListener() {
                    override fun onOpen(ws:WebSocket,response:Response) { ws.send(request) }
                    override fun onMessage(ws:WebSocket,text:String) {
                        if(!completed.compareAndSet(false,true)) return
                        val result=runCatching { PalPairingWire.receipt(text,device) }
                        ws.close(1000,"pairing complete")
                        if(continuation.isActive) result.fold({ continuation.resume(it) },{ continuation.resumeWithException(it) })
                    }
                    override fun onFailure(ws:WebSocket,t:Throwable,response:Response?) {
                        if(completed.compareAndSet(false,true) && continuation.isActive) continuation.resumeWithException(IllegalStateException("无法连接 Pal，请检查主机名、Tailscale 和配对窗口"))
                    }
                    override fun onClosed(ws:WebSocket,code:Int,reason:String) {
                        if(completed.compareAndSet(false,true) && continuation.isActive) continuation.resumeWithException(IllegalStateException("配对连接已关闭，请重新获取配对码"))
                    }
                })
                continuation.invokeOnCancellation { completed.set(true);socket.cancel() }
            } }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
