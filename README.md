# Pal Android

Pal 的原生手机宿主：一个独立的后台桌面、无障碍执行 SDK、原生聊天界面和本地语音入口。Pal 仍负责决策、任务、记忆和完整对话历史。

当前实现不依赖 desktop_avatar，不包含 WebView、桌宠前端，也不沿用初版从 Mika / Droidline 复制的实现。Android 系统 API 提供显示与输入能力，通用 libADB 仅负责本机提权 bootstrap。

## 仓库组成

APK、SDK 和 Pal 原生插件在同一个仓库维护，分别构建和分发：

```text
android/                         Gradle 工程：APK 与 control-sdk
pal_plugin/android_browser/      手机控制 capability 原生插件
pal_plugin/android_companion/    channel、配对与设备登记原生插件
tests/                          Android 资源、插件、集成与验收测试
```

主机侧两个插件分别打包，使用 Pal 已有的 indirect tool call、channel 和生命周期接口。
[Android 构建入口](android/README.md)与[Pal 插件构建入口](pal_plugin/README.md)相互独立；
构建插件无需 Android SDK，构建 APK 无需安装 Pal。
控制插件已从 Pal 主仓库迁入；插件 ID、Python namespace、设备 UUID、配对凭据与 runtime 数据路径均保持兼容。
源码版本升级不代表已部署版本升级；迁移来源见[目录说明](docs/repository-layout.md)。

## 契约与边界

- `android/control-sdk`：封闭的 `Action`、`TextMatch`、`StepReceipt`、`Observation` 类型。执行器不接收 JSON；全部动作在产生副作用前完成解析。未知命令、类型错误及多余字段被拒绝。
- 目标默认必须唯一。多个控件匹配时返回 `AMBIGUOUS_TARGET`，调用者需显式指定 ordinal。坐标受当前后台 viewport 限定。
- 每个执行批次捕获一次 workspace lease，绑定 display、epoch 与 helper 所有者。一个串行入口覆盖动作、等待和最终观察；人工接管也走该入口。
- 效果回执区分已执行、未执行和结果不确定；最终观察单独成功或失败。后端不自动重放有副作用的请求。
- `android/app`：原生 UI、手机 HTTP、后台 display 生命周期、按需预览、本地语音与 ADB bootstrap。
- `pal_plugin/android_companion`：独立的 `android_companion` channel。输入排队、Core 接纳、最终回复分别有明确状态；不依赖桌宠服务，也不经 TTY 调试 socket。

后台 display 保持常驻。Android 16 的独立显示组可能自行休眠；每次控制或观察前只唤醒属于 Pal 的后台屏，不唤醒主屏、不持有全局亮屏锁。预览只在桌面页可见时生成，始终只持有最新一帧，关闭页面后不复制位图。手势接口在 helper 初始化时解析后缓存；启动应用直接调用系统 Binder 服务。

## 使用

推荐使用 Tailscale 配对（当前源码 APK 0.4.11、android_companion 0.4.0、android_browser 0.7.0）：

1. 手机和 Pal 主机连接同一个 tailnet，启用 MagicDNS。在 Pal 对话输入 `/android_pair`，取得主机名和五分钟有效的一次性八位配对码。
2. 手机设置页填写主机名（例如 `pal.tail123.ts.net`，默认端口 8767）及配对码，点击“配对并连接”。不需要手工复制长期 token 或手机 IP。
3. 主机通过 `tailscale whois` 查询连接来源的节点身份与 MagicDNS 名称，为每台手机建立独立 channel，并原子登记手机 RPC backend。请求不能指定回连地址；IP 变化仍使用 DNS 解析。每个配对码最多五次尝试，仅成功使用一次；重新配对同一设备必须来自原 Tailscale 节点。
4. 每台手机有独立 channel 凭据、设备 UUID、输入队列和回复日志。原有 `android_pal` 绑定保持独立。`android_devices` 列出 backend，操作时指定设备 UUID；多手机时 `_` 拒绝执行，避免操作错手机。

