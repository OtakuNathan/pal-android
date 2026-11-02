// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.Context
import android.content.Intent
import dev.pal.android.control.*
import dev.pal.android.helper.HelperProvider
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Semaphore

/** One versioned protocol; no protocol guessing, legacy routes or arbitrary command strings. */
class RpcServer(private val context:Context,private val desktop:Desktop,private val token:String):NanoHTTPD("0.0.0.0",8780) {
    val controller=Controller(workspace=desktop::capture)
    private val requests=Semaphore(4)
    private val incarnation=UUID.randomUUID().toString()
    private val device=context.getSharedPreferences("pal",0).getString("device",null)
        ?: UUID.randomUUID().toString().also { context.getSharedPreferences("pal",0).edit().putString("device",it).apply() }
    private fun response(status:Response.Status,value:JSONObject)=newFixedLengthResponse(status,"application/json",value.toString())
    override fun serve(http:IHTTPSession):Response {
        if(!MessageDigest.isEqual(http.headers["authorization"].orEmpty().toByteArray(),"Bearer $token".toByteArray()))
            return response(Response.Status.UNAUTHORIZED,JSONObject().put("error","unauthorized"))
        if(http.headers.containsKey("origin")) return response(Response.Status.FORBIDDEN,JSONObject().put("error","browser_origin_forbidden"))
        if(!requests.tryAcquire()) return response(Response.Status.SERVICE_UNAVAILABLE,JSONObject().put("error","busy"))
        var id:String?=null;var executing=false
        try {
            if(http.method==Method.GET && http.uri=="/v1/device") return response(Response.Status.OK,JSONObject()
                .put("v",1).put("session",incarnation).put("id",device).put("name","Pal phone").put("model",android.os.Build.MODEL).put("sdk",android.os.Build.VERSION.SDK_INT)
                .put("ready",JSONObject().put("accessibility",ControlAccessibilityService.instance!=null).put("workspace",desktop.display!=null && HelperProvider.shell!=null).put("human_owned",desktop.paused)))
            if(http.method!=Method.POST || http.uri!="/v1/control") return response(Response.Status.NOT_FOUND,JSONObject().put("error","unknown_route"))
            val size=http.headers["content-length"]?.toIntOrNull() ?: -1
            require(size in 1..65536 && !http.headers.containsKey("transfer-encoding")) { "RPC body must contain 1–65536 bytes" }
            val bytes=ByteArray(size);java.io.DataInputStream(http.inputStream).readFully(bytes)
            val request=ControlWire.decode(JSONObject(String(bytes,Charsets.UTF_8)));id=request.id
            require(request.session==incarnation) { "STALE_SESSION: read /v1/device before submitting a new request" }
            val value=runBlocking { when(val operation=request.operation) {
                is ControlRequest.Observe->ControlWire.frame(controller.observe(operation.allWindows))
                is ControlRequest.Query->JSONObject().put("matches",JSONArray(controller.query(operation.selector).map(ControlWire::element)))
                is ControlRequest.Execute->{ executing=true;ControlWire.receipt(controller.execute(operation.batch)) }
                is ControlRequest.Screenshot->controller.exclusive { ControlWire.screenshot(desktop.screenshot(operation.maxEdge)) }
                ControlRequest.Focus->ControlWire.focus(controller.focus())
                ControlRequest.Apps->{
                    val launchers=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    val apps=context.packageManager.queryIntentActivities(launchers,0).filter { it.activityInfo.packageName!=context.packageName }
                        .map { it.activityInfo.packageName to it.loadLabel(context.packageManager).toString() }.distinctBy { it.first }.sortedBy { it.second }
                    JSONObject().put("apps",JSONArray(apps.map { JSONObject().put("package",it.first).put("label",it.second) }))
                }
            } }
            return response(Response.Status.OK,JSONObject().put("v",1).put("id",id).put("kind","completed").put("value",value))
        } catch(e:Exception) {
            val fault=when(e) { is AdmissionFailure->e.fault;is IllegalArgumentException->Fault(FaultCode.BAD_ARGS,e.message.orEmpty());else->e.asFault() }
            return response(Response.Status.OK,JSONObject().put("v",1).put("id",id ?: JSONObject.NULL).put("kind","rejected")
                .put("effect",if(executing && e !is AdmissionFailure) "unknown" else "none").put("fault",ControlWire.fault(fault)))
        } finally { requests.release() }
    }
}
