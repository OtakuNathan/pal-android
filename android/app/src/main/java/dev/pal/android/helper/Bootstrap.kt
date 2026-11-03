// SPDX-License-Identifier: MIT
package dev.pal.android.helper

import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Process
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit

sealed interface PrivilegeState {
    data object PairingRequired:PrivilegeState
    data object Connecting:PrivilegeState
    data object Ready:PrivilegeState
    data class Unavailable(val reason:String):PrivilegeState
}

/** Local ADB is only the bootstrap transport. It never implements ordinary UI commands. */
class Bootstrap(private val context:Context) {
    companion object {
        private val gate=Mutex()
        @Volatile var state:PrivilegeState=PrivilegeState.PairingRequired;private set
        private const val PAIR_FLAG="privilege.v2.paired"
        private const val PORT="privilege.v2.port"
    }
    private val prefs=context.getSharedPreferences("pal",0)
    suspend fun pair(port:Int,code:String)=withContext(Dispatchers.IO) { gate.withLock {
        require(port in 1..65535 && code.matches(Regex("[0-9]{6}")))
        val adb=LocalAdbIdentity()
        try {
            check(adb.pair("127.0.0.1",port,code)) { "Android rejected the pairing code" }
            prefs.edit().putBoolean(PAIR_FLAG,true).apply()
        } finally { runCatching { adb.disconnect() } }
        restoreLocked()
    } }
    suspend fun restore()=withContext(Dispatchers.IO) { gate.withLock { restoreLocked() } }
    private suspend fun restoreLocked() {
        if(HelperProvider.shell!=null) { state=PrivilegeState.Ready;return }
        if(!prefs.getBoolean(PAIR_FLAG,false)) { state=PrivilegeState.PairingRequired;return }
        state=PrivilegeState.Connecting
        try {
            if(context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")==PackageManager.PERMISSION_GRANTED)
                Settings.Global.putInt(context.contentResolver,"adb_wifi_enabled",1)
            val candidates=linkedSetOf<Int>()
            prefs.getInt(PORT,0).takeIf { it in 1..65535 }?.let(candidates::add)
            candidates.addAll(discoverPorts("_adb-tls-connect._tcp.",2500))
            var connected=false;var last:Exception?=null
            for(port in candidates) {
                val adb=LocalAdbIdentity()
                try {
                    if(!adb.connect("127.0.0.1",port)) continue
                    prefs.edit().putInt(PORT,port).apply()
                    val apk=context.applicationInfo.sourceDir.replace("'","'\\''")
                    // Keep one owned interactive stream until authenticated handoff.
                    // libADB reports a short shell command's EOF as IOException;
                    // grant and bootstrap therefore share this live stream.
                    val command="pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS >/dev/null 2>&1; read -r capability; (printf '%s\\n' \"\$capability\" | CLASSPATH='$apk' setsid app_process /system/bin --nice-name=pal-helper dev.pal.android.helper.HelperMain ${context.packageName} ${Process.myUid()} >/dev/null 2>&1 &); read -r finished"
                    adb.openStream("shell:$command").use { stream ->
                        stream.openOutputStream().apply { write((HelperProvider.issueNonce()+"\n").toByteArray());flush() }
                        withTimeout(10000) { while(HelperProvider.shell==null) delay(50) }
                    }
                    connected=true;break
                } catch(e:Exception) { if(e is CancellationException) throw e;last=e }
                finally { runCatching { adb.disconnect() } }
            }
            check(connected) { last?.message ?: "No local ADB connection. Enter this phone's connection port in setup." }
            state=PrivilegeState.Ready
        } catch(e:Exception) { if(e is CancellationException) throw e;state=PrivilegeState.Unavailable(e.message ?: "ADB unavailable");throw e }
    }
    fun connectionPort(port:Int) { require(port in 1..65535);prefs.edit().putInt(PORT,port).apply() }
    @Suppress("DEPRECATION")
    suspend fun discoverPorts(type:String,timeoutMs:Long):Set<Int> {
        val nsd=context.getSystemService(NsdManager::class.java)
        val found=Channel<Int>(8);val result=linkedSetOf<Int>()
        val listener=object:NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t:String) {}
            override fun onDiscoveryStopped(t:String) {}
            override fun onStartDiscoveryFailed(t:String,error:Int) { found.close() }
            override fun onStopDiscoveryFailed(t:String,error:Int) {}
            override fun onServiceLost(info:NsdServiceInfo) {}
            override fun onServiceFound(info:NsdServiceInfo) {
                nsd.resolveService(info,object:NsdManager.ResolveListener {
                    override fun onResolveFailed(i:NsdServiceInfo,error:Int) {}
                    override fun onServiceResolved(i:NsdServiceInfo) { if(i.port in 1..65535) found.trySend(i.port) }
                })
            }
        }
        try {
            nsd.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,listener)
            withTimeoutOrNull(timeoutMs) { for(port in found) { result+=port;if(result.size>=8) break } }
        } finally { runCatching { nsd.stopServiceDiscovery(listener) };found.close() }
        return result
    }
}

/** Android Keystore owns the non-exportable identity; no copied key format or crypto. */
internal class LocalAdbIdentity:AbsAdbConnectionManager() {
    private val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val alias="pal.local-adb.v2"
    init {
        if(!store.containsAlias(alias)) {
            val generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA,"AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA1,KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1,KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generator.generateKeyPair()
        }
        setApi(android.os.Build.VERSION.SDK_INT);setHostAddress("127.0.0.1");setTimeout(5,TimeUnit.SECONDS);setThrowOnUnauthorised(true)
    }
    public override fun getPrivateKey():PrivateKey=store.getKey(alias,null) as PrivateKey
    public override fun getCertificate():Certificate=store.getCertificate(alias)
    override fun getDeviceName()="Pal Android"
}