配对只负责主机连接。手机仍需单独开启下列无障碍与本机无线 ADB 权限；两种配对是不同权限。语音模型随 APK 内置，个人声纹在手机录入。

需要无人值守重连时，还要允许 Pal 和 Tailscale 在手机系统中开机、后台启动。
对限制后台运行的系统，应将两者设为电池不优化；否则系统可以取消后台服务的自动恢复。
ROM 提供常开 VPN 时可以将其用于 Tailscale；VPN 没有启动时，本机桌面恢复并不代表
主机已经能通过 MagicDNS 连接。不要为此重新生成设备身份或重新录入声纹。

系统不提供常开 VPN 时，可启用“随 Pal 恢复 Tailscale 连接”（默认关闭）。
它仅在手机宿主启动时向 Tailscale 的公开 receiver 请求连接一次；实际连接状态仍以
channel 握手为准。先在 Tailscale 完成登录和 VPN 授权。开关关闭不会断开已有 VPN。

使用 `pal.sidecar.v1` 的主机先按下文更新 Companion、浏览器和配对入口。配对成功后添加手机不需要重载插件。Companion 在自己的 `sidecars/channel.android_companion/data/android_companion/devices.json` 保存 `v=1` 设备登记，权限为 0600。长期 token 不进入 LLM 工具输出。

以下手动连接方式和路径仅适用于迁移前的部署。

1. 在 Pal 安装并 attach `pal_plugin/android_companion/plugin.toml` 对应的原生 channel 插件。默认 endpoint 是 `android_pal`，监听 8767，路径 `/v1/channel`。token 位于 runtime 的 `data/channel/android_pal/token`，权限 0600；不要发进模型上下文。
2. APK 设置页填 `ws://<Pal 地址>:8767/v1/channel` 和 channel token，保存连接。该 token 与手机 HTTP RPC token 分开。
3. 在设置页启用 Pal 无障碍。完成本机无线 ADB 配对；保持系统配对窗口打开，在 Pal 通知内输入配对端口和六位码。自动发现失败时填写连接端口。
4. 复制包含 `protocol = "pal.android.v1"` 的手机 RPC 配置到 Pal 的 `data/android_browser/config.toml`。沿用 `android_browser` 原生 plugin 和已有 indirect tool call；HTTP 控制不经过 MCP。
5. 桌面页只预览。接管暂停自动操作后移出当前任务；交还恢复同一桌面。后台屏不可用时明确拒绝，不切到人的主屏。

Android 11–13 为兼容模式，可能影响主屏焦点；Android 14+ 使用独立焦点。只允许 helper 操作其持有的后台 display。用户的主屏应用不会被静默拉到后台。

## 声音与声纹

APK 0.4.0 内置专用手机同款 KWS、Whisper base、Silero VAD 与 CAM++ 模型。
首次启动在本机校验并解包，无需导入或额外下载；已有手动模型保持原样。
模型增加约 175 MiB 的未压缩资源。内置包明确不包含个人声纹，仍需 wizard
录入自己的声音；录音和播报的默认关闭策略不变。

聊天背景使用 Pal 运行时实际选中的 `pal-raster-art.js` 分层机器人：保留原始外壳、手臂纹理和 SVG 裁剪几何，由原生 Canvas 合成并驱动眨眼、视线和关节动作。
`avatar/manifest.json` 固定选择配置、素材、动作源码和四张纹理的摘要。同步工具为 `scripts/sync_avatar_raster.py --client <desktop_avatar/client>`；构建和运行不依赖该仓库。
思考、工具执行、睡眠和故障状态来自 Core 的只读投影；不会显示工具参数，
临时状态不写入聊天历史，断线时撤销状态。切换页面或退到后台暂停渲染。
命令菜单读取 Pal 统一目录，选择命令后填入输入框，用户确认发送。

