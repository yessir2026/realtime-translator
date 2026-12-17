package com.example.translator.core

import android.content.Context

/**
 * 云端配置本地持久化：用户可在 App 内设置页直接填 Key / baseUrl / 模型名，
 * 保存后重建 Activity，各引擎用新配置重新初始化，无需改代码重新编译。
 *
 * 默认值预填硅基流动（国内直连、注册实名送额度、OpenAI 兼容），apiKey 留空。
 * apiKey 为空时云端链路自动禁用，全部走本地离线引擎（行为与之前一致）。
 */
object SettingsStore {
    private const val PREFS = "translator_settings"
    private const val K_BASE_URL = "base_url"
    private const val K_API_KEY = "api_key"
    private const val K_ASR_MODEL = "asr_model"
    private const val K_CHAT_MODEL = "chat_model"
    private const val K_TTS_MODEL = "tts_model"
    private const val K_TTS_VOICE = "tts_voice"

    /** 硅基流动默认模板（可在设置页一键填入）。 */
    val SILICONFLOW = CloudConfig(
        baseUrl = "https://api.siliconflow.cn/v1/",
        apiKey = "",
        asrModel = "FunAudioLLM/SenseVoiceSmall",
        chatModel = "Qwen/Qwen2.5-7B-Instruct",
        ttsModel = "FunAudioLLM/CosyVoice2-0.5B",
        ttsVoice = "FunAudioLLM/CosyVoice2-0.5B:alex"
    )

    fun load(context: Context): CloudConfig {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return CloudConfig(
            baseUrl = p.getString(K_BASE_URL, SILICONFLOW.baseUrl) ?: SILICONFLOW.baseUrl,
            apiKey = p.getString(K_API_KEY, "") ?: "",
            asrModel = p.getString(K_ASR_MODEL, SILICONFLOW.asrModel) ?: SILICONFLOW.asrModel,
            chatModel = p.getString(K_CHAT_MODEL, SILICONFLOW.chatModel) ?: SILICONFLOW.chatModel,
            ttsModel = p.getString(K_TTS_MODEL, SILICONFLOW.ttsModel) ?: SILICONFLOW.ttsModel,
            ttsVoice = p.getString(K_TTS_VOICE, SILICONFLOW.ttsVoice) ?: SILICONFLOW.ttsVoice
        )
    }

    fun save(context: Context, config: CloudConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            putString(K_BASE_URL, config.baseUrl.trim())
            putString(K_API_KEY, config.apiKey.trim())
            putString(K_ASR_MODEL, config.asrModel.trim())
            putString(K_CHAT_MODEL, config.chatModel.trim())
            putString(K_TTS_MODEL, config.ttsModel.trim())
            putString(K_TTS_VOICE, config.ttsVoice.trim())
            apply()
        }
    }

    /** 云端是否启用（有 Key 且 baseUrl 有效）。 */
    fun isConfigured(context: Context): Boolean = load(context).isUsable
}
