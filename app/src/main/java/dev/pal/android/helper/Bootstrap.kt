package dev.pal.android.helper

import android.content.Context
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
        val ports=finder.findPorts("_adb-tls-connect._tcp.",4000)
        var failure:Exception?=null
        for(port in ports) try {
            AdbConnection.open("127.0.0.1",port,AndroidAdb.tls(AndroidAdb.identity(context))).use { connection ->
                connection.exec("pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS").readText()
                val apk=context.applicationInfo.sourceDir.replace("'","'\\''")
                val command="read n; (echo \"\$n\" | CLASSPATH='$apk' setsid app_process /system/bin --nice-name=pal-helper dev.pal.android.helper.HelperMain ${context.packageName} ${Process.myUid()} >/dev/null 2>&1 &); read _"
                connection.exec(command).use { stream ->
                    stream.write((HelperProvider.issueNonce()+"\n").toByteArray())
                    withTimeout(10000) { while(HelperProvider.shell==null) delay(100) }
                }
            }
            return
        } catch(t:Exception) { if(t is CancellationException) throw t;failure=t }
        throw failure ?: IllegalStateException("Enable wireless debugging and pair Pal on this phone")
    }
}
