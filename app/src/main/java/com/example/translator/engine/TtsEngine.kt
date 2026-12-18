package com.example.translator.engine

import android.content.Context
import android.util.Log
import com.example.translator.audio.WavWriter
import com.example.translator.core.CloudConfig
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 统一语音输出：
 * - bytes 非空 → 由 BluetoothAudioRoute 走蓝牙 A2DP 播放（云端 TTS）
 * - file 非空 → 内置 TTS 生成的 WAV，同样走蓝牙播放
 * - spokenLocally=true → 引擎已经自己播了（保留兼容）
 */
data class SpeechAudio(
    val bytes: ByteArray?,
    val source: EngineSource,
    val spokenLocally: Boolean = false,
    val file: File? = null
)

interface TtsEngine {
    suspend fun synthesize(text: String, lang: Lang): SpeechAudio
}

/** 云端 TTS：/audio/speech 返回 mp3 字节流。 */
class CloudTtsEngine(private val config: CloudConfig) : TtsEngine {
    private val api: CloudApi = CloudApiFactory.create(config)

    // 有界 LRU：对话里「嗯/好的/对」等短语反复出现，命中即省一次云端往返。
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > 32
    }

    override suspend fun synthesize(text: String, lang: Lang): SpeechAudio {
        // key 带上服务商标记：切换 DeepSeek/硅基流动后不会命中另一家的旧音频缓存。
        val key = "${lang.code}|${config.isDeepSeek}|$text"
        synchronized(cacheLock) { cache[key] }?.let {
            return SpeechAudio(it, EngineSource.CLOUD, spokenLocally = false)
        }
        val auth = "Bearer ${config.apiKey}"
        val bytes = if (config.isDeepSeek) {
            // DeepSeek：/v1/tools/tts，返回 audio/wav（音色 stella/tide）
            api.speechDeepSeek(
                auth = auth,
                request = DeepSeekSpeechRequest(text = text, voiceId = config.ttsVoice)
            ).bytes()
        } else {
            // 硅基流动/OpenAI 兼容：/audio/speech，返回 mp3
            api.speech(
                auth = auth,
                request = SpeechRequest(
                    model = config.ttsModel,
                    input = text,
                    voice = config.ttsVoice,
                    responseFormat = "mp3"
                )
            ).bytes()
        }
        synchronized(cacheLock) { cache[key] = bytes }
        return SpeechAudio(bytes, EngineSource.CLOUD, spokenLocally = false)
    }
}

/**
 * 内置离线 TTS：sherpa-onnx Kokoro 多语言模型，一个模型同时支持中英文。
 * 不依赖手机系统 TTS 引擎——解决国产 ROM（OPPO 等）没有启用 TTS 引擎导致播报失败的问题。
 * 模型由 CI 下载到 assets/tts/，首次使用时加载，之后复用。
 */
class LocalTtsEngine(private val context: Context) : TtsEngine {
    private var tts: OfflineTts? = null

    private val modelDir = "tts"

    private fun ensureTts(): OfflineTts = synchronized(this) {
        tts ?: run {
            val t0 = System.currentTimeMillis()
            Log.d(TAG, "TTS 模型开始加载...")
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = "$modelDir/model.onnx",
                        voices = "$modelDir/voices.bin",
                        tokens = "$modelDir/tokens.txt",
                        lexicon = "$modelDir/lexicon-en.txt,$modelDir/lexicon-zh.txt"
                    ),
                    // 4 线程更贴合手机大核数量，明显加快合成；2 线程偏慢。
                    numThreads = 4
                )
            )
            OfflineTts(assetManager = context.assets, config = config).also {
                tts = it
                Log.d(TAG, "TTS 模型加载完成，耗时 ${System.currentTimeMillis() - t0}ms")
            }
        }
    }

    /** 后台预热：启动时加载模型，避免第一句话等待 109MB onnx 加载。 */
    fun warmUp() {
        try {
            ensureTts()
        } catch (t: Throwable) {
            Log.w(TAG, "TTS 预热失败：${t.message}")
        }
    }

    override suspend fun synthesize(text: String, lang: Lang): SpeechAudio = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val engine = ensureTts()
        // Kokoro 多语言模型按目标语言选说话人；中文侧用中文音色，其余用英文音色。
        val sid = when (lang) {
            Lang.ZH -> 14
            else -> 0
        }
        val audio = engine.generate(text, sid = sid, speed = 1.0f)
        Log.d(TAG, "TTS 合成「${text.take(16)}」耗时 ${System.currentTimeMillis() - t0}ms，样本数=${audio.samples.size}")
        val pcm = floatToPcm16(audio.samples)
        val wav = File.createTempFile("tts_", ".wav", context.cacheDir)
        WavWriter.writePcm(wav, pcm, audio.sampleRate)
        SpeechAudio(null, EngineSource.LOCAL, spokenLocally = false, file = wav)
    }

    companion object {
        private const val TAG = "PerfTTS"
    }

    /** Float [-1,1] → 16bit little-endian PCM。 */
    private fun floatToPcm16(samples: FloatArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            var s = (samples[i] * 32767f).toInt()
            if (s > 32767) s = 32767
            if (s < -32768) s = -32768
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    fun shutdown() {
        tts?.release()
        tts = null
    }
}

/** 云端优先，失败降级内置 TTS。 */
class FallbackTtsEngine(
    private val cloud: CloudTtsEngine,
    private val local: LocalTtsEngine,
    private val config: CloudConfig
) : TtsEngine {
    override suspend fun synthesize(text: String, lang: Lang): SpeechAudio {
        if (config.isUsable) {
            try {
                return cloud.synthesize(text, lang)
            } catch (t: Throwable) {
                // 降级到内置
            }
        }
        return local.synthesize(text, lang)
    }

    fun warmUp() = local.warmUp()
}
