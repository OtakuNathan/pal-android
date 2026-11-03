// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

enum class TailnetRequest(val caption:String) {
    DISABLED("Tailscale 自动恢复已关闭"),
    UNAVAILABLE("请先安装并登录 Tailscale"),
    REQUESTED("已请求 Tailscale 连接，实际状态请查看对话页"),
    REJECTED("未能请求 Tailscale，请打开 Tailscale 恢复连接")
}

/** One opt-in request per host incarnation; never claims that a VPN is connected. */
class TailnetRecovery(private val context:Context) {
    companion object {
        private const val KEY="network.tailscale.restore"
        private val receiver=ComponentName("com.tailscale.ipn","com.tailscale.ipn.IPNReceiver")
    }
    private val prefs=context.getSharedPreferences("pal",0)
    fun enabled()=prefs.getBoolean(KEY,false)
    fun enabled(value:Boolean) { prefs.edit().putBoolean(KEY,value).apply() }
    @Suppress("DEPRECATION")
    fun request():TailnetRequest {
        if(!enabled()) return TailnetRequest.DISABLED
        return try {
            val info=context.packageManager.getReceiverInfo(receiver,0)
            if(!info.enabled || !info.exported || !info.applicationInfo.enabled) TailnetRequest.UNAVAILABLE
            else {
                context.sendBroadcast(Intent("com.tailscale.ipn.CONNECT_VPN").setComponent(receiver))
                TailnetRequest.REQUESTED
            }
        } catch(e:PackageManager.NameNotFoundException) { TailnetRequest.UNAVAILABLE }
        catch(e:SecurityException) { TailnetRequest.REJECTED }
    }
}
