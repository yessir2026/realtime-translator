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

        private fun cjkRatio(s: String): Float {
            if (s.isEmpty()) return 0f
            return countCjk(s).toFloat() / s.length
        }

        private fun latinRatio(s: String): Float {
            if (s.isEmpty()) return 0f
            var latin = 0
            for (ch in s) if (ch in 'a'..'z' || ch in 'A'..'Z') latin++
            return latin.toFloat() / s.length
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
        // 字符构成纯度 + 内容量共同判决。
        // 关键教训：短词时中英两路纯度都可能是 1.0（如「来」vs「hello」），
        // 只看纯度会永远偏向中文。加入「内容量」——英文一个词由多个字母组成，
        // 按字母数/2 折算成与汉字可比的单位，谁的实质内容更多就更可能是正确语言。
        val zhCjk = cjkRatio(zhText)
        val enLatin = latinRatio(enText)
        val zhChars = countCjk(zhText).toFloat()
        val enLetters = countLatin(enText).toFloat()
        val zhConf = zh?.avgConf ?: 0f
        val enConf = en?.avgConf ?: 0f
        // 得分 = 内容量 × 纯度 × (1 + 置信度)。置信度读不到时为 0，不影响相对比较。
        val zhScore = zhChars * zhCjk * (1f + zhConf)
        val enScore = (enLetters / 2f) * enLatin * (1f + enConf)

        val picked: Lang
        val pickedText: String
        if (zhText.isBlank() && enText.isBlank()) {
            picked = Lang.ZH
            pickedText = ""
        } else if (enScore > zhScore && enText.isNotBlank()) {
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
                "| ZH score=${"%.2f".format(zhScore)} (${zhChars}字,纯${"%.2f".format(zhCjk)},conf=${"%.2f".format(zhConf)})「${zhText.take(12)}」 " +
                "| EN score=${"%.2f".format(enScore)} (${enLetters}字母,纯${"%.2f".format(enLatin)},conf=${"%.2f".format(enConf)})「${enText.take(12)}」"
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