**Pal Native 常驻内核**通过独立 Companion sidecar 接入手机。使用
`pal package build pal_plugin/android_companion/android_companion --output dist/providers`
构建 `provider` 类型的安装包。上一级目录保留了旧版 `plugin` 包入口。
手工准备隔离目录时，将
`pal_plugin/android_companion/android_companion/` 中的 `provider.toml`、
`sidecar.json`、`channel_host.py`、`native_physical.py` 和同目录依赖放在运行目录的
`channel/providers/android_companion/`。先备份并移走旧的
`plugins/community/android_companion/`，即使停用也不能让两个清单同时声明同一种通道。
确认 provider 和目标端点都已启用，离线迁移后核对 `sidecars/channel.android_companion/data/channel/<endpoint_id>/` 下的
`device`、`token` 和回执日志。一个主端点管理一个共享监听端口，建议绑定主机的
Tailscale 地址。手机端的 channel URL 需与该地址、端口及路径一致，默认路径为
`/v1/channel`。已配对的主手机沿用原路径。

配对入口由 Pal 包里的 `android_pairing` 插件提供。浏览器插件安装到
`plugins/community/android_browser/`。在 `config/native_tool_providers.json`
的 `providers` 里合并需要的授权，保留原有条目。以下配置同时启用配对、浏览器和截图存储。

```json
{
  "android_pairing": {"on_request": {"android.pairing.v1": "channel.android_companion"}},
  "android_browser": {"on_request": {
    "android.browser.v1": "channel.android_companion",
    "artifact.image.v1": "artifact"
  }},
  "artifact": {}
}
```

新增授权需要重新启动宿主。已有授权的插件代码可通过 `manage_plugin` 热重载。
配对和浏览器通过 Portal 调用 Companion，只有 Companion 读取配对凭据。
首次激活后用 `pal control status --runtime-root <目录> --json` 检查命令。
从私有会话发送 `/android_pair`，在新手机设置中填入返回的 MagicDNS 主机和八位码。
每次生成都会替换旧码，五分钟内有效，最多五次尝试，成功一次即失效。

命令插件仅通过本机 Unix RPC 请求配对窗口，不向模型注册工具。
sidecar 用 Tailscale 身份绑定新设备，各手机独立持有路径、令牌及回执日志。
新增手机在主端点下使用独立的 device_id，重启时从设备登记表和
`data/channel/<endpoint_id>/phones/` 恢复。已有独立端点的设备需先明确管理，
配对不会重新启用停用端点。Android Browser 仍独立安装。

排查时先确认 resident 的 ready 事件列出了目标端点，再检查 WebSocket 连接及
手机的 VoiceService。手机等待 Hey Pal 时，依次检查唤醒、OVER、有效语音、
声纹和转写。仅在诊断期间用 `adb shell setprop log.tag.PalVoiceDiagnostic DEBUG`
开启声纹分数日志，结束后用 `adb shell 'setprop log.tag.PalVoiceDiagnostic ""'` 关闭。
没有声纹分数时先检查前面几个阶段。

APK 不需要启动 desktop_avatar 服务或加载 WebView。

录音和播报有独立开关，初始均关闭。录音需要麦克风权限；首次开启可先进入声纹 wizard，也可以明确选择不启用声纹过滤。

wizard 录入三段声音，检查样本一致性，展示确认页后才原子保存。取消保留旧声纹。原始音频不持久化；声纹绑定当前 speaker 模型摘要，模型不匹配时要求重新录入。旧版已保存的本机声纹可在 wizard 内显式迁移。

日常唤醒、声纹录入、模型导入共享一个所有权入口。向导和文件选择器只临时暂停录音，
不改写用户开关；完成、取消或退出后，按原设置恢复。等待录音或导入的所有者全部退出后
才能恢复麦克风。关闭录音的用户不会因向导或重启而被开启录音。

