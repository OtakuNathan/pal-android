// SPDX-License-Identifier: MIT
package dev.pal.android

enum class AccessibilityHealth(val caption:String) {
    DISABLED("Pal 无障碍未开启，请在系统设置中开启"),
    CONNECTING("正在连接 Pal 无障碍服务"),
    RECONNECT("Pal 无障碍已授权但未运行，请在系统设置中关闭后重新开启"),
    READY("Pal 无障碍已连接")
}
/** Give Android time to bind a configured service before asking for a repair. */
class AccessibilityRecovery {
    private var disconnectedAt:Long?=null
    fun observe(configured:Boolean,connected:Boolean,now:Long):AccessibilityHealth {
        if(connected) { disconnectedAt=null;return AccessibilityHealth.READY }
        if(!configured) { disconnectedAt=null;return AccessibilityHealth.DISABLED }
        val since=disconnectedAt ?: now.also { disconnectedAt=it }
        return if(now-since<5000) AccessibilityHealth.CONNECTING else AccessibilityHealth.RECONNECT
    }
}
enum class VoiceRecovery { OFF, PAUSED, ACTIVE, OPEN_APP, BLOCKED }
fun voiceRecovery(wanted:Boolean,maintenance:Boolean,phase:VoicePhase):VoiceRecovery=when {
    !wanted->VoiceRecovery.OFF
    maintenance->VoiceRecovery.PAUSED
    phase is VoicePhase.Disabled->VoiceRecovery.OPEN_APP
    phase is VoicePhase.Failed || phase is VoicePhase.Silenced->VoiceRecovery.BLOCKED
    else->VoiceRecovery.ACTIVE
}
data class PhoneReadiness(val desktop:Boolean,val accessibility:AccessibilityHealth,val voice:VoiceRecovery) {
    val caption get()=when {
        accessibility!=AccessibilityHealth.READY->accessibility.caption
        !desktop->"后台桌面未就绪，请打开 Pal 设置恢复"
        voice==VoiceRecovery.OPEN_APP->"语音待恢复，请点开 Pal"
        voice==VoiceRecovery.BLOCKED->"语音不可用，请打开 Pal 查看原因"
        voice==VoiceRecovery.PAUSED->"手机控制已就绪，语音维护中"
        else->"手机控制已就绪"
    }
}
