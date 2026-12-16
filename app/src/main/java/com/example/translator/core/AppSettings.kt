package com.example.translator.core

import com.example.translator.audio.VadConfig

/**
 * 所有可改配置集中在这里。换供应商只改 baseUrl / model / key。
 *
 * OpenAI 兼容服务示例：
 *   OpenAI     https://api.openai.com/v1/        key=sk-...        chat=gpt-4o-mini  asr=whisper-1  tts=tts-1
 *   DeepSeek   https://api.deepseek.com/v1/      chat=deepseek-chat（ASR/TTS 需另配或用本地兜底）
 *   通义/智谱   按其 OpenAI 兼容端点填写
 *
 * 注意：ASR/TTS 是否兼容取决于供应商。任一云端环节失败会自动降级到本地实现，
 * 所以只填 chat 的 key 也能跑通（识别用系统、翻译用云端、播报用系统 TTS）。
 */
object AppSettings {
    val cloud = CloudConfig(
        baseUrl = "https://api.openai.com/v1/",
        apiKey = "",                 // ← 填你的 API Key
        asrModel = "whisper-1",
        chatModel = "gpt-4o-mini",
        ttsModel = "tts-1",
        ttsVoice = "alloy"
    )

    /**
     * 双人房间配置。两端各装一个 App：
     *   A 手机：myLang=ZH, otherLang=EN, selfRole="A"
     *   B 手机：myLang=EN, otherLang=ZH, selfRole="B"
     * 两台手机连同一 WiFi，serverUrl 填 A 或运行信令服务器的机器局域网 IP。
     */
    val room = RoomConfig(
        serverUrl = "ws://192.168.0.114:8787",   // ← 信令服务器所在电脑的局域网 IP
        roomId = "demo",
        myLang = Lang.ZH,
        otherLang = Lang.EN,
        selfRole = "A"
    )

    /** 自动 VAD 参数：安静环境用默认值；嘈杂环境把两个阈值调高（如 -35/-45）。 */
    val vad = VadConfig()
}
