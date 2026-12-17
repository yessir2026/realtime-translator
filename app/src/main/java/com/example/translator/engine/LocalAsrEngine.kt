package com.example.translator.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.translator.core.CloudConfig
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import java.io.File
import java.io.FileInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 本地离线语音识别：Vosk 中文/英文小模型，识别 16kHz/16bit/mono WAV 文件。
 * 模型首次从 assets 解压到 filesDir，之后复用；解压回调在主线程，其余在 IO 线程。
 *
 * 两种能力：
 *  - transcribe(audio, lang)：按指定语言识别（保留给云端/PTT 等已知语言的场景）。
 *  - transcribeAuto(audio)：中英双模型并行识别，按置信度+字符构成自动判定语言，
 *    这是单机双向互译的核心——不再依赖编译期写死的 myLang。
 */
class LocalAsrEngine(private val context: Context) : AsrEngine {

    companion object {
        @Volatile
        private var cachedZh: Model? = null
        @Volatile
        private var cachedEn: Model? = null
        private const val ASSET_ZH = "vosk-model-small-cn-0.22"
        private const val DIR_ZH = "vosk-model-cn"
        private const val ASSET_EN = "vosk-model-small-en-us-0.15"
        private const val DIR_EN = "vosk-model-en"
        private const val TAG = "PerfASR"

        /** Vosk finalResult 的 result[] 里每个词带 conf，取平均作为置信度。 */
        private fun averageConfidence(jsonStr: String): Float = try {
            val arr = JSONObject(jsonStr).optJSONArray("result") ?: return 0f
            var sum = 0.0
            var n = 0
            for (i in 0 until arr.length()) {
                val conf = arr.optJSONObject(i)?.optDouble("conf", -1.0) ?: -1.0
                if (conf >= 0.0) { sum += conf; n++ }
            }
            if (n > 0) (sum / n).toFloat() else 0f
        } catch (_: Exception) { 0f }

        private fun countCjk(s: String): Int {
            var n = 0
            for (ch in s) if (ch.code in 0x4E00..0x9FFF) n++
            return n
        }

        private fun countLatin(s: String): Int {
            var n = 0
            for (ch in s) if (ch in 'a'..'z' || ch in 'A'..'Z') n++
            return n
        }

        /** 英文单词数：按空白切分，忽略标点。一个英文词≈一个汉字的信息量，比字母数更适合做跨语言内容量对比。 */
        private fun countLatinWords(s: String): Int {
            return s.trim().split(Regex("\\s+")).count { w -> w.any { c -> c in 'a'..'z' || c in 'A'..'Z' } }
        }

        /** 英文功能词命中数：真英语句子几乎必含 these，是区分「真英文」与「中文被英文模型幻觉拼凑」的强信号。 */
        private val FUNCTION_WORDS = setOf(
            "i", "you", "we", "he", "she", "it", "they", "me", "him", "her", "us", "them", "my", "your", "our",
            "is", "am", "are", "was", "were", "be", "been", "do", "does", "did", "have", "has", "had",
            "the", "a", "an", "this", "that", "these", "those", "and", "or", "but", "if", "so", "because",
            "in", "on", "at", "to", "of", "for", "with", "from", "by", "what", "how", "when", "where", "why",
            "can", "will", "would", "could", "should", "not", "no", "yes", "please", "thanks", "hello", "ok"
        )

        private fun countFunctionWords(s: String): Int {
            return s.lowercase().split(Regex("[^a-z]+")).count { it in FUNCTION_WORDS }
        }

        /** 去掉空格后的字符比例，避免 Vosk「我 说 的 是 中文」这类带空格输出把纯度稀释。 */
        private fun cjkRatio(s: String): Float {
            val compact = s.filter { !it.isWhitespace() }
            if (compact.isEmpty()) return 0f
            return countCjk(compact).toFloat() / compact.length
        }

        private fun latinRatio(s: String): Float {
            val compact = s.filter { !it.isWhitespace() }
            if (compact.isEmpty()) return 0f
            return countLatin(compact).toFloat() / compact.length
        }
    }

