package dev.pal.android

import android.app.Activity
import android.content.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.View
import android.webkit.*
import android.widget.*
import androidx.webkit.*
import dev.pal.android.helper.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream

class MainActivity:Activity() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    private lateinit var content:FrameLayout
    private var web:WebView?=null
    @Volatile private var modelStatus=""
    private val handler=Handler(Looper.getMainLooper())
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        root.setOnApplyWindowInsetsListener { view,insets -> val bars=insets.getInsets(android.view.WindowInsets.Type.systemBars());view.setPadding(bars.left,bars.top,bars.right,maxOf(bars.bottom,insets.getInsets(android.view.WindowInsets.Type.ime()).bottom));insets }
        val tabs=LinearLayout(this)
        fun tab(label:String,show:()->Unit) { tabs.addView(Button(this).apply { text=label;setOnClickListener { show() } },LinearLayout.LayoutParams(0,-2,1f)) }
        tab("Pal",::chat);tab("桌面",::desktop);tab("设置",::settings)
        content=FrameLayout(this)
        root.addView(tabs);root.addView(content,LinearLayout.LayoutParams(-1,0,1f));setContentView(root)
        if(getSharedPreferences("pal",0).getBoolean("enabled",false)) startHost()
        if(getSharedPreferences("pal",0).getString("chat_url","").isNullOrBlank()) settings() else chat()
    }
    private fun show(view:View) { web?.let { HostService.instance?.chat?.observer=null;it.destroy() };web=null;handler.removeCallbacksAndMessages(null);content.removeAllViews();content.addView(view) }
    private fun startHost() { getSharedPreferences("pal",0).edit().putBoolean("enabled",true).apply();startForegroundService(Intent(this,HostService::class.java)) }
    private fun chat() {
        val view=WebView(this);show(view);web=view
        view.settings.javaScriptEnabled=true;view.settings.domStorageEnabled=true
        view.settings.allowFileAccess=false;view.settings.allowContentAccess=false
        val loader=WebViewAssetLoader.Builder().addPathHandler("/assets/",WebViewAssetLoader.AssetsPathHandler(this)).build()
        view.webViewClient=object:WebViewClient() {
            override fun shouldInterceptRequest(v:WebView,r:WebResourceRequest)=loader.shouldInterceptRequest(r.url)
            override fun shouldOverrideUrlLoading(v:WebView,r:WebResourceRequest):Boolean {
                if(r.url.host=="appassets.androidplatform.net") return false
                if(r.url.scheme in setOf("https","http")) startActivity(Intent(Intent.ACTION_VIEW,r.url))
                return true
            }
        }
        if(!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) { settings();Toast.makeText(this,"Update Android System WebView",Toast.LENGTH_LONG).show();return }
        WebViewCompat.addWebMessageListener(view,"PalBridge",setOf("https://appassets.androidplatform.net")) { _,message,_,mainFrame,_ ->
            if(mainFrame) {
                val raw=message.data.orEmpty()
                if(runCatching { JSONObject(raw).optString("type") }.getOrNull()=="native_ready") {
                    HostService.instance?.chat?.attach { frame -> handler.post { if(web===view) view.evaluateJavascript("window.PAL_NATIVE_TRANSPORT.receive(${JSONObject.quote(frame)})",null) } }
                } else if(HostService.instance?.chat?.send(raw)!=true) Toast.makeText(this,"Offline: message was not sent",Toast.LENGTH_SHORT).show()
            }
        }
        view.loadUrl("https://appassets.androidplatform.net/assets/avatar/index.html")
    }
    private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(20,16,20,16) }
    private fun LinearLayout.button(label:String,action:()->Unit) { addView(Button(this@MainActivity).apply { text=label;setOnClickListener { action() } }) }
    private fun desktop() {
        val root=column();val status=TextView(this);val image=ImageView(this).apply { adjustViewBounds=true }
        root.addView(status)
        root.button("接管当前应用") {
            val host=HostService.instance ?: return@button
            host.desktop.pause()
            scope.launch(Dispatchers.IO) {
                runCatching { host.rpc.controller.barrier {
                    val shell=HelperProvider.shell ?: error("Helper unavailable")
                    val display=host.desktop.display ?: error("Desktop unavailable")
                    host.desktop.handedDisplay=display.displayId;host.desktop.handedTask=shell.topTask(host.desktop.handedDisplay)
                    require(host.desktop.handedTask>=0);shell.moveTask(host.desktop.handedTask,0)
                } }.onFailure { withContext(Dispatchers.Main) { status.text=it.message } }
            }
        }
        root.button("交还 Pal") {
            val host=HostService.instance ?: return@button
            scope.launch(Dispatchers.IO) {
                runCatching { host.rpc.controller.barrier {
                    if(host.desktop.handedTask>=0) { require(host.desktop.display?.displayId==host.desktop.handedDisplay);HelperProvider.shell!!.moveTask(host.desktop.handedTask,host.desktop.handedDisplay);host.desktop.handedTask=-1 }
                    host.desktop.resume()
                } }.onFailure { withContext(Dispatchers.Main) { status.text=it.message } }
            }
        }
        root.addView(image,LinearLayout.LayoutParams(-1,0,1f));show(root)
        val update=object:Runnable { override fun run() { val host=HostService.instance;status.text=host?.health ?: "Start Pal in settings";image.setImageBitmap(host?.desktop?.display?.frames?.value);handler.postDelayed(this,300) } };handler.post(update)
    }
    private fun settings() {
        val scroll=ScrollView(this);val root=column();scroll.addView(root);show(scroll)
        val prefs=getSharedPreferences("pal",0)
        val url=EditText(this).apply { hint="Desktop avatar WebSocket URL";setText(prefs.getString("chat_url",""));isSingleLine=true };root.addView(url)
        root.button("保存连接并启动 Pal") {
            val parsed=Uri.parse(url.text.toString().trim())
            if(parsed.scheme !in setOf("ws","wss") || parsed.host.isNullOrEmpty() || parsed.userInfo!=null || runCatching { okhttp3.Request.Builder().url(url.text.toString().trim()).build() }.isFailure) { Toast.makeText(this,"Use ws://host:port or wss://host",Toast.LENGTH_LONG).show();return@button }
            prefs.edit().putString("chat_url",url.text.toString().trim()).apply();startHost()
            if(Build.VERSION.SDK_INT>=33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"),1)
        }
        root.button("启用无障碍") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        root.button("无线调试设置") { PairingNotification.show(this);startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        root.addView(TextView(this).apply { text="在系统打开配对码窗口后，下拉通知，在 Pal 通知中输入配对码；未自动发现时输入“端口 配对码”。也可分屏填写下面的端口和配对码。" })
        val port=EditText(this).apply { hint="本机无线调试配对端口";inputType=2 };root.addView(port)
        val code=EditText(this).apply { hint="配对码";inputType=2 };root.addView(code)
        val status=TextView(this);root.addView(status)
        root.button("配对并启动后台桌面") { scope.launch {
            status.text="Pairing…"
            runCatching { Bootstrap(this@MainActivity).pair(port.text.toString().toInt(),code.text.toString()) }
                .onSuccess { code.text.clear();status.text="Paired";startHost() }.onFailure { status.text=it.message }
        } }
        root.button("复制手机 RPC 配置") {
            val token=prefs.getString("token",null) ?: return@button
            val addresses=java.net.NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.filter { it is java.net.Inet4Address && !it.isLoopbackAddress }.map { it.hostAddress!! }.toList()
            val ip=addresses.firstOrNull { it.startsWith("100.") } ?: addresses.firstOrNull() ?: "PHONE_IP"
            val config="url = \"http://$ip:8780\"\ntoken = \"$token\"\n"
            getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pal RPC config",config))
            Toast.makeText(this,"Copied; save in Pal android_browser config.toml",Toast.LENGTH_LONG).show()
        }
        root.button("导入语音模型包") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE),10) }
        root.button("开启 Hey Pal") { startHost();if(checkSelfPermission("android.permission.RECORD_AUDIO")!=android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf("android.permission.RECORD_AUDIO"),2) else startForegroundService(Intent(this,VoiceService::class.java)) }
        root.button("测试语音播放") { HostService.instance?.chat?.testSpeech() }
        root.button("关闭 Hey Pal") { stopService(Intent(this,VoiceService::class.java));HostService.instance?.chat?.stopSpeech() }
        root.button("停止 Pal") { prefs.edit().putBoolean("enabled",false).apply();stopService(Intent(this,VoiceService::class.java));stopService(Intent(this,HostService::class.java)) }
        val update=object:Runnable { override fun run() { status.text="${HostService.instance?.health ?: "Stopped"}\nVoice: ${VoiceService.state}\nSpeech: ${HostService.instance?.chat?.speechEngine().orEmpty()}\n$modelStatus";handler.postDelayed(this,1000) } };handler.post(update)
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==2 && grantResults.firstOrNull()==0) startForegroundService(Intent(this,VoiceService::class.java))
    }
    @Deprecated("Activity result bridge") override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=10 || resultCode!=RESULT_OK) return
        val uri=data?.data ?: data?.clipData?.takeIf { it.itemCount==1 }?.getItemAt(0)?.uri
        if(uri==null) { modelStatus="未收到所选模型文件";return }
        modelStatus="正在校验并导入语音模型…"
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { importModels(uri) } }
                .onSuccess { modelStatus="语音模型已导入" }
                .onFailure { modelStatus="模型导入失败：${it.message}" }
        }
    }
    private fun importModels(uri:Uri) {
        val staging=File(filesDir,"models-staging");staging.deleteRecursively();staging.mkdirs()
        val allowed=setOf("encoder.onnx","decoder.onnx","joiner.onnx","tokens.txt","keywords.txt","ggml-base.bin","silero.bin","speaker.onnx","voiceprint.json","manifest.json")
        try {
            var total=0L
            ZipInputStream(contentResolver.openInputStream(uri)).use { zip ->
                while(true) {
                    val entry=zip.nextEntry ?: break
                    require(entry.name in allowed && !entry.isDirectory) { "Unexpected model archive entry" }
                    File(staging,entry.name).outputStream().use { out -> val buffer=ByteArray(65536);while(true) { val n=zip.read(buffer);if(n<0) break;total+=n;require(total<=600L*1024*1024);out.write(buffer,0,n) } }
                }
            }
            val manifest=JSONObject(File(staging,"manifest.json").readText())
            for(name in allowed-setOf("manifest.json","voiceprint.json","speaker.onnx")) require(manifest.has(name)) { "Missing model: $name" }
            for(name in manifest.keys()) {
                require(name in allowed && name!="manifest.json")
                val digest=java.security.MessageDigest.getInstance("SHA-256")
                File(staging,name).inputStream().use { input -> val b=ByteArray(65536);while(true) { val n=input.read(b);if(n<0) break;digest.update(b,0,n) } }
                require(digest.digest().joinToString("") { "%02x".format(it) }==manifest.getString(name)) { "Model checksum failed: $name" }
            }
            stopService(Intent(this,VoiceService::class.java))
            val dest=File(filesDir,"models");val old=File(filesDir,"models-old");old.deleteRecursively()
            if(dest.exists()) check(dest.renameTo(old));check(staging.renameTo(dest));old.deleteRecursively()
        } finally { staging.deleteRecursively() }
    }
    override fun onDestroy() { HostService.instance?.chat?.observer=null;web?.destroy();scope.cancel();handler.removeCallbacksAndMessages(null);super.onDestroy() }
}
class WorkspaceHomeActivity:Activity() {
    override fun onCreate(state:Bundle?) { super.onCreate(state);setContentView(TextView(this).apply { text="Pal 的桌面\n等待 Pal 启动应用";textSize=28f;gravity=android.view.Gravity.CENTER }) }
}
