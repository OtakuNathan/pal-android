# Pal Android

Pal 的手机执行宿主与桌宠入口。Pal 负责决策、任务和记忆；APK 提供单个常驻后台桌面、无障碍动作、手机 HTTP RPC、共享桌宠界面和本地语音前端。

## 工程与连接

- `control-sdk`：可独立构建的 Android AAR，提供控件树、实时选择器、串行动作批次和执行后快照。无网络和 Pal 会话依赖。
- `app`：UID 2000 helper、无线调试配对、后台显示、HTTP 服务、原生 WebSocket、WebView 和语音服务。
- `vendor/whisper.cpp`：锁定提交的原生 Whisper 推理库。Sherpa Android runtime 由脚本按固定摘要下载。

后台桌面使用 Android 的虚拟显示、窗口和输入 API，由本机 shell helper 提供所需权限；不运行 scrcpy 服务端或客户端。

操作链路：Pal `android_browser` 原生插件 → 手机 HTTP → SDK。聊天链路：手机 → 已有 desktop_avatar endpoint → Pal。语音识别与打字进入相同会话，忙时作为插话处理。

默认 HTTP 监听 `0.0.0.0:8780`，必须提供 APK 生成的 Bearer token；使用已有 Tailscale 连接。WebView 仅加载 APK 内资源，不持有凭据或独立连接。HTTP 不接受浏览器 Origin，不暴露任意 shell。

## 构建

需要 JDK 17、Android SDK 36、CMake 3.22.1 和 Android NDK；CI 使用 Linux x86 与 NDK 28.2.13676358。开发 APK 包含 arm64 与供模拟器使用的 x86_64。

```sh
git submodule update --init --recursive
python3 scripts/fetch_dependencies.py
./gradlew :control-sdk:testDebugUnitTest :app:testDebugUnitTest :control-sdk:assembleRelease :app:assembleDebug :app:lintDebug
```

APK、AAR、lint 和测试报告由 GitHub Actions 保存为 `pal-android` artifact。CI 在 Android 11、13、16 验证后台显示、中文输入、语义及坐标点击、TLS 和无 helper 时的拒绝行为。私有语音模型不进入 CI；`importedVoiceModelsTranscribeKnownChineseAudio` 在已导入模型的真机执行，未安装模型时显式跳过。Android 权限、焦点与后台行为需要真机验证；编译通过不表示运行中的 Pal 已加载新代码。

前端来自 sibling `desktop_avatar`，修改应先落在那里，再运行：

```sh
python3 scripts/sync_avatar.py ../desktop_avatar
```

`avatar-lock.json` 记录原始提交及前端改动摘要。导出的资源属于构建输入，不单独维护第二套聊天实现。浏览器依赖许可位于 `licenses/desktop-avatar`。

## 首次使用

1. 安装 APK。在设置页填写已有桌宠的 `ws://<Pal 的 Tailscale 地址>:8765`，保存并启动。
2. 启用 Pal 无障碍服务；保留其他已启用的服务。
3. 在系统开发者选项打开无线调试及配对码页面，保持配对窗口打开，下拉通知，在 Pal 通知中输入配对码；mDNS 不可用时输入“配对端口 六位码”（也可分屏填写 APK 的端口与配对码）。首次配对仍需要 Android 授权；之后 APK 用已配对的本机 adbd 启动 helper，并通过 `WRITE_SECURE_SETTINGS` 恢复无线调试。连接端口按缓存、系统属性、mDNS、本机端口探测依次发现；探测仅覆盖回环和本机 Wi-Fi 地址。
4. 在 APK 复制手机 RPC 配置，保存到 Pal runtime 的 `data/android_browser/config.toml`，文件权限设为 0600。不要把配置或 token 发进模型对话。
5. 更新并激活 Pal 的 `android_browser` 插件及 desktop_avatar provider。新增 Core 输入归属观察还需要外部重启 Pal host；忙时推迟激活。
6. 导入语音模型包，允许麦克风，然后点击“开启 Hey Pal”。首次使用和系统阻止自动恢复时，需要从可见界面启动麦克风服务。

Android 11–13 提供后台屏兼容模式，可能影响主屏焦点；Android 14+ 使用独立焦点与不抢主屏的显示标记。后台屏不可用时会拒绝动作，不转向主屏。

桌面页提供实时预览、接管和交还。接管会暂停自动操作，等待当前批次退出后移动当前任务；交还后 Pal 应先重新观察。`home` 回到 Pal 自带桌面，`recents` 在后台屏明确返回不支持。应用拒绝后台启动或需要主屏验证时，不会自动操作系统确认页面。

## 语音模型

模型包包含下列固定文件名，不依赖 Termux：

- `encoder.onnx`、`decoder.onnx`、`joiner.onnx`、`tokens.txt`：现有 Sherpa 中英 KWS 模型。
- `keywords.txt`：去掉注释后的现有唤醒词列表。
- `ggml-base.bin`：现有 Whisper base 模型。
- `silero.bin`：现有 Silero VAD 模型。
- 可选 `speaker.onnx` 与 `voiceprint.json`：现有 CAM++ 模型和含 `embedding` 的声纹文件。

```sh
python3 scripts/pack_models.py /path/to/models /path/to/pal-voice.zip
```

打包脚本生成逐文件 SHA-256 manifest。APK 在私有暂存目录校验后替换模型，拒绝其他文件名及超过 600 MiB 的包。模型、声纹与生成包不入库。导入的声纹启用余弦阈值 0.60；没有声纹时不启用说话人过滤。

本地流程：16 kHz 单声道录音 → KWS → VAD 分段 → 声纹过滤（可选）→ Whisper+Silero → 桌宠消息。云希合成优先，失败后调用系统 TTS；播放时丢弃录音，防止 Pal 听见自己。

手机只朗读关联到本次语音的实时最终回复，不朗读工具片段或历史回放。输入接受回执丢失时不自动再次提交；关联丢失时不猜测朗读对象。断线后的结果不确定时，应查看共享聊天历史再决定是否重新发起。

## 执行约定

`GET /devices` 列出本机；`POST /devices/{id|_}/{dump|find_all|apps|wait_idle|batch}` 接收 JSON，沿用 Pal 插件的 Droidline 参数。

批次最多八个显式动作，遇错停止。返回 `results`、`screen` 和 `snapshot_error`；动作成功后快照失败，仍是已执行动作。HTTP 断线不自动重放，也不保证已开始的批次被取消。每次调用绑定一个桌面生命周期，helper 更换或人工接管会拒绝后续动作。

控件树仅包含应用通过无障碍公开的内容。节点和深度有上限，截断显式标记；不可见、回收列表和自绘画布可能缺失，滚动后重新观察。没有需要模型恢复的差分链。

## 源码许可

本项目原创代码采用 [MIT](LICENSE)；单独声明的第三方代码及其派生文件保留各自许可。Droidline 的 MIT、Mika 中复用代码的 Apache-2.0、Whisper 的 MIT、Sherpa 的 Apache-2.0，以及 Edge TTS 协议适配的 LGPLv3 见 `THIRD_PARTY_NOTICES.md` 和 `licenses`。完整修改源码与构建入口随仓库提供。
