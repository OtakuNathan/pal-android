package dev.pal.android.helper

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.io.File
import android.os.Process
import android.provider.Settings
import dev.pal.android.adb.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class Bootstrap(private val context:Context) {
    companion object { private val gate=Mutex() }
    private val prefs=context.getSharedPreferences("pal",0)
    private val finder=NsdAdbServiceFinder(context)
    suspend fun pair(port:Int,code:String)=withContext(Dispatchers.IO) { gate.withLock {
        AdbPairing(AndroidAdb.tls(AndroidAdb.identity(context))).pair("127.0.0.1",port,code)
        prefs.edit().putBoolean("paired",true).apply()
        restoreLocked()
    } }
    suspend fun restore()=withContext(Dispatchers.IO) { gate.withLock { restoreLocked() } }
    private suspend fun restoreLocked() {
        if(HelperProvider.shell!=null || !prefs.getBoolean("paired",false)) return
        if(context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")==android.content.pm.PackageManager.PERMISSION_GRANTED)
            Settings.Global.putInt(context.contentResolver,"adb_wifi_enabled",1)
        val cache=object:PortCache {
            override fun load()=prefs.getInt("adb_connect_port",0).takeIf { it in 1..65535 }
            override fun save(port:Int) { prefs.edit().putInt("adb_connect_port",port).apply() }
        }
        val scan=LocalPortScan(NioPortScanner(),::localHosts,
            { LocalPortScan.parseRange(runCatching { File("/proc/sys/net/ipv4/ip_local_port_range").readText() }.getOrNull()) },
            ownPorts={ OwnListeningPorts.snapshot()+8780 })
        val connection=AdbConnectPort(::tlsPort,finder,cache,scan=scan).connect { host,port ->
            AdbConnection.open(host,port,AndroidAdb.tls(AndroidAdb.identity(context)))
        }
        connection.use {
            connection.exec("pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS").readText()
            val apk=context.applicationInfo.sourceDir.replace("'","'\\''")
            val command="read n; (echo \"\$n\" | CLASSPATH='$apk' setsid app_process /system/bin --nice-name=pal-helper dev.pal.android.helper.HelperMain ${context.packageName} ${Process.myUid()} >/dev/null 2>&1 &); read _"
            connection.exec(command).use { stream ->
                stream.write((HelperProvider.issueNonce()+"\n").toByteArray())
                withTimeout(10000) { while(HelperProvider.shell==null) delay(100) }
            }
        }
    }
    @Suppress("DEPRECATION")
    private fun localHosts():List<String> = listOf("127.0.0.1")+runCatching {
        val manager=context.getSystemService(ConnectivityManager::class.java)
        manager.allNetworks.filter { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true }
            .flatMap { manager.getLinkProperties(it)?.linkAddresses.orEmpty() }
            .mapNotNull { (it.address as? Inet4Address)?.hostAddress }
    }.getOrDefault(emptyList())
    @SuppressLint("PrivateApi")
    private fun tlsPort():Int? = runCatching {
        (Class.forName("android.os.SystemProperties").getMethod("get",String::class.java)
            .invoke(null,"service.adb.tls.port") as? String)?.toIntOrNull()
    }.getOrNull()
}