活跃录音服务持有随麦克风释放的 CPU 唤醒锁，支持锁屏监听；系统暂停采集时会显示原因。
开机、安装更新恢复手机宿主和连接。Android 限制后台启动麦克风，录音仍开启但尚未运行时，
常驻通知提供打开应用恢复的入口，不从 boot receiver 隐式启动录音。
无障碍会区分未授权、等待连接、已连接、已授权但断开，后者提示在系统设置中重新开启，
不会只因后台桌面存在就显示控制已就绪。

APK 0.4.1 使用无线电式话权：说 `Hey Pal，内容，OVER`。唤醒前保留两秒音频，
可以一口气开始说；停顿或超过 30 秒都不会提交，只有本地 KWS 识别到 OVER 才结束。
对话页可取消本次录音，关闭录音或进 wizard 也会丢弃未提交内容。
聊天页与常驻通知显示正在录音、识别、播报及拒绝原因。

语音输入模型只在手机处理：KWS 唤醒/OVER → 可选声纹过滤 → Whisper + Silero → 普通 Pal channel 输入。
channel 从 Core 现有总线接收真实 `turn.start`，通过协商的 `radio.v1` 临时帧关联
本机正在等待的语音输入，随机播放一段内置 COPY 确认录音；不写历史或重连补播。
最终回复播报后播放内置 OVER 录音，播放期间保持半双工。录音和播报开关仍独立。
历史回放和工具轮次不触发语音；输入结果不确定时不自动重发。

### 可选的 Companion 流式播报

在 Companion sidecar 所用的 Python 环境安装 `edge-tts==7.4.2` 后，重新加载插件。
新版手机通过 WebSocket 请求头 `X-Pal-Speech: yunxi-mp3-v1` 声明支持。
旧版任一端或未安装依赖时，仍由手机合成。文字消息、预览、失败、截断和重连补发不申请合成。

只有当前连接的语音输入收到成功终答且手机开启播报，手机才用 `speech_ack` 代替普通 ACK。
主机将该终答的播报文本发给在线 Edge 语音服务，使用云希原速。
音频通过同一连接传输，每个二进制帧以 16 字节 delivery UUID 和 1 字节类型开头，
类型 1 为 MP3 片段，0 为完成，2 为失败。音频与播报邀请不写入投递日志。
手机解码满 120 毫秒 PCM 后请求播放。打断通过 `speech_stop` 取消对应合成。
开播前失败可回到手机合成，开播后失败停止本次播报，不重复朗读、不播放结束提示。

模型包固定文件：encoder.onnx、decoder.onnx、joiner.onnx、tokens.txt、keywords.txt、ggml-base.bin、silero.bin；声纹另需 speaker.onnx。用 `scripts/pack_models.py` 生成 SHA-256 manifest。导入拒绝未知/重复文件、目录及超过 600 MiB 的包，验证成功才替换旧模型。模型与声纹不入库。

## 构建与验证

JDK 17、SDK 36、NDK 28.2.13676358、CMake 3.22.1。开发 APK 的原生推理库也启用优化。

