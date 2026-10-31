package dev.pal.android

import android.content.Context
import android.content.Intent
import dev.pal.android.control.*
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.Semaphore

class RpcServer(private val context:Context,private val desktop:Desktop,private val token:String):NanoHTTPD("0.0.0.0",8780) {
    val controller=Controller(desktop::capture)
    private val requests=Semaphore(4)
    private val device=context.getSharedPreferences("pal",0).getString("device",null)
        ?: java.util.UUID.randomUUID().toString().also { context.getSharedPreferences("pal",0).edit().putString("device",it).apply() }
    private fun response(status:Response.Status,json:JSONObject)=newFixedLengthResponse(status,"application/json",json.toString())
    override fun serve(session:IHTTPSession):Response {
        val supplied=session.headers["authorization"].orEmpty()
        if(!MessageDigest.isEqual(supplied.toByteArray(),"Bearer $token".toByteArray()))
            return response(Response.Status.UNAUTHORIZED,JSONObject().put("ok",false).put("error","UNAUTHORIZED"))
        // Native RPC only; a browser origin is not an authorized control client.
        if(session.headers.containsKey("origin")) return response(Response.Status.FORBIDDEN,JSONObject().put("ok",false).put("error","BROWSER_FORBIDDEN"))
        if(!requests.tryAcquire()) return response(Response.Status.SERVICE_UNAVAILABLE,JSONObject().put("ok",false).put("error","BUSY"))
        try {
            if(session.method==Method.GET && session.uri=="/devices") return response(Response.Status.OK,JSONObject().put("ok",true).put("value",JSONArray().put(JSONObject()
                .put("id",device).put("name","Pal phone").put("model",android.os.Build.MODEL).put("sdk",android.os.Build.VERSION.SDK_INT).put("online",true)
                .put("ready",JSONObject().put("a11y",ControlAccessibilityService.instance!=null).put("workspace",desktop.display!=null && dev.pal.android.helper.HelperProvider.shell!=null).put("paused",desktop.paused)))))
            val parts=session.uri.split('/').filter { it.isNotEmpty() }
            if(session.method!=Method.POST || parts.size!=3 || parts[0]!="devices" || parts[1] !in setOf("_",device))
                return response(Response.Status.NOT_FOUND,JSONObject().put("ok",false).put("error","NOT_FOUND"))
            val size=session.headers["content-length"]?.toIntOrNull() ?: -1
            if(size !in 0..65536 || session.headers.containsKey("transfer-encoding"))
                return response(Response.Status.BAD_REQUEST,JSONObject().put("ok",false).put("error","INVALID_BODY_SIZE"))
            val bytes=ByteArray(size);java.io.DataInputStream(session.inputStream).readFully(bytes)
            val args=JSONObject(if(size==0) "{}" else String(bytes,Charsets.UTF_8))
            val result=if(parts[2]=="apps") {
                val intent=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val apps=context.packageManager.queryIntentActivities(intent,0).filter { it.activityInfo.packageName!=context.packageName }.map { it.activityInfo.packageName to it.loadLabel(context.packageManager).toString() }.distinctBy { it.first }.sortedBy { it.second }
                JSONObject().put("ok",true).put("value",JSONArray(apps.map { JSONObject().put("package",it.first).put("label",it.second) }))
            } else runBlocking { ControlWire.dispatch(controller,parts[2],args) }
            return response(Response.Status.OK,result)
        } catch(t:Exception) { return response(Response.Status.BAD_REQUEST,ControlWire.failure(t)) }
        finally { requests.release() }
    }
}
