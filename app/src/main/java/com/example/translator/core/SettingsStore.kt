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
    private const val K_PARTNER_LANG = "partner_lang"
    private const val K_VISION_MODEL = "vision_model"
    private const val K_UI_LANG = "ui_lang"
    private const val K_DEV_MODE = "dev_mode"

    /**
     * DeepSeek 默认模板（当前默认服务商）。
     * - deepseek-flash 同时支持文本翻译与图像理解（拍照翻译）
     * - ASR/TTS 用 DeepSeek 专用接口，模型名仅作展示，不随请求发送
     * - TTS 音色只有 stella（海星女声）和 tide（暗潮男声）
     * - 西语按既定规则只出文字不播报；DeepSeek TTS 也不支持西语
     */
    val DEEPSEEK = CloudConfig(
        baseUrl = "https://api.deepseek.com/",
        apiKey = "",
        asrModel = "deepseek-asr",
        chatModel = "deepseek-flash",
        ttsModel = "deepseek-tts",
        ttsVoice = "stella",
        partnerLangCode = "en",
        visionModel = "deepseek-flash"
    )

    /** 硅基流动模板（开发者模式可一键切回）。 */
    val SILICONFLOW = CloudConfig(
        baseUrl = "https://api.siliconflow.cn/v1/",
        apiKey = "",
        // Qwen3-ASR：支持中英西日韩等 52 种语言 + 自带语言检测，是支持西语的关键。
        asrModel = "Qwen/Qwen3-ASR-1.7B",
        chatModel = "Qwen/Qwen2.5-7B-Instruct",
        ttsModel = "FunAudioLLM/CosyVoice2-0.5B",
        ttsVoice = "FunAudioLLM/CosyVoice2-0.5B:alex",
        partnerLangCode = "en",
        visionModel = "Qwen/Qwen3-VL-8B-Instruct"
    )

    /** 当前默认服务商模板。 */
    val DEFAULT: CloudConfig get() = DEEPSEEK

    fun load(context: Context): CloudConfig {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // 迁移：老版本默认存的 SenseVoiceSmall 不支持西语，自动升级为 Qwen3-ASR。
        // 只有值恰好等于旧默认值时才升级，用户手动选的其他模型不受影响。
        val storedAsr = p.getString(K_ASR_MODEL, DEFAULT.asrModel) ?: DEFAULT.asrModel
        val asr = if (storedAsr == "FunAudioLLM/SenseVoiceSmall") DEFAULT.asrModel else storedAsr
        return CloudConfig(
            baseUrl = p.getString(K_BASE_URL, DEFAULT.baseUrl) ?: DEFAULT.baseUrl,
            apiKey = p.getString(K_API_KEY, "") ?: "",
            asrModel = asr,
            chatModel = p.getString(K_CHAT_MODEL, DEFAULT.chatModel) ?: DEFAULT.chatModel,
            ttsModel = p.getString(K_TTS_MODEL, DEFAULT.ttsModel) ?: DEFAULT.ttsModel,
            ttsVoice = p.getString(K_TTS_VOICE, DEFAULT.ttsVoice) ?: DEFAULT.ttsVoice,
            partnerLangCode = p.getString(K_PARTNER_LANG, DEFAULT.partnerLangCode) ?: DEFAULT.partnerLangCode,
            visionModel = p.getString(K_VISION_MODEL, DEFAULT.visionModel) ?: DEFAULT.visionModel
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
            putString(K_PARTNER_LANG, config.partnerLangCode.trim())
            putString(K_VISION_MODEL, config.visionModel.trim())
            apply()
        }
    }

    /** 云端是否启用（有 Key 且 baseUrl 有效）。 */
    fun isConfigured(context: Context): Boolean = load(context).isUsable

    /**
     * 界面语言：zh / en / es。默认跟随系统，但只在这三种内生效——
     * 系统为其他语言时回退到中文（本 App 只提供中英西三套界面文案）。
     * 返回的是实际生效的界面语言码。
     */
    fun getUiLang(context: Context): String {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = p.getString(K_UI_LANG, "system") ?: "system"
        if (stored in setOf("zh", "en", "es")) return stored
        // system：映射系统语言到支持的三套
        val sys = context.resources.configuration.locales.get(0)?.language ?: "zh"
        return when (sys.lowercase()) {
            "en" -> "en"
            "es" -> "es"
            else -> "zh"
        }
    }

    fun saveUiLang(context: Context, code: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(K_UI_LANG, code).apply()
    }

    /** 开发者模式：解锁高级字段编辑。默认关闭，避免普通用户误改导致云端失效。 */
    fun isDevMode(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(K_DEV_MODE, false)

    fun saveDevMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(K_DEV_MODE, enabled).apply()
    }
}