```sh
git submodule update --init --recursive
python3 scripts/fetch_dependencies.py
./android/gradlew -p android :control-sdk:testDebugUnitTest :app:testDebugUnitTest :control-sdk:assembleRelease :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

Android 11、13、16 模拟器检查后台执行、主屏焦点、中文输入、手势、接管与交还、按需预览，并用内置公开模型识别固定中文音频。个人声纹不上传 CI；真机另跑识别验收。新的实现通过验收前，已安装原型继续作为回退。

CI 还会运行实际锁屏、后台驻留、进程被杀和模拟器重启：核对 channel/RPC 重连、
身份与凭据保持、无自动输入重放、开机不擅自启动麦克风，以及打开应用后的录音恢复。
该脚本拒绝操作真机。独立的 Plugins workflow 使用固定版本的真实 Pal，测试两个 WebSocket
客户端、插件实例替换、回复隔离、设备凭据、HTTP backend 选择及身份不匹配时零副作用。

用两个独立环境分别安装 Plugins 工作流固定的 Python 版 Pal 和候选原生版 Pal，
装好各自的测试依赖后，在本仓库执行同一条命令。

```sh
python -m pytest -q -rs
```

旧宿主验证 `PalCore` 的端点注册与替换，原生宿主验证物理通道的收发与重连。
每个环境会标明仅适用另一宿主的测试。原生版还要按 Pal 的
`docs/native_sidecar_migration.md` 运行 `tests/test_native_daily_plugins.py`。
其中 `test_installed_pair_and_reconnect_after_channel_reload` 在隔离的已安装包中模拟
第二台手机配对，确认 Companion 热重载前后能用同一凭据收到 `/status` 回复。
该用例使用本地 WebSocket 和模拟的 Tailscale 身份，不接触真机。

`scripts/check_device_stability.py` 可对专用手机做 RPC 驻留测试；显式传 `--lock` 或
`--reboot` 才操作屏幕/重启，且拒绝安全锁屏设备。凭据从本机私有存储读取，不打印或保存，
测试会核对声纹及连接配置未改变。该检查不生成 Pal 消息或录制人声。

原创代码采用 [MIT](LICENSE)；通用依赖及独立声明文件保留各自许可证，见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 后台桌面截图

APK 0.4.8 / android_browser 0.4.0 增加 `android_screenshot(device?,max_edge?)`。
截图来自 Pal 自己后台显示器的 ImageReader，不依赖无障碍服务，也无需开启桌面预览。
手机默认捕获 1080×1920，可选 `max_edge` 256–1920；附件层还可能继续缩放。
插件 0.7.0 返回最终入模图片的尺寸，`tap(image=artifact_id,x,y)` 自动换算成原始视口坐标。
省略 `image` 时仍使用原始视口坐标，可用于无障碍控件 bounds。
RPC 携带 PNG、SHA-256、实际前台 App、桌面代次和图像年龄；Pal 侧保存为会话附件，模型文本只包含简短元数据和路径，不塞入 base64。
Core 只对支持视觉的模型投影图片；纯文本模型需图像处理能力。

无障碍缺失时可用截图、坐标点击、滑动、返回和主页；App 启动结果由系统任务信息确认。
语义选择和节点文字写入仍需 App 暴露相应节点；编辑器连接输入见下节，尚未提供盲输入法。
不读取用户主屏像素，人接管时拒绝截图，租约失效时丢弃结果；安全窗口可能呈黑色，不能用截图绕过。
启动前检查用户主屏的可见任务，避免搬走用户正在使用的 App；Android 11 使用主屏最上层任务和已有无障碍窗口检查（多窗口检测范围较 Android 12+ 有限）。

## 编辑器焦点输入（0.4.9）

Android 13+ 使用官方 `FLAG_INPUT_METHOD_EDITOR`，在既有无障碍服务里监听编辑器输入会话，
不替换用户的默认键盘，也不经剪贴板。`android_focus` 给出已确认的 editor 句柄，
随后 `android_act` 的 `input(by="focus",package,editor,text)` 在该编辑器的光标/选区插入文字。
节点输入原有的替换、追加语义保持独立；焦点输入不隐式回车或发送。

窗口焦点、编辑器连接和后台桌面的归属分别核对。连接重启（包括同一字段 restart）、结束或服务解绑都会撤销旧句柄；
同包 App 在其他屏幕/用户还有任务、任务清单被截断、其他屏幕的应用窗口归属不明、缺少后台聚焦窗口时均拒绝输入。
句柄表示实际活动的编辑器，同一会话重复查询保持不变；它本身不能证明刚才点击的坐标就是这个输入框。仍需结合页面确认目标。
这些保守检查仍需后续在实际 App/OEM 上验证，不能承诺所有自绘页面都能获得 ready。
API 30/31/32 明确不支持此入口，保留节点输入。

平台限制：AOSP Android 16 的 `WindowManagerService.hasInputMethodClientFocus` 仍要求编辑器位于全局焦点屏幕。
Pal 在 Android 14+ 使用独立焦点且禁止抢主屏焦点，所以 Android 16 模拟器中的后台输入连接不可用，返回 `FOCUS_MISSING`/`FOCUS_SCOPE`。
Android 13 模拟器已通过隐藏可编辑节点的真实中文/emoji 输入；这不代表 Android 16 的后台微信输入已可用。
V2520A（Android 16）真机也已复现：隐藏节点测试页和微信输入框均返回 `FOCUS_MISSING`，系统输入法仍绑定主屏 0。
实现不会为获得连接而改变屏幕焦点策略；其他手机/OEM 支持情况仍需验证。详见 [真机记录](docs/device-acceptance.md#2026-11-03-v2520a-real-device-editor-trial)。
系统判断见 [AOSP Android 16 WMS](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/services/core/java/com/android/server/wm/WindowManagerService.java)。

输入仅提交一次。可核对的编辑器读回才算 applied；提交后连接失效或无法核对则返回 indeterminate，停止后续批量动作，交给 Pal 看截图确认。
实现使用官方 API 和项目自有契约，未引入 Mika 代码。当前版本先提供构建和自动化验证，手机安装与微信实测另行进行。

唤醒截图使用完整的一秒有界稳定等待；部分模拟器的窗口唤醒事务超过 300 ms，
即使暂时没有新帧也可能仍处于过渡黑帧。非唤醒截图保留原有的帧安静检测。

## 显式 Ctrl+V fallback（0.4.10）

`android_act` 的 `input(by="clipboard",package,text)` 是单独选择的降级动作。
先看截图、点击目标输入框，再传预期 App 包名。宿主核对后台前台 App 与聚焦窗口，
helper 再核对 display/user/task，把 Unicode 文字临时放进系统剪贴板，向持有的后台屏幕发送一次 Ctrl+V。
它不全选、不切换默认键盘、不发送回车；不会在失败或结果不确定时自动降级或重试。

这条通路要求手机处于解锁状态。旧剪贴板读不到就拒绝覆盖；读得到则暂存在 helper 内存中，
最后一次读回仍是自己的临时内容时才恢复。期间用户复制的新内容保留。系统剪贴板是共享资源，
没有跨 App 原子替换接口，也不能保证 helper 异常退出时完成恢复。
剪贴板 Binder 方法按已知 AOSP 签名与实测 vivo Android 16 签名解析并缓存，未知签名明确失败。
不经过 vivo `ClipboardManager` 中要求普通 App 进程注册的 Settings provider 路径。

按键送达只能证明已发送组合键，不能证明选中了正确输入框或文字已插入。
因此返回 `INPUT_UNVERIFIED`/indeterminate 并停止批次，让 Pal 读截图确认后再继续。
无障碍节点输入和严格 editor 会话输入继续使用各自原有契约，全局工具定义不变。

V2520A 真机临时探针已经验证：隐藏编辑节点的测试框可输入英文、中文和 emoji，
微信搜索框可输入完整中文测试文字；两次均恢复原剪贴板且未改变主屏焦点。
微信测试文字已清除，没有发送消息或回车。正式 APK 0.4.10 与 plugin 0.6.0 也已部署；
正式 RPC 在同一手机的微信搜索框完成中文/emoji 输入并保持主屏焦点，见 [验收记录](docs/device-acceptance.md#2026-11-03-explicit-ctrlv-fallback-and-final-activation)。

截图点击的自动坐标换算见 [image-coordinate taps](pal_plugin/android_browser/README.md#image-coordinate-taps-070)。

### Earlier in-process Pal host interface (Companion 0.4.0)

The companion requires `core:control`. Pairing uses an asynchronous `ControlActionSpec` handler and sends its reply through Core. Install the rebuilt `plugin-android_companion-0.4.0.palpkg` through Pal package management. The phone wire protocol is unchanged; this host upgrade does not require replacing the Android app.