    /** 后台预热：启动时解压并加载 Vosk 模型，避免第一句话等待。 */
    fun warmUp(lang: Lang) {
        if (lang != Lang.ZH && lang != Lang.EN) return
        val cached = when (lang) { Lang.ZH -> cachedZh; Lang.EN -> cachedEn; else -> null }
        if (cached != null) return
        val t0 = System.currentTimeMillis()
        Log.d(TAG, "ASR ${lang.code} 模型预热开始...")
        Handler(Looper.getMainLooper()).post {
            try {
                val (asset, dir) = when (lang) {
                    Lang.ZH -> ASSET_ZH to DIR_ZH
                    else -> ASSET_EN to DIR_EN
                }
                StorageService.unpack(
                    context, asset, dir,
                    { loaded ->
                        if (lang == Lang.ZH) cachedZh = loaded else cachedEn = loaded
                        Log.d(TAG, "ASR ${lang.code} 模型预热完成 ${System.currentTimeMillis() - t0}ms")
                    },
                    { ex -> Log.w(TAG, "ASR ${lang.code} 预热失败：${ex.message}") }
                )
            } catch (t: Throwable) {
                Log.w(TAG, "ASR ${lang.code} 预热异常：${t.message}")
            }
        }
    }

    override suspend fun transcribe(audio: File, lang: Lang): AsrResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val r = recognizeWith(audio, lang)
        Log.d(TAG, "ASR[${lang.code}] 识别「${r.text.take(16)}」耗时 ${System.currentTimeMillis() - t0}ms")
        AsrResult(r.text, EngineSource.LOCAL)
    }

    /**
     * 单机双向互译核心：同一段音频分别用中文、英文模型并行识别，
     * 再按「识别文本字符构成 + 词级平均置信度」判定这是中文还是英文。
     */
    suspend fun transcribeAuto(audio: File): AutoAsrResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val (zh, en) = awaitAll(
            async { runCatching { recognizeWith(audio, Lang.ZH) }.getOrNull() },
            async { runCatching { recognizeWith(audio, Lang.EN) }.getOrNull() }
        )

        val zhText = zh?.text.orEmpty().trim()
        val enText = en?.text.orEmpty().trim()

        // ── 语言判决（关键教训）────────────────────────────────────────────
        // Vosk small 模型的 finalResult 只有 {"text": ...}，没有词级 conf，
        // 所以置信度恒为 0，不能用。更麻烦的是：两个单语言模型都会对「非目标语言」
        // 的语音强行拼出本语言的文本（如把中文「我说的是中文」拼成
        // "what sort of thumb when"），因此不能简单比谁输出更长。
        //
        // 判决依据：
        //   1) 内容量用「中文字数」对比「英文词数」——一个英文词≈一个汉字的信息量。
        //      之前用字母数会让幻觉英文串（十几个字母）虚高，压过真实中文。
        //   2) 纯度忽略空格计算，避免 Vosk「我 说 的 是 中文」被空格稀释。
        //   3) 英文功能词命中（i/you/the/is/what...）是真英文的强信号，给加权。
        //   4) 打平偏向中文（用户主要说中文）。
        val zhCjk = cjkRatio(zhText)
        val enLatin = latinRatio(enText)
        val zhChars = countCjk(zhText).toFloat()
        val enWords = countLatinWords(enText).toFloat()
        val enFuncHits = countFunctionWords(enText).toFloat()

        val zhScore = zhChars * zhCjk
        // 功能词适度加权（0.3）：真英文句多含功能词，但幻觉串也会命中 what/of/when，
        // 权重过大会把中文误夺走，实测 0.3 在「我说的中文/what sort of thumb when」「what i saw you」等样本上均可正确区分。
        val enScore = enWords * enLatin + enFuncHits * 0.3f

        val picked: Lang
        val pickedText: String
        if (zhText.isBlank() && enText.isBlank()) {
            picked = Lang.ZH
            pickedText = ""
        } else if (enText.isNotBlank() && enScore > zhScore + 0.5f) {
            // 英文需明显胜出（+0.5 margin）才判英文，避免幻觉短英文串误夺。
            picked = Lang.EN
            pickedText = enText
        } else if (zhText.isNotBlank()) {
            picked = Lang.ZH
            pickedText = zhText
        } else {
            picked = Lang.EN
            pickedText = enText
        }
        Log.d(
            TAG,
            "自动检测=${picked.code}「${pickedText.take(16)}」耗时 ${System.currentTimeMillis() - t0}ms " +
                "| ZH score=${"%.2f".format(zhScore)} (${zhChars}字,纯${"%.2f".format(zhCjk)})「${zhText.take(12)}」 " +
                "| EN score=${"%.2f".format(enScore)} (${enWords}词,纯${"%.2f".format(enLatin)},功能词${enFuncHits})「${enText.take(12)}」"
        )
        AutoAsrResult(pickedText, picked, EngineSource.LOCAL)
    }

    private data class Recognized(val text: String, val avgConf: Float)

    /** 用单个 Vosk 模型识别文件，返回文本 + 词级平均置信度。 */
    private suspend fun recognizeWith(audio: File, lang: Lang): Recognized {
        val model = getModel(lang)
        val rec = Recognizer(model, 16000f)
        try {
            FileInputStream(audio).use { fis ->
                // 跳过标准 WAV 的 44 字节头，剩下的是 16bit PCM
                if (fis.skip(44) != 44L) throw IllegalStateException("音频文件过短")
                val buffer = ByteArray(4096)
                var read: Int
                while (fis.read(buffer).also { read = it } > 0) {
                    rec.acceptWaveForm(buffer, read)
                }
            }
            val finalStr = rec.finalResult
            if (finalStr.isNotBlank()) Log.d(TAG, "RAW[${lang.code}] ${finalStr.take(400)}")
            val json = JSONObject(finalStr)
            val text = json.optString("text", "").ifBlank {
                runCatching { JSONObject(rec.result).optString("text", "") }.getOrDefault("")
            }
            val avgConf = averageConfidence(finalStr)
            return Recognized(text.trim(), avgConf)
        } finally {
            rec.close()
        }
    }

    private suspend fun getModel(lang: Lang): Model {
        val cached = when (lang) {
            Lang.ZH -> cachedZh
            Lang.EN -> cachedEn
            else -> null
        }
        if (cached != null) return cached

        // 只内置中英双语离线模型；其他语言请使用云端 Key。
        val (asset, dir, label) = when (lang) {
            Lang.ZH -> Triple(ASSET_ZH, DIR_ZH, "中文")
            Lang.EN -> Triple(ASSET_EN, DIR_EN, "英文")
            else -> throw IllegalStateException("${lang.promptName}暂无离线识别模型，请配置 API Key")
        }

        // StorageService.unpack 的回调直接返回已加载好的 Model（它内部按正确路径加载），
        // 直接用它，避免自己拼路径出错；重复调用时它会复用已解压的目录。
        val model = suspendCancellableCoroutine<Model> { cont ->
            Handler(Looper.getMainLooper()).post {
                try {
                    StorageService.unpack(
                        context, asset, dir,
                        { loaded -> if (cont.isActive) cont.resume(loaded) },
                        { ex ->
                            if (cont.isActive) cont.resumeWithException(
                                IllegalStateException("加载${label}离线语音模型失败：${ex.message ?: "未知错误"}")
                            )
                        }
                    )
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWithException(t)
                }
            }
        }
        when (lang) {
            Lang.ZH -> cachedZh = model
            Lang.EN -> cachedEn = model
            else -> Unit
        }
        return model
    }

}

/** 云端优先，失败自动降级本地 Vosk。任何一环抛异常都能兜住。 */
class FallbackAsrEngine(
    private val cloud: CloudAsrEngine,
    private val local: LocalAsrEngine,
    private val config: CloudConfig
) : AsrEngine {
    override suspend fun transcribe(audio: File, lang: Lang): AsrResult {
        if (config.isUsable) {
            try {
                return cloud.transcribe(audio, lang)
            } catch (t: Throwable) {
                // 云端失败，继续走本地 Vosk
            }
        }
        return local.transcribe(audio, lang)
    }

    /** 自动语言检测：离线路线直接用本地双模型（当前无 Key 时的主路径）。 */
    suspend fun transcribeAuto(audio: File): AutoAsrResult = local.transcribeAuto(audio)

    fun warmUp(lang: Lang) = local.warmUp(lang)
}
