package com.example.translator.core

import kotlinx.serialization.Serializable

/** 支持的语言。code 用于云端 API 与 ML Kit；promptName 用于给大模型下指令。 */
enum class Lang(val code: String, val promptName: String, val mlKitCode: String) {
    ZH("zh", "中文", "zh"),
    EN("en", "英文", "en"),
    JA("ja", "日文", "ja"),
    KO("ko", "韩文", "ko"),
    FR("fr", "法文", "fr"),
    DE("de", "德文", "de"),
    ES("es", "西班牙文", "es");

    companion object {
        fun fromCode(code: String): Lang = entries.firstOrNull { it.code == code } ?: ZH
    }
}

/** 引擎来源，UI 上显示当前这一句由谁完成。 */
enum class EngineSource { CLOUD, LOCAL }

/** 一次识别+翻译的结果。 */
data class TranslationEvent(
    val id: String = "",
    val direction: Direction,
    val original: String,
    val translated: String,
    val asrSource: EngineSource,
    val mtSource: EngineSource,
    val ttsSource: EngineSource,
    val timestampMs: Long = System.currentTimeMillis()
)

enum class Direction { MY_TO_OTHER, OTHER_TO_MY }

/** 流水线运行状态。 */
sealed class PipelineState {
    data object Idle : PipelineState()
    data object AutoListening : PipelineState()
    data class Listening(val partial: String = "") : PipelineState()
    data class Recognizing(val audioSeconds: Float) : PipelineState()
    data class Translating(val recognizedText: String) : PipelineState()
    data class Speaking(val text: String) : PipelineState()
    data class Error(val message: String) : PipelineState()
}

/** 云端 API 配置。baseUrl 需指向 OpenAI 兼容服务。 */
data class CloudConfig(
    val baseUrl: String = "https://api.openai.com/v1/",
    val apiKey: String = "",
    val asrModel: String = "Qwen/Qwen3-ASR-1.7B",
    val chatModel: String = "Qwen/Qwen2.5-7B-Instruct",
    val ttsModel: String = "FunAudioLLM/CosyVoice2-0.5B",
    val ttsVoice: String = "FunAudioLLM/CosyVoice2-0.5B:alex",
    // 对方语言：说中文时翻成这门语言（EN/ES）。说外语时一律翻成中文给自己听。
    val partnerLangCode: String = "en",
    // 拍照翻译用的视觉模型（多模态：识别图中文字并翻译）
    val visionModel: String = "Qwen/Qwen3-VL-8B-Instruct"
) {
    val isUsable: Boolean get() = apiKey.isNotBlank() && baseUrl.isNotBlank()
    val partnerLang: Lang get() = Lang.fromCode(partnerLangCode)
    /**
     * 服务商识别：DeepSeek 的 chat/视觉走标准 OpenAI 格式，但 ASR/TTS 是
     * /v1/tools/asr、/v1/tools/tts 专用接口（字段名与 OpenAI 不同）。
     * 用 baseUrl 自动识别，开发者模式填任意兼容端点时也能正确选路。
     */
    val isDeepSeek: Boolean get() = baseUrl.contains("deepseek", ignoreCase = true)
}

/** 房间/角色配置。role=A 说 myLang，role=B 说 otherLang。 */
data class RoomConfig(
    val serverUrl: String = "ws://192.168.1.100:8787",
    val roomId: String = "demo",
    val myLang: Lang = Lang.ZH,
    val otherLang: Lang = Lang.EN,
    val selfRole: String = "A"
) {
    val otherRole: String get() = if (selfRole == "A") "B" else "A"
}

/** 信令消息信封（与 server/index.js 约定一致）。 */
@Serializable
data class SignalEnvelope(
    val type: String,
    val room: String,
    val from: String,
    val to: String = "",
    val payload: String = "",
    val ts: Long = 0L
)

@Serializable
data class TranslatePayload(
    val original: String,
    val translated: String,
    val fromLang: String,
    val toLang: String
)
