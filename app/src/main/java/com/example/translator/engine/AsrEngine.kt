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
        // DeepSeek 专用接口：只收 file，无 model/language/response_format，自动识别语种。
        // 它不返回 language 字段，语言判定完全交给 mapLanguage 按识别文本字符推断。
        if (config.isDeepSeek) {
            val res = api.transcribeDeepSeek(auth = auth, file = filePart)
            return AsrResponse(res.text, "")
        }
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
        /**
         * 判定语言。关键教训：Qwen3-ASR 的 language 标签极不可靠——真机日志里同一句西语
         * 「Hola...」被标成 Chinese/Japanese，合成西语被标成 Thai，但识别文本本身是对的。
         * 因此改为「优先按识别文本字符判定」，language 标签只在文本无有效字符时才用，
         * 且标签为可疑值时绝不覆盖明确的文本证据。
         */
        fun mapLanguage(language: String, text: String): Lang {
            var han = 0      // CJK 汉字（中文/日文共用）
            var latin = 0    // 拉丁字母
            var kana = 0     // 日文假名
            var hangul = 0   // 韩文
            for (ch in text) {
                val c = ch.code
                when {
                    c in 0x3040..0x30FF -> kana++
                    c in 0xAC00..0xD7AF -> hangul++
                    c in 0x4E00..0x9FFF -> han++
                    ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
                }
            }
            // 1) 文本证据优先：假名/谚文/汉字/拉丁字母是听写结果的硬证据，
            //    比 API 的 language 标签可信得多。
            if (kana > 0) return Lang.JA
            if (hangul > 0) return Lang.KO
            if (han > 0 && han >= latin) return Lang.ZH
            if (latin > 0 && latin > han) {
                // 拉丁字母：区分英文/西语。优先用西语特征（特殊字符或常见词），
                // 因为判错的代价高；language 标签只在明确是 spanish 时才采信。
                val hasSpanishMark = text.any { it in "ñáéíóúü¿¡" } ||
                    Regex("(hola|gracias|buenos|días|dia|noche|qué|que|como|cómo|estás|estas|señor|por favor|buenas)", RegexOption.IGNORE_CASE)
                        .containsMatchIn(text)
                val raw = language.lowercase().replace(Regex("[^a-z]"), "")
                if (hasSpanishMark || raw.startsWith("spanish")) return Lang.ES
                return Lang.EN
            }
            // 2) 文本为空或无有效字符（纯标点/数字），才退回 language 标签
            val raw = language.lowercase().replace(Regex("[^a-z]"), "")
            return when {
                raw.startsWith("chinese") || raw.startsWith("mandarin") || raw.startsWith("yue") -> Lang.ZH
                raw.startsWith("english") -> Lang.EN
                raw.startsWith("spanish") -> Lang.ES
                raw.startsWith("japanese") -> Lang.JA
                raw.startsWith("korean") -> Lang.KO
                else -> Lang.ZH
            }
        }
    }
}
