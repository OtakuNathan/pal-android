package dev.pal.android

import android.app.*
import android.content.*
import android.os.*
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
    override fun onCreate() {
        super.onCreate();instance=this
        val prefs=getSharedPreferences("pal",0)
        val token=prefs.getString("token",null) ?: ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }.also { prefs.edit().putString("token",it).apply() }
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("pal","Pal",NotificationManager.IMPORTANCE_LOW))
        val intent=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val notification=Notification.Builder(this,"pal").setSmallIcon(R.drawable.ic_pal).setContentTitle("Pal is running").setContentText("Phone control and companion").setContentIntent(intent).setOngoing(true).build()
        ServiceCompat.startForeground(this,1,notification,if(Build.VERSION.SDK_INT>=34) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        desktop=Desktop(this);chat=ChatConnection(this,scope)
        rpc=RpcServer(this,desktop,token);rpc.start(5000,false)
        scope.launch {
            runCatching { AudioOwnership.use(AudioOwner.MODEL_IMPORT) { ModelRepository(this@HostService).ensureBundled() } }
                .onFailure { if(it is CancellationException) throw it }
        }
        scope.launch { while(isActive) {
            try { Bootstrap(this@HostService).restore();desktop.ensure();PairingNotification.clear(this@HostService);health=if(Build.VERSION.SDK_INT>=34) "Desktop ready" else "Compatibility mode: main-screen focus may change" }
            catch(t:Exception) { if(t is CancellationException) throw t;health=t.message ?: "Desktop unavailable" }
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
            runCatching { context.startForegroundService(Intent(context,HostService::class.java)) }
    }
}
