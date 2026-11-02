package dev.pal.android

import android.app.*
import android.content.*
import android.os.*
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.app.ServiceCompat
import dev.pal.android.helper.Bootstrap
import kotlinx.coroutines.*
import java.security.SecureRandom

class HostService:Service() {
    companion object { @Volatile var instance:HostService?=null;private set }
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    lateinit var desktop:Desktop;private set
    lateinit var rpc:RpcServer
    lateinit var chat:ChatConnection;private set
    @Volatile var health="Starting";private set
    @Volatile var readiness=PhoneReadiness(false,AccessibilityHealth.CONNECTING,VoiceRecovery.OFF);private set
    private val accessibility=AccessibilityRecovery()
    private var lastNotice:PhoneReadiness?=null
    @Synchronized private fun updateReadiness() {
        val desired=VoiceSettings(this).read()
        readiness=PhoneReadiness(desktop.display!=null && dev.pal.android.helper.HelperProvider.shell!=null,
            accessibility.observe(AccessibilityStatus.configured(this),dev.pal.android.control.ControlAccessibilityService.instance!=null,SystemClock.elapsedRealtime()),
            voiceRecovery(desired.recording,AudioMaintenance.owners.value.isNotEmpty(),VoiceService.phase.value))
        health=readiness.caption
        if(!readiness.desktop) health+="\n"+when(dev.pal.android.helper.Bootstrap.state) {
            dev.pal.android.helper.PrivilegeState.PairingRequired->"请在 Pal 设置中完成本机无线 ADB 配对"
            else->"请检查无线调试连接，必要时重新配对"
        }
        if(lastNotice==readiness) return
        lastNotice=readiness
        val open=PendingIntent.getActivity(this,10,Intent(this,MainActivity::class.java).putExtra("open_settings",true),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notice=Notification.Builder(this,"pal").setSmallIcon(R.drawable.ic_pal).setContentTitle("Pal 正在运行")
            .setContentText(readiness.caption).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
        if(readiness.accessibility in setOf(AccessibilityHealth.DISABLED,AccessibilityHealth.RECONNECT)) {
            val settings=PendingIntent.getActivity(this,11,Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),PendingIntent.FLAG_IMMUTABLE)
            notice.addAction(Notification.Action.Builder(null,"恢复无障碍",settings).build())
        }
        if(readiness.voice in setOf(VoiceRecovery.OPEN_APP,VoiceRecovery.BLOCKED)) notice.addAction(Notification.Action.Builder(null,"恢复语音",open).build())
        if(Build.VERSION.SDK_INT<33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS")==PackageManager.PERMISSION_GRANTED)
            getSystemService(NotificationManager::class.java).notify(1,notice.build())
    }
    override fun onCreate() {
        super.onCreate();instance=this
        val prefs=getSharedPreferences("pal",0)
        val token=prefs.getString("token",null) ?: ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }.also { prefs.edit().putString("token",it).apply() }
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("pal","Pal",NotificationManager.IMPORTANCE_LOW))
        val intent=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val notification=Notification.Builder(this,"pal").setSmallIcon(R.drawable.ic_pal).setContentTitle("Pal is running").setContentText("Phone control and companion").setContentIntent(intent).setOngoing(true).build()
        ServiceCompat.startForeground(this,1,notification,if(Build.VERSION.SDK_INT>=34) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        TailnetRecovery(this).request()
        desktop=Desktop(this);chat=ChatConnection(this,scope)
        rpc=RpcServer(this,desktop,token);rpc.start(5000,false)
        scope.launch { VoiceService.phase.collect { updateReadiness() } }
        scope.launch {
            runCatching { AudioOwnership.use(AudioOwner.MODEL_IMPORT) { ModelRepository(this@HostService).ensureBundled() } }
                .onFailure { if(it is CancellationException) throw it }
        }
        scope.launch { while(isActive) {
            try { Bootstrap(this@HostService).restore();desktop.ensure();PairingNotification.clear(this@HostService) }
            catch(t:Exception) { if(t is CancellationException) throw t }
            updateReadiness()
            if(dev.pal.android.helper.HelperProvider.shell==null && prefs.getLong("pairing.expires",0)>System.currentTimeMillis()) {
                runCatching { Bootstrap(this@HostService).discoverPorts("_adb-tls-pairing._tcp.",2000).firstOrNull() }
                    .getOrNull()?.let { PairingNotification.show(this@HostService,it) }
            }
            delay(3000)
        } }
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        chat.connect()
        if(intent?.action=="pal.PAIR") {
            val port=intent.getIntExtra("port",0);val code=intent.getStringExtra("code").orEmpty()
            intent.removeExtra("code")
            if(port in 1..65535 && code.matches(Regex("[0-9]{6}"))) scope.launch {
                try { Bootstrap(this@HostService).pair(port,code);PairingNotification.clear(this@HostService);getSharedPreferences("pal",0).edit().remove("pairing.expires").apply();health="Paired" }
                catch(t:Exception) { if(t is CancellationException) throw t;health="Pairing failed; reopen pairing code and retry" }
            }
        }
        return START_STICKY
    }
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onDestroy() { instance=null;rpc.stop();chat.close();desktop.close();runCatching { dev.pal.android.helper.HelperProvider.shell?.shutdown() };scope.cancel();super.onDestroy() }
}
class BootReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED) && context.getSharedPreferences("pal",0).getBoolean("enabled",false))
            try { context.startForegroundService(Intent(context,HostService::class.java)) }
            catch(e:IllegalStateException) { recovery(context) }
            catch(e:SecurityException) { recovery(context) }
    }
    private fun recovery(context:Context) {
        val notifications=context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("pal","Pal",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(context,10,Intent(context,MainActivity::class.java).putExtra("open_settings",true),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if(Build.VERSION.SDK_INT<33 || context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")==PackageManager.PERMISSION_GRANTED)
            notifications.notify(1,Notification.Builder(context,"pal").setSmallIcon(R.drawable.ic_pal).setContentTitle("Pal 等待恢复")
                .setContentText("系统暂停了后台启动，点此打开 Pal 恢复连接").setContentIntent(open).setAutoCancel(true).build())
    }
}
