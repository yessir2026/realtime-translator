# 实时翻译 App 框架（Android Kotlin）

双人对话：A 说中文 → B 从蓝牙耳机听到英文；B 说英文 → A 从耳机听到中文。
AI 环节「云端优先、本地兜底」，任一云端调用失败或没网自动降级。

## 目录结构
```
app/src/main/java/com/example/translator/
  core/       模型、配置（改这里：AppSettings.kt）
  engine/     ASR / 翻译 / TTS 的接口 + 云端实现 + 本地兜底 + 降级调度
  audio/      麦克风采集、蓝牙 A2DP/SCO 路由与播放
  signal/     WebSocket 信令客户端
  pipeline/   整条链路的编排
  ui/         权限申请、ViewModel、Compose 界面
server/       信令服务器（Node.js + ws）
```

## 跑起来（4 步）

1. **填配置**：`core/AppSettings.kt`
   - `cloud.apiKey` 可留空：此时全链路离线——语音识别用内置 Vosk（中/英各一套小模型，按 `myLang` 自动选），翻译用 ML Kit 离线模型，播报用系统 TTS。首次启动会自动解压模型（约 1~2 秒），之后复用。
   - 如需更高准确率，把 `cloud.apiKey` 填 OpenAI 兼容服务的 Key（OpenAI / DeepSeek / 通义 / 智谱均可），云端优先、失败自动降级离线。
   - `cloud.baseUrl` / `chatModel` / `asrModel` / `ttsModel` 按供应商改
   - `room.myLang` 决定本机用哪套语音模型：中文侧 `ZH`、英文侧 `EN`
   - `room.serverUrl` 改成信令服务器所在机器的局域网 IP

2. **起信令服务器**：
   ```
   cd server
   npm install
   npm start
   ```
   记下控制台显示的 IP，填进两台手机的 `room.serverUrl`。

3. **装到两台手机**：Android Studio 打开 `RealtimeTranslator` 目录，Sync + Run。
   - A 手机：`selfRole="A"`, `myLang=ZH`, `otherLang=EN`
   - B 手机：`selfRole="B"`, `myLang=EN`, `otherLang=ZH`
   - 两台连同一 WiFi，都连上各自的蓝牙耳机。

4. **对话**：
   - **自动对话（默认）**：点「开始自动对话」，说话即自动识别，停约 0.3 秒自动切句发送；
   - **按住说话**：切到 PTT 模式，按住说、松开发送。
   两种模式最终都走同一条识别→翻译→发送链路，对方耳机播报译文。

## 免按键 VAD 与回声消除（已实现）

**VAD 自动切句**（`audio/VadDetector.kt`）
- 能量迟滞双阈值状态机：连续 3 帧超 -42dB 判语音起点，连续 15 帧低于 -50dB 判句尾；
- 带 5 帧前置缓冲防吞字、15 秒单句上限防卡死；参数在 `AppSettings.vad` 里调；
- 嘈杂环境把阈值调高（如 -35 / -45），安静环境默认即可；
- 接口 `VoiceActivityDetector` 已抽象，想上 WebRTC VAD 只需换实现，其余不动。

**回声消除**（`audio/StreamAudioCapture.kt` + `pipeline/TranslationPipeline.kt`）
- 采集源用 `VOICE_COMMUNICATION`，并挂系统 `AcousticEchoCanceler`（AEC 工作的前提）；
- **但要注意**：蓝牙 A2DP 播的是数字流，AEC 拿不到「自己耳机里那句译文」作参考，
  单靠 AEC 消不掉耳机漏进麦克风的回声。因此加第二层 **gate**：
  本端 TTS 播报期间 `setGated(true)`，VAD 直接丢弃这段音频，杜绝自激。
- 结论：AEC 管声学回声，gate 管「自己的译文被自己录回去」，两者互补。
- 若将来要真正的全双工（双方可同时说话打断），需引入 WebRTC 的 AEC3 +
  `setPlayoutRender` 注入参考信号，这是更大的改造，当前框架是半双工轮流说。

## 设计要点与已知取舍
- **蓝牙耳机**：A2DP 媒体音频由系统自动路由，App 用 `USAGE_MEDIA` 播放即走耳机；
  只有老式 SCO 耳机才需要 `startBluetoothSco()`。
- **本地兜底**：翻译用 ML Kit（首次需下载模型）；TTS 用系统引擎；
  ASR 用系统 SpeechRecognizer。若需真正离线 ASR，把 `LocalAsrEngine` 换成
  sherpa-onnx / Vosk 即可。
- **只填 chat Key 也能跑**：ASR 走系统识别、翻译走云端、TTS 走系统，链路照样通。
- **降级是静默的**：想看每句用了云端还是本地，界面字幕卡片上有 `识别/翻译/播报` 来源标签。

## 后续可加
- 真正的全双工打断（WebRTC AEC3 + 参考信号注入）
- 译文先本地 TTS 试听再发送
- 房间鉴权、端到端加密
- 把 P20 卡片当成 BLE 麦克风接入（替换 AudioCapture）
