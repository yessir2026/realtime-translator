package com.example.translator.engine

import com.example.translator.core.CloudConfig
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File

data class AsrResult(val text: String, val source: EngineSource)

/** 自动语言检测的结果：识别文本 + 判定出的语言 + 引擎来源。 */
data class AutoAsrResult(val text: String, val lang: Lang, val source: EngineSource)

interface AsrEngine {
    suspend fun transcribe(audio: File, lang: Lang): AsrResult
}

/** 云端语音识别：把录音文件传上去，返回文字。 */
class CloudAsrEngine(private val config: CloudConfig) : AsrEngine {
    private val api: CloudApi = CloudApiFactory.create(config)

    private suspend fun call(audio: File, langCode: String): AsrResponse {
        val auth = "Bearer ${config.apiKey}"
        val mime = if (audio.extension.equals("wav", ignoreCase = true))
            "audio/wav" else "audio/m4a"
        val filePart = MultipartBody.Part.createFormData(
            "file", audio.name, audio.asRequestBody(mime.toMediaTypeOrNull())
        )
        // Qwen3-ASR：language 传空串会让硅基流动返回 400。自动检测时应「完全不带」该字段，
        // 模型才会自己判定语言并在响应里返回 language。指定语言时才带该 part。
        val languagePart = if (langCode.isBlank()) null else langCode.toRequestBody()
        return api.transcribe(
            auth = auth,
            model = config.asrModel.toRequestBody(),
            language = languagePart,
            responseFormat = "json".toRequestBody(),
            file = filePart
        )
    }

    override suspend fun transcribe(audio: File, lang: Lang): AsrResult {
        val res = call(audio, lang.code)
        return AsrResult(res.text.trim(), EngineSource.CLOUD)
    }

    /**
     * 自动语言检测：用 Qwen3-ASR 多语言模型，让它自己判断语言。
     * language 传空串 = 不提示，模型按音频自动判定；返回结果里带 language 全称。
     * 旧模型（SenseVoice）不带该字段，此时按文本字符兜底判中英。
     */
    suspend fun transcribeAuto(audio: File): AutoAsrResult {
        val res = call(audio, "")
        val text = res.text.trim()
        val lang = mapLanguage(res.language, text)
        return AutoAsrResult(text, lang, EngineSource.CLOUD)
    }

    companion object {
        /** Qwen3-ASR 返回 Chinese/English/Spanish...；也兼容 zh/es 等 code。 */
        fun mapLanguage(language: String, text: String): Lang {
            val raw = language.lowercase().replace(Regex("[^a-z]"), "")
            // 1) 英文全称（Qwen3-ASR 实际返回值）
            val byName = when {
                raw.startsWith("chinese") || raw.startsWith("mandarin") || raw.startsWith("yue") -> Lang.ZH
                raw.startsWith("english") -> Lang.EN
                raw.startsWith("spanish") -> Lang.ES
                raw.startsWith("japanese") -> Lang.JA
                raw.startsWith("korean") -> Lang.KO
                raw.startsWith("french") -> Lang.FR
                raw.startsWith("german") -> Lang.DE
                else -> null
            }
            if (byName != null) return byName
            // 2) 精确 code（zh/en/es...）
            Lang.entries.firstOrNull { it.code == raw }?.let { return it }
            // 3) 无 language 字段（SenseVoice 等）按字符构成兜底
            var cjk = 0
            var latin = 0
            for (ch in text) {
                if (ch.code in 0x4E00..0x9FFF) cjk++
                else if (ch in 'a'..'z' || ch in 'A'..'Z') latin++
            }
            return if (latin > cjk) Lang.EN else Lang.ZH
        }
    }
}
