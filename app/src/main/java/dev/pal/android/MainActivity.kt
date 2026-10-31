// SPDX-License-Identifier: MIT
package dev.pal.android

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.View
import android.widget.*
import dev.pal.android.helper.*
import kotlinx.coroutines.*

/** Native renderer. It consumes contracts and never owns channel or microphone resources. */
class MainActivity:Activity() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    private val handler=Handler(Looper.getMainLooper())
    private lateinit var page:FrameLayout
    private var subscription:Job?=null
    private var preview:DesktopDisplay?=null
    private var desktopVisible=false
    private var resumed=false
    private var importStatus=""
    private var refreshSettings=false
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        root.setOnApplyWindowInsetsListener { v,i->val bars=i.getInsets(android.view.WindowInsets.Type.systemBars());v.setPadding(bars.left,bars.top,bars.right,maxOf(bars.bottom,i.getInsets(android.view.WindowInsets.Type.ime()).bottom));i }
        val tabs=LinearLayout(this)
        for((label,action) in listOf("对话" to ::chat,"桌面" to ::desktop,"设置" to ::settings)) tabs.addView(Button(this).apply { text=label;setOnClickListener { action() } },LinearLayout.LayoutParams(0,-2,1f))
        page=FrameLayout(this);root.addView(tabs);root.addView(page,LinearLayout.LayoutParams(-1,0,1f));setContentView(root)
        if(getSharedPreferences("pal",0).getBoolean("enabled",false)) startHost()
        if(getSharedPreferences("pal",0).getString("channel.url","").isNullOrBlank()) settings() else chat()
    }
    private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(8),dp(12),dp(12)) }
    private fun LinearLayout.button(label:String,action:()->Unit) { addView(Button(this@MainActivity).apply { text=label;setOnClickListener { action() } }) }
    private fun LinearLayout.label(value:String,size:Float=16f) { addView(TextView(this@MainActivity).apply { text=value;textSize=size;setPadding(0,dp(8),0,dp(8)) }) }
    private fun show(view:View) { desktopVisible=false;preview?.preview(false);preview=null;subscription?.cancel();subscription=null;handler.removeCallbacksAndMessages(null);page.removeAllViews();page.addView(view) }
    private fun startHost() { getSharedPreferences("pal",0).edit().putBoolean("enabled",true).apply();startForegroundService(Intent(this,HostService::class.java)) }
    private fun chat() {
        startHost()
        val root=column();val status=TextView(this);root.addView(status)
        val scroll=ScrollView(this);val rows=column();scroll.addView(rows);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val entry=LinearLayout(this);val input=EditText(this).apply { hint="给 Pal 发消息";minLines=1;maxLines=4 };entry.addView(input,LinearLayout.LayoutParams(0,-2,1f))
        entry.addView(Button(this).apply { text="发送";setOnClickListener { if(HostService.instance?.chat?.text(input.text.toString())==true) input.text.clear() else Toast.makeText(this@MainActivity,"未发送，请检查连接",Toast.LENGTH_SHORT).show() } });root.addView(entry);show(root)
        subscription=scope.launch {
            while(HostService.instance==null) delay(50)
            HostService.instance!!.chat.state.collect { view->
                status.text=when(val link=view.link) { LinkState.Online->"已连接 Pal";LinkState.Connecting->"正在连接…";is LinkState.Offline->link.reason }
                rows.removeAllViews()
                for(message in view.messages) {
                    val caption=if(message.role==Role.USER) "你" else "Pal"
                    val stateText=when(message.phase) { InputPhase.SENDING->" · 发送中";InputPhase.QUEUED->" · 等待接纳";InputPhase.ADMITTED->" · Pal 正在处理";InputPhase.ROUTED->" · 已加入原入口的对话";InputPhase.UNKNOWN->" · 结果未知，请确认后再发";InputPhase.COMPLETE->"" }
                    rows.label(caption+stateText,13f)
                    rows.addView(TextView(this@MainActivity).apply { text=message.text;textSize=18f;setTextIsSelectable(true);setPadding(dp(12),dp(10),dp(12),dp(10));setBackgroundColor(if(message.role==Role.USER) 0xffe6f2ff.toInt() else 0xffeeeeee.toInt()) })
                }
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
        }
    }
    private fun desktop() {
        val root=column();val status=TextView(this);root.addView(status)
        root.button("接管当前应用") { scope.launch { runCatching { HostService.instance!!.rpc.controller.exclusive { HostService.instance!!.desktop.takeOver() } }.onFailure { status.text=it.message } } }
        root.button("交还 Pal") { scope.launch { runCatching { HostService.instance!!.rpc.controller.exclusive { HostService.instance!!.desktop.returnControl() } }.onFailure { status.text=it.message } } }
        val image=ImageView(this).apply { adjustViewBounds=true };root.addView(image,LinearLayout.LayoutParams(-1,0,1f));show(root);desktopVisible=true
        val update=object:Runnable { override fun run() {
            val host=HostService.instance;status.text=host?.health ?: "请先启动 Pal"
            val display=host?.desktop?.display
            if(preview!==display) { preview?.preview(false);preview=display }
            display?.preview(resumed);image.setImageBitmap(display?.frames?.value);handler.postDelayed(this,333)
        } };handler.post(update)
    }
    private fun settings() {
        val root=column();val scroll=ScrollView(this);scroll.addView(root);show(scroll)
        val prefs=getSharedPreferences("pal",0);val policy=VoiceSettings(this)
        root.label("连接 Pal",22f)
        val url=EditText(this).apply { hint="ws://Pal 地址:8767/v1/channel";isSingleLine=true;setText(prefs.getString("channel.url","")) };root.addView(url)
        val token=EditText(this).apply { hint="channel 配对 token";isSingleLine=true;inputType=129;setText(prefs.getString("channel.token","")) };root.addView(token)
        root.button("保存连接并启动") {
            val value=url.text.toString().trim();val parsed=Uri.parse(value)
            if(parsed.scheme !in setOf("ws","wss") || parsed.host.isNullOrBlank() || parsed.userInfo!=null || parsed.path!="/v1/channel" || token.text.length<32) { Toast.makeText(this,"请填写有效的手机 channel 地址和 token",Toast.LENGTH_LONG).show();return@button }
            prefs.edit().putString("channel.url",value).putString("channel.token",token.text.toString().trim()).apply();startHost()
            if(Build.VERSION.SDK_INT>=33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"),12)
        }
        root.label("后台桌面",22f)
        root.button("启用无障碍") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        root.button("本机无线 ADB 配对") {
            startHost();prefs.edit().putLong("pairing.expires",System.currentTimeMillis()+300000).apply();PairingNotification.show(this,force=true)
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        }
        root.label("在系统配对窗口保持打开时，下拉 Pal 通知输入配对端口和六位码。ADB 仅用于启动后台桌面 helper。")
        val connectionPort=EditText(this).apply { hint="无线调试连接端口（自动发现失败时填写）";inputType=2 };root.addView(connectionPort)
        root.button("保存连接端口并恢复桌面") { connectionPort.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }?.let { Bootstrap(this).connectionPort(it);startHost() } }
        root.button("复制手机 RPC 配置") {
            val secret=prefs.getString("token",null) ?: return@button
            val addresses=java.net.NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.filter { it is java.net.Inet4Address && !it.isLoopbackAddress }.mapNotNull { it.hostAddress }.toList()
            val ip=addresses.firstOrNull { it.startsWith("100.") } ?: addresses.firstOrNull() ?: "PHONE_IP"
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pal RPC","protocol = \"pal.android.v1\"\nurl = \"http://$ip:8780\"\ntoken = \"$secret\"\n"))
        }
        root.label("声音",22f)
        root.addView(Switch(this).apply {
            text="声音录入 · Hey Pal";isChecked=policy.read().recording
            setOnCheckedChangeListener { _,checked->if(checked) {
                if(policy.read().speaker is SpeakerPolicy.Off) AlertDialog.Builder(this@MainActivity).setTitle("是否先录入声纹？").setMessage("声纹可过滤其他说话人；也可以明确选择不启用过滤。")
                    .setPositiveButton("录入或导入声纹") { _,_->isChecked=false;wizard(true) }
                    .setNegativeButton("暂不使用声纹") { _,_->policy.recording(true);startVoice() }
                    .setOnCancelListener { isChecked=false }.show()
                else { policy.recording(true);startVoice() }
            } else { policy.recording(false);stopService(Intent(this@MainActivity,VoiceService::class.java)) } }
        })
        root.addView(Switch(this).apply { text="播报语音请求的最终回复";isChecked=policy.read().playback;setOnCheckedChangeListener { _,on->policy.playback(on);if(!on) HostService.instance?.chat?.stopSpeech() } })
        root.button("录入或重新录入声纹") { wizard(false) }
        root.button("关闭声纹过滤") { policy.recording(false);stopService(Intent(this,VoiceService::class.java));policy.speaker(SpeakerPolicy.Off);settings() }
        root.button("导入语音模型包") {
            policy.recording(false);stopService(Intent(this,VoiceService::class.java))
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE),10)
        }
        root.button("测试播报") { HostService.instance?.chat?.testSpeech() }
        val status=TextView(this);root.addView(status)
        root.button("停止手机宿主") { prefs.edit().putBoolean("enabled",false).apply();policy.recording(false);stopService(Intent(this,VoiceService::class.java));stopService(Intent(this,HostService::class.java));settings() }
        val update=object:Runnable { override fun run() { status.text="${HostService.instance?.health ?: "宿主已停止"}\n${voiceLabel(VoiceService.phase.value)}\n播报：${HostService.instance?.chat?.speechEngine().orEmpty()}\n$importStatus";handler.postDelayed(this,500) } };handler.post(update)
    }
    private fun wizard(enable:Boolean) { refreshSettings=true;startActivity(Intent(this,VoiceWizardActivity::class.java).putExtra("enable_input",enable)) }
    private fun startVoice() {
        if(checkSelfPermission("android.permission.RECORD_AUDIO")!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf("android.permission.RECORD_AUDIO"),11)
        else { startHost();startForegroundService(Intent(this,VoiceService::class.java)) }
    }
    override fun onResume() { super.onResume();resumed=true;if(refreshSettings) { refreshSettings=false;settings() };if(VoiceSettings(this).read().recording && checkSelfPermission("android.permission.RECORD_AUDIO")==PackageManager.PERMISSION_GRANTED) startVoice() }
    override fun onPause() { resumed=false;preview?.preview(false);super.onPause() }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==11) { if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED) startVoice() else { VoiceSettings(this).recording(false);settings() } }
    }
    @Deprecated("Activity result") override fun onActivityResult(code:Int,result:Int,data:Intent?) {
        super.onActivityResult(code,result,data)
        if(code!=10 || result!=RESULT_OK) return
        val uri=data?.data ?: data?.clipData?.takeIf { it.itemCount==1 }?.getItemAt(0)?.uri ?: return
        importStatus="正在校验语音模型…"
        scope.launch {
            try { withContext(Dispatchers.IO) { AudioOwnership.use(AudioOwner.MODEL_IMPORT) { ModelRepository(this@MainActivity).import(uri) } };importStatus="语音模型已导入" }
            catch(e:Exception) { if(e is CancellationException) throw e;importStatus="模型导入失败：${e.message}" }
        }
    }
    override fun onDestroy() { subscription?.cancel();preview?.preview(false);scope.cancel();handler.removeCallbacksAndMessages(null);super.onDestroy() }
}
fun voiceLabel(phase:VoicePhase):String=when(phase) {
    VoicePhase.Disabled->"录音已关闭"
    VoicePhase.Preparing->"正在准备语音模型"
    is VoicePhase.Listening->"正在等待 Hey Pal"+when(val last=phase.last) { VoiceOutcome.None->"";VoiceOutcome.Submitted->" · 上段语音已发送";is VoiceOutcome.Rejected->" · ${last.reason}" }
    VoicePhase.Capturing->"正在录音"
    VoicePhase.Recognizing->"正在识别"
    is VoicePhase.Failed->"录音不可用：${phase.reason}"
}
class WorkspaceHomeActivity:Activity() {
    override fun onCreate(state:Bundle?) { super.onCreate(state);setContentView(TextView(this).apply { text="Pal 的后台桌面\n等待打开应用";textSize=26f;gravity=android.view.Gravity.CENTER }) }
}
