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
import java.security.SecureRandom
import java.util.UUID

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
    private var modelMaintenance:AutoCloseable?=null
    private var modelPickerPending=false
    private var avatar:PalAvatarView?=null
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        root.setOnApplyWindowInsetsListener { v,i->val bars=i.getInsets(android.view.WindowInsets.Type.systemBars());v.setPadding(bars.left,bars.top,bars.right,maxOf(bars.bottom,i.getInsets(android.view.WindowInsets.Type.ime()).bottom));i }
        val tabs=LinearLayout(this)
        for((label,action) in listOf("对话" to ::chat,"桌面" to ::desktop,"设置" to ::settings)) tabs.addView(Button(this).apply { text=label;setOnClickListener { action() } },LinearLayout.LayoutParams(0,-2,1f))
        page=FrameLayout(this);root.addView(tabs);root.addView(page,LinearLayout.LayoutParams(-1,0,1f));setContentView(root)
        modelPickerPending=state?.getBoolean("model_picker_pending",false)==true
        if(modelPickerPending) modelMaintenance=AudioMaintenance.acquire(AudioOwner.MODEL_IMPORT)
        scope.launch { AudioMaintenance.owners.collect { if(it.isEmpty()) restoreVoice() } }
        if(getSharedPreferences("pal",0).getBoolean("enabled",false)) startHost()
        if(intent.getBooleanExtra("open_settings",false) || getSharedPreferences("pal",0).getString("channel.url","").isNullOrBlank()) settings() else chat()
    }
    private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(8),dp(12),dp(12)) }
    private fun LinearLayout.button(label:String,action:()->Unit) { addView(Button(this@MainActivity).apply { text=label;setOnClickListener { action() } }) }
    private fun LinearLayout.label(value:String,size:Float=16f) { addView(TextView(this@MainActivity).apply { text=value;textSize=size;setPadding(0,dp(8),0,dp(8)) }) }
    private fun show(view:View) { avatar?.pause();avatar=null;desktopVisible=false;preview?.preview(false);preview=null;subscription?.cancel();subscription=null;handler.removeCallbacksAndMessages(null);page.removeAllViews();page.addView(view) }
    private fun startHost() { getSharedPreferences("pal",0).edit().putBoolean("enabled",true).apply();startForegroundService(Intent(this,HostService::class.java)) }
    private fun chat() {
        startHost()
        val root=column();val status=TextView(this);root.addView(status)
        val voice=TextView(this);root.addView(voice)
        val cancel=Button(this).apply { text="取消本次录音";visibility=View.GONE;setOnClickListener { VoiceService.cancelCapture() } };root.addView(cancel)
        val commands=Button(this).apply { text="命令";isEnabled=false };root.addView(commands)
        val scroll=ScrollView(this);val rows=column();scroll.addView(rows);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val entry=LinearLayout(this);val input=EditText(this).apply { hint="给 Pal 发消息";minLines=1;maxLines=4 };entry.addView(input,LinearLayout.LayoutParams(0,-2,1f))
        entry.addView(Button(this).apply { text="发送";setOnClickListener { if(HostService.instance?.chat?.text(input.text.toString())==true) input.text.clear() else Toast.makeText(this@MainActivity,"未发送，请检查连接",Toast.LENGTH_SHORT).show() } });root.addView(entry)
        val layer=FrameLayout(this).apply { setBackgroundColor(0xffeef3f8.toInt()) }
        val pal=PalAvatarView(this);layer.addView(pal,FrameLayout.LayoutParams(-1,-1));layer.addView(root,FrameLayout.LayoutParams(-1,-1));show(layer);avatar=pal
        subscription=scope.launch {
            launch { VoiceService.phase.collect { phase->voice.text=voiceLabel(phase);voice.visibility=if(phase is VoicePhase.Disabled) View.GONE else View.VISIBLE;cancel.visibility=if(phase is VoicePhase.Capturing) View.VISIBLE else View.GONE } }
            while(HostService.instance==null) delay(50)
            var renderedMessages:List<ChatMessage>?=null
            HostService.instance!!.chat.state.collect { view->
                status.text=when(val link=view.link) { LinkState.Online->"已连接 Pal";LinkState.Connecting->"正在连接…";is LinkState.Offline->link.reason }
                if(view.link is LinkState.Online) status.append(" · "+view.activity.caption)
                pal.activity(view.activity)
                commands.isEnabled=view.commands.isNotEmpty() && view.link is LinkState.Online
                commands.setOnClickListener {
                    AlertDialog.Builder(this@MainActivity).setTitle("Pal 命令").setItems(view.commands.map { "/${it.command} · ${it.description}" }.toTypedArray()) { _,index->input.setText("/"+view.commands[index].command);input.setSelection(input.text.length);input.requestFocus() }.show()
                }
                if(renderedMessages!=view.messages) {
                renderedMessages=view.messages
                rows.removeAllViews()
                for(message in view.messages) {
                    val caption=if(message.role==Role.USER) "你" else "Pal"
                    val stateText=when(message.phase) { InputPhase.SENDING->" · 发送中";InputPhase.QUEUED->" · 等待接纳";InputPhase.ADMITTED->" · Pal 正在处理";InputPhase.ROUTED->" · 已加入原入口的对话";InputPhase.UNKNOWN->" · 结果未知，请确认后再发";InputPhase.COMPLETE->"" }
                    rows.label(caption+stateText,13f)
                    rows.addView(TextView(this@MainActivity).apply { text=message.text;textSize=18f;setTextIsSelectable(true);setPadding(dp(12),dp(10),dp(12),dp(10));setBackgroundColor(if(message.role==Role.USER) 0xcce6f2ff.toInt() else 0xcceeeeee.toInt()) })
                }
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
    }
    private fun desktop() {
        val root=column();val status=TextView(this);root.addView(status)
        val result=TextView(this)
        var handingOver=false
        val buttons=ArrayList<Button>()
        fun handover(label:String,success:String,action:(Desktop)->Unit) {
            val button=Button(this).apply { text=label }
            buttons+=button;root.addView(button)
            button.setOnClickListener {
                if(handingOver) return@setOnClickListener
                handingOver=true;buttons.forEach { it.isEnabled=false };result.text="正在交接…"
                scope.launch {
                    try {
                        val host=HostService.instance ?: error("请先启动 Pal")
                        withContext(Dispatchers.IO) { host.rpc.controller.exclusive { action(host.desktop) } }
                        result.text=success
                    } catch(e:CancellationException) { throw e }
                    catch(e:Exception) { result.text="交接失败：${e.message ?: e.javaClass.simpleName}" }
                    finally { handingOver=false;buttons.forEach { it.isEnabled=true } }
                }
            }
        }
        handover("接管当前应用","已由你接管，Pal 暂停控制",Desktop::takeOver)
        handover("交还 Pal","已交还 Pal",Desktop::returnControl)
        root.addView(result)
        val image=ImageView(this).apply { adjustViewBounds=true };root.addView(image,LinearLayout.LayoutParams(-1,0,1f));show(root);desktopVisible=true
        val update=object:Runnable { override fun run() {
            val host=HostService.instance;status.text=host?.let { it.health+when { it.desktop.display==null->"\n桌面尚未就绪";it.desktop.paused->"\n桌面正由你接管";else->"\n桌面由 Pal 控制" } } ?: "请先启动 Pal"
            val display=host?.desktop?.display
            if(preview!==display) { preview?.preview(false);preview=display }
            display?.preview(resumed);image.setImageBitmap(display?.frames?.value);handler.postDelayed(this,333)
        } };handler.post(update)
    }
    private fun settings() {
        val root=column();val scroll=ScrollView(this);scroll.addView(root);show(scroll)
        val prefs=getSharedPreferences("pal",0);val policy=VoiceSettings(this)
        root.label("配对 Pal",22f)
        root.label("两端连接同一个 Tailscale 网络。在 Pal 对话中输入 /android_pair 获取一次性配对码。")
        val tailnet=TailnetRecovery(this)
        root.addView(Switch(this).apply {
            text="随 Pal 恢复 Tailscale 连接";isChecked=tailnet.enabled()
            setOnCheckedChangeListener { _,on->
                tailnet.enabled(on)
                if(on) Toast.makeText(this@MainActivity,tailnet.request().caption,Toast.LENGTH_LONG).show()
            }
        })
        root.label("可选：手机宿主启动时请求 Tailscale 连接一次。请先在 Tailscale 完成登录和 VPN 授权；关闭此开关不会断开现有 VPN。")
        val pairHost=EditText(this).apply { hint="Pal 的 MagicDNS 主机名";isSingleLine=true;inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI;setText(prefs.getString("pair.host","")) };root.addView(pairHost)
        val pairCode=EditText(this).apply { hint="八位配对码";isSingleLine=true;inputType=2 };root.addView(pairCode)
        val pairStatus=TextView(this);root.addView(pairStatus)
        val pairButton=Button(this).apply { text="配对并连接" };root.addView(pairButton)
        pairButton.setOnClickListener {
            val host=runCatching { PalHost.parse(pairHost.text.toString()) }.getOrElse { pairStatus.text=it.message;return@setOnClickListener }
            val code=pairCode.text.toString().trim()
            if(!code.matches(Regex("[0-9]{8}"))) { pairStatus.text="请输入八位配对码";return@setOnClickListener }
            val device=prefs.getString("device",null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("device",it).apply() }
            val rpcToken=prefs.getString("token",null) ?: ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }.also { prefs.edit().putString("token",it).apply() }
            pairButton.isEnabled=false;pairStatus.text="正在配对…";pairCode.text.clear()
            if(Build.VERSION.SDK_INT>=33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"),12)
            startHost()
            scope.launch {
                try {
                    val receipt=PalPairing.connect(host,device,Build.MODEL.take(80),code,rpcToken)
                    val channel=host.origin+receipt.channelPath
                    check(prefs.edit().putString("channel.url",channel).putString("channel.token",receipt.channelToken).putString("pair.host",pairHost.text.toString().trim()).commit()) { "配对成功，但本机保存失败，请重新配对" }
                    startHost();Toast.makeText(this@MainActivity,"配对成功",Toast.LENGTH_SHORT).show();chat()
                } catch(error:Exception) {
                    if(error is CancellationException && error !is TimeoutCancellationException) throw error
                    pairStatus.text=error.message ?: "配对未完成，请重新获取配对码"
                } finally { pairButton.isEnabled=true }
            }
        }
        root.label("手动连接（高级）",22f)
        val url=EditText(this).apply { hint="ws://Pal 地址:8767/v1/channel";isSingleLine=true;setText(prefs.getString("channel.url","")) };root.addView(url)
        val token=EditText(this).apply { hint="channel 配对 token";isSingleLine=true;inputType=129;setText(prefs.getString("channel.token","")) };root.addView(token)
        root.button("保存连接并启动") {
            val value=url.text.toString().trim();val parsed=Uri.parse(value)
            val validPath=parsed.path=="/v1/channel" || parsed.path?.removePrefix("/v1/channel/")?.let { runCatching { UUID.fromString(it) }.isSuccess }==true
            if(parsed.scheme !in setOf("ws","wss") || parsed.host.isNullOrBlank() || parsed.userInfo!=null || !validPath || token.text.length<32) { Toast.makeText(this,"请填写有效的手机 channel 地址和 token",Toast.LENGTH_LONG).show();return@button }
            prefs.edit().putString("channel.url",value).putString("channel.token",token.text.toString().trim()).apply();startHost()
            if(Build.VERSION.SDK_INT>=33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"),12)
        }
        root.label("后台桌面",22f)
        root.button("开启或重新连接 Pal 无障碍") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        root.button("本机无线 ADB 配对") {
            startHost();prefs.edit().putLong("pairing.expires",System.currentTimeMillis()+300000).apply();PairingNotification.show(this,force=true)
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        }
        root.label("在系统配对窗口保持打开时，下拉 Pal 通知输入配对端口和六位码。ADB 仅用于启动后台桌面 helper。")
        val connectionPort=EditText(this).apply { hint="无线调试连接端口（自动发现失败时填写）";inputType=2 };root.addView(connectionPort)
        val recovery=Button(this).apply { text="保存连接端口并恢复桌面" };root.addView(recovery)
        val recoveryResult=TextView(this);root.addView(recoveryResult)
        recovery.setOnClickListener {
            val port=connectionPort.text.toString().trim().toIntOrNull()?.takeIf { it in 1..65535 }
            if(port==null) { recoveryResult.text="请输入 1–65535 的连接端口（不是配对端口）";return@setOnClickListener }
            recovery.isEnabled=false;recoveryResult.text="正在连接 helper 并恢复后台桌面…"
            scope.launch {
                try {
                    Bootstrap(this@MainActivity).connectionPort(port);startHost()
                    withTimeout(30000) {
                        while(HostService.instance==null) delay(50)
                        val host=HostService.instance!!
                        withContext(Dispatchers.IO) {
                            Bootstrap(this@MainActivity).restore()
                            host.rpc.controller.exclusive { host.desktop.ensure();host.desktop.capture() }
                        }
                    }
                    recoveryResult.text=if(dev.pal.android.control.ControlAccessibilityService.instance==null)
                        "后台桌面已恢复；请开启或重新连接 Pal 无障碍"
                    else "helper 已连接，后台桌面已恢复"
                } catch(e:TimeoutCancellationException) { recoveryResult.text="恢复超时，请确认无线调试已开启，连接端口仍然有效" }
                catch(e:CancellationException) { throw e }
                catch(e:Exception) { recoveryResult.text="恢复失败：${e.message ?: e.javaClass.simpleName}" }
                finally { recovery.isEnabled=true }
            }
        }
        root.button("复制手机 RPC 配置") {
            val secret=prefs.getString("token",null) ?: return@button
            val addresses=java.net.NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }.filter { it is java.net.Inet4Address && !it.isLoopbackAddress }.mapNotNull { it.hostAddress }.toList()
            val ip=addresses.firstOrNull { it.startsWith("100.") } ?: addresses.firstOrNull() ?: "PHONE_IP"
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pal RPC","protocol = \"pal.android.v1\"\nurl = \"http://$ip:8780\"\ntoken = \"$secret\"\n"))
        }
        root.label("声音",22f)
        root.label("已内置与 Pal 专用手机相同的本地语音模型。首次启动自动准备；声纹由你单独录入。")
        root.label("说 Hey Pal 开始，句尾说 OVER 交还话权。停顿不会发送；可以在对话页取消录音。Pal 开始处理时播放 COPY，回复结束播放 OVER。")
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
        root.button("恢复已开启的语音") { if(policy.read().recording) startVoice() else Toast.makeText(this,"请先打开声音录入开关",Toast.LENGTH_SHORT).show() }
        root.button("录入或重新录入声纹") { wizard(false) }
        root.button("关闭声纹过滤") { policy.recording(false);stopService(Intent(this,VoiceService::class.java));policy.speaker(SpeakerPolicy.Off);settings() }
        root.button("更换语音模型（高级）") {
            if(modelMaintenance!=null) return@button
            modelMaintenance?.close();modelMaintenance=AudioMaintenance.acquire(AudioOwner.MODEL_IMPORT);modelPickerPending=true
            stopService(Intent(this,VoiceService::class.java))
            try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE),10) }
            catch(e:Exception) { modelPickerPending=false;modelMaintenance?.close();modelMaintenance=null;throw e }
        }
        root.button("测试播报") { HostService.instance?.chat?.testSpeech() }
        val status=TextView(this);root.addView(status)
        root.button("停止手机宿主") { prefs.edit().putBoolean("enabled",false).apply();policy.recording(false);stopService(Intent(this,VoiceService::class.java));stopService(Intent(this,HostService::class.java));settings() }
        val update=object:Runnable { override fun run() { status.text="${HostService.instance?.health ?: "宿主已停止"}\n${voiceLabel(VoiceService.phase.value)}\n播报：${HostService.instance?.chat?.speechEngine().orEmpty()}\n$importStatus";handler.postDelayed(this,500) } };handler.post(update)
    }
    private fun wizard(enable:Boolean) { refreshSettings=true;startActivity(Intent(this,VoiceWizardActivity::class.java).putExtra("enable_input",enable)) }
    private fun startVoice() {
        if(checkSelfPermission("android.permission.RECORD_AUDIO")!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf("android.permission.RECORD_AUDIO"),11)
        else {
            startHost()
            try { startForegroundService(Intent(this,VoiceService::class.java)) }
            catch(e:SecurityException) { VoiceService.unavailable("无法访问麦克风，请检查权限并在应用中重新开启语音") }
            catch(e:IllegalStateException) { VoiceService.unavailable("语音未能启动，请打开应用后重试") }
        }
    }
    private fun restoreVoice() {
        if(resumed && AudioMaintenance.owners.value.isEmpty() && VoiceSettings(this).read().recording && checkSelfPermission("android.permission.RECORD_AUDIO")==PackageManager.PERMISSION_GRANTED) startVoice()
    }
    override fun onResume() { super.onResume();resumed=true;avatar?.resume();if(refreshSettings) { refreshSettings=false;settings() };restoreVoice() }
    override fun onPause() { resumed=false;avatar?.pause();preview?.preview(false);super.onPause() }
    override fun onNewIntent(intent:Intent) { super.onNewIntent(intent);setIntent(intent);if(intent.getBooleanExtra("open_settings",false)) settings() }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray) {
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==11) { if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED) startVoice() else { VoiceSettings(this).recording(false);settings() } }
    }
    @Deprecated("Activity result") override fun onActivityResult(code:Int,result:Int,data:Intent?) {
        super.onActivityResult(code,result,data)
        if(code!=10) return
        modelPickerPending=false
        val uri=if(result==RESULT_OK) data?.data ?: data?.clipData?.takeIf { it.itemCount==1 }?.getItemAt(0)?.uri else null
        if(uri==null) { modelMaintenance?.close();modelMaintenance=null;restoreVoice();return }
        if(modelMaintenance==null) modelMaintenance=AudioMaintenance.acquire(AudioOwner.MODEL_IMPORT)
        importStatus="正在校验语音模型…"
        scope.launch {
            try { withContext(Dispatchers.IO) { AudioOwnership.use(AudioOwner.MODEL_IMPORT) { ModelRepository(this@MainActivity).import(uri) } };importStatus="语音模型已导入" }
            catch(e:Exception) { if(e is CancellationException) throw e;importStatus="模型导入失败：${e.message}" }
            finally { modelMaintenance?.close();modelMaintenance=null;restoreVoice() }
        }
    }
    override fun onSaveInstanceState(out:Bundle) { out.putBoolean("model_picker_pending",modelPickerPending);super.onSaveInstanceState(out) }
    override fun onDestroy() { resumed=false;subscription?.cancel();preview?.preview(false);scope.cancel();modelMaintenance?.close();modelMaintenance=null;handler.removeCallbacksAndMessages(null);super.onDestroy() }
}
fun voiceLabel(phase:VoicePhase):String=when(phase) {
    VoicePhase.Disabled->"录音已关闭"
    VoicePhase.Preparing->"正在准备语音模型"
    is VoicePhase.Listening->"正在等待 Hey Pal"+when(val last=phase.last) { VoiceOutcome.None->"";VoiceOutcome.Submitted->" · 上段语音已发送";is VoiceOutcome.Rejected->" · ${last.reason}" }
    VoicePhase.Capturing->"正在录音 · 说 OVER 结束"
    VoicePhase.Playback->"Pal 正在播报"
    VoicePhase.Recognizing->"正在识别"
    VoicePhase.Silenced->"系统暂停了麦克风，请检查麦克风隐私开关或其他录音应用"
    is VoicePhase.Failed->"录音不可用：${phase.reason}"
}
class WorkspaceHomeActivity:Activity() {
    override fun onCreate(state:Bundle?) { super.onCreate(state);setContentView(TextView(this).apply { text="Pal 的后台桌面\n等待打开应用";textSize=26f;gravity=android.view.Gravity.CENTER }) }
}
