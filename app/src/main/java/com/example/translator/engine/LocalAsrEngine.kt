package com.example.translator.engine

import android.content.Context
import android.util.Log
import com.example.translator.core.CloudConfig
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 本地离线语音识别：sherpa-onnx SenseVoice（zh/en/ja/ko/yue 多语言单模型）。
 *
 * 相比旧的 Vosk small（40MB，双模型并行还靠字符比例猜语言），SenseVoice 是
 * 工业级模型（int8 约 230MB），中文/英文识别准确率高一个量级，且识别结果自带
 * 语言标签（result.lang = "<|zh|>" / "<|en|>"），无需再靠字符比例猜语言——
 * 这从根本上解决了「说中文被幻觉英文串误判」的问题。
 *
 * 模型由 CI 下载到 assets/asr/，首次创建 Recognizer 时直接读 assets（不解压），
 * 之后复用单例。识别全程在 IO 线程。
 */
class LocalAsrEngine(private val context: Context) : AsrEngine {

    companion object {
        private const val TAG = "PerfASR"
        private const val MODEL = "asr/model.int8.onnx"
        private const val TOKENS = "asr/tokens.txt"

        @Volatile
        private var recognizer: OfflineRecognizer? = null

        private fun getRecognizer(context: Context): OfflineRecognizer = synchronized(this) {
            recognizer ?: run {
                val t0 = System.currentTimeMillis()
                Log.d(TAG, "SenseVoice 模型开始加载...")
                val config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        senseVoice = OfflineSenseVoiceModelConfig(
                            model = MODEL,
                            // language 留空 = 自动检测语言，result.lang 才有意义
                            language = "",
                            useInverseTextNormalization = true
                        ),
                        tokens = TOKENS,
                        numThreads = 4
                    )
                )
                OfflineRecognizer(assetManager = context.assets, config = config).also {
                    recognizer = it
                    Log.d(TAG, "SenseVoice 模型加载完成，耗时 ${System.currentTimeMillis() - t0}ms")
                }
            }
        }

        /** 16bit LE mono WAV → FloatArray（跳过头部，short/32768）。 */
        private fun readWav(file: File): FloatArray {
            FileInputStream(file).use { fis ->
                val all = fis.readBytes()
                require(all.size > 44) { "音频文件过短" }
                // 兼容带额外 chunk 的 WAV：找 "data" 标记，其后 4 字节是数据长度
                var offset = 12
                var dataLen = 0
                while (offset + 8 <= all.size) {
                    val id = String(all, offset, 4, Charsets.US_ASCII)
                    val size = ByteBuffer.wrap(all, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    if (id == "data") {
                        dataLen = size
                        offset += 8
                        break
                    }
                    offset += 8 + size + (size and 1)
                }
                if (dataLen <= 0) dataLen = all.size - 44
                val n = minOf(dataLen / 2, (all.size - offset) / 2)
                if (n <= 0) return FloatArray(0)
                val out = FloatArray(n)
                val bb = ByteBuffer.wrap(all, offset, n * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until n) out[i] = bb.short / 32768f
                return out
            }
        }

        /** SenseVoice 的 lang 标签 → Lang 枚举；非中英（如日语）按文本字符兜底。 */
        private fun mapLang(tag: String, text: String): Lang {
            val t = tag.lowercase()
            when {
                "zh" in t || "yue" in t -> return Lang.ZH
                "en" in t -> return Lang.EN
            }
            // 兜底：SenseVoice 正常会给出标签，这里仅按字符构成保险
            var cjk = 0
            var latin = 0
            for (ch in text) {
                if (ch.code in 0x4E00..0x9FFF) cjk++
                else if (ch in 'a'..'z' || ch in 'A'..'Z') latin++
            }
            return if (latin > cjk) Lang.EN else Lang.ZH
        }
    }

    /** 后台预热：启动时加载 SenseVoice 模型，避免第一句话等待。保留 lang 参数以兼容调用方。 */
    fun warmUp(lang: Lang = Lang.ZH) {
        try {
            getRecognizer(context)
        } catch (t: Throwable) {
            Log.w(TAG, "SenseVoice 预热失败：${t.message}")
        }
    }

    /** 兼容旧接口：按指定语言识别（单机双向实际走 transcribeAuto）。 */
    override suspend fun transcribe(audio: File, lang: Lang): AsrResult = withContext(Dispatchers.IO) {
        val r = recognize(audio)
        AsrResult(r.first, EngineSource.LOCAL)
    }

    /**
     * 单机双向互译核心：SenseVoice 单次识别同时拿到文本 + 语言。
     * 不再需要双模型并行 + 置信度/字符比例猜语言。
     */
    suspend fun transcribeAuto(audio: File): AutoAsrResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val (text, langTag) = recognize(audio)
        val lang = if (text.isBlank()) Lang.ZH else mapLang(langTag, text)
        Log.d(
            TAG,
            "自动检测=${lang.code}「${text.take(24)}」耗时 ${System.currentTimeMillis() - t0}ms | lang标签=$langTag"
        )
        AutoAsrResult(text, lang, EngineSource.LOCAL)
    }

    /** 调用 SenseVoice 识别，返回 (干净文本, 语言标签)。 */
    private fun recognize(audio: File): Pair<String, String> {
        val samples = readWav(audio)
        if (samples.isEmpty()) return "" to ""
        val rec = getRecognizer(context)
        val stream = rec.createStream()
        try {
            stream.acceptWaveform(samples, 16000)
            rec.decode(stream)
            val result = rec.getResult(stream)
            // SenseVoice 的 result.text 已剥掉 <|xx|> 标签，是干净文本；
            // result.lang 形如 "<|zh|>" / "<|en|>"。
            return result.text.trim() to result.lang
        } finally {
            stream.release()
        }
    }

    fun shutdown() {
        recognizer?.release()
        recognizer = null
    }
}

/**
 * 云端优先，失败自动降级本地 SenseVoice。
 *
 * transcribeAuto（单机自动语言检测）：
 *   有 Key 时优先走云端 Qwen3-ASR——单模型支持中英西日韩等 52 种语言，
 *   且识别结果自带 language 字段，是支持西班牙语的唯一途径；
 *   无 Key 或云端失败时降级本地 SenseVoice（仅中英日韩粤，无西语）。
 */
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
                Log.w(TAG, "云端 ASR 失败，降级本地 SenseVoice：${t.message}")
            }
        }
        return local.transcribe(audio, lang)
    }

    suspend fun transcribeAuto(audio: File): AutoAsrResult {
        // 西语等多语言必须靠云端 Qwen3-ASR（本地 SenseVoice 不支持西语）。
        if (config.isUsable) {
            try {
                return cloud.transcribeAuto(audio).also {
                    Log.d(TAG, "云端多语言识别：${it.lang.code}「${it.text.take(24)}」")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "云端多语言识别失败，降级本地 SenseVoice：${t.message}")
            }
        }
        return local.transcribeAuto(audio)
    }

    fun warmUp(lang: Lang = Lang.ZH) = local.warmUp(lang)

    companion object {
        private const val TAG = "PerfASR"
    }
}
