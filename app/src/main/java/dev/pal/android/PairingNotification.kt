package dev.pal.android

import android.app.*
import android.content.*
import android.os.Build

/** Inline reply keeps Android's short-lived pairing dialog in the foreground. */
object PairingNotification {
    fun show(context:Context,port:Int) {
        val intent=Intent(context,PairingReceiver::class.java).putExtra("port",port)
        val pending=PendingIntent.getBroadcast(context,port,intent,PendingIntent.FLAG_UPDATE_CURRENT or (if(Build.VERSION.SDK_INT>=31) PendingIntent.FLAG_MUTABLE else 0))
        val input=RemoteInput.Builder("pair_code").setLabel("六位配对码").build()
        val action=Notification.Action.Builder(null,"输入配对码",pending).addRemoteInput(input).build()
        val notification=Notification.Builder(context,"pal").setSmallIcon(R.drawable.ic_pal)
            .setContentTitle("Pal：输入无线调试配对码").setContentText("保持系统配对窗口打开，在这条通知中输入六位码")
            .setOnlyAlertOnce(true).addAction(action).build()
        if(Build.VERSION.SDK_INT<33 || context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")==android.content.pm.PackageManager.PERMISSION_GRANTED)
            context.getSystemService(NotificationManager::class.java).notify(3,notification)
    }
    fun clear(context:Context)=context.getSystemService(NotificationManager::class.java).cancel(3)
}
class PairingReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val code=RemoteInput.getResultsFromIntent(intent)?.getCharSequence("pair_code")?.toString()?.trim() ?: return
        val port=intent.getIntExtra("port",0)
        if(!code.matches(Regex("[0-9]{6}")) || port !in 1..65535) return
        context.startForegroundService(Intent(context,HostService::class.java).setAction("pal.PAIR").putExtra("port",port).putExtra("code",code))
    }
}
