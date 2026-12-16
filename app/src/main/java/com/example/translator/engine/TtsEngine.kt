package com.example.translator.engine

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.translator.core.CloudConfig
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 统一语音输出：
 * - bytes 非空 → 由 AudioPlayer 走蓝牙 A2DP 播放（云端 TTS）
 * - spokenLocally=true → 系统 TTS 已经直接播了（本地兜底）
 */
data class SpeechAudio(
    val bytes: ByteArray?,
    val source: EngineSource,
    val spokenLocally: Boolean = false
)

interface TtsEngine {
    suspend fun synthesize(text: String, lang: Lang): SpeechAudio
}

/** 云端 TTS：/audio/speech 返回 mp3 字节流。 */
class CloudTtsEngine(private val config: CloudConfig) : TtsEngine {
    private val api: CloudApi = CloudApiFactory.create(config)

    override suspend fun synthesize(text: String, lang: Lang): SpeechAudio {
        val body = api.speech(
            auth = "Bearer ${config.apiKey}",
            request = SpeechRequest(
                model = config.ttsModel,
                input = text,
                voice = config.ttsVoice,
                responseFormat = "mp3"
            )
        )
        return SpeechAudio(body.bytes(), EngineSource.CLOUD, spokenLocally = false)
    }
}

/** 本地 TTS：Android 系统引擎，天然走当前音频输出（蓝牙耳机连上就是它）。 */
class LocalTtsEngine(private val context: Context) : TtsEngine {
    private var tts: TextToSpeech? = null
    private var initOk: Boolean? = null
    private val initWaiters = mutableListOf<(Boolean) -> Unit>()

    private fun ensureEngine(): TextToSpeech {
        if (tts == null) {
            initOk = null
            tts = TextToSpeech(context) { status ->
                val ok = status == TextToSpeech.SUCCESS
                initOk = ok
                initWaiters.toList().forEach { it(ok) }
                initWaiters.clear()
            }
        }
        return tts!!
    }

    private suspend fun awaitInit(): Boolean = suspendCancellableCoroutine { cont ->
        initOk?.let { cont.resume(it); return@suspendCancellableCoroutine }
        initWaiters.add { ok -> if (cont.isActive) cont.resume(ok) }
    }

    override suspend fun synthesize(text: String, lang: Lang): SpeechAudio {
        val engine = ensureEngine()
        if (!awaitInit()) throw IllegalStateException("系统 TTS 初始化失败")

        val locale = when (lang) {
            Lang.ZH -> Locale.SIMPLIFIED_CHINESE
            Lang.EN -> Locale.US
            Lang.JA -> Locale.JAPAN
            Lang.KO -> Locale.KOREA
            Lang.FR -> Locale.FRANCE
            Lang.DE -> Locale.GERMANY
            Lang.ES -> Locale.forLanguageTag("es")
        }
        if (engine.isLanguageAvailable(locale) < TextToSpeech.LANG_AVAILABLE) {
            throw IllegalStateException("系统不支持该语言 TTS: $lang")
        }
        engine.setLanguage(locale)

        return suspendCancellableCoroutine { cont ->
            val utteranceId = "utt${System.currentTimeMillis()}"
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    if (cont.isActive && id == utteranceId) {
                        cont.resume(SpeechAudio(null, EngineSource.LOCAL, true))
                    }
                }
                override fun onError(id: String?) {
                    if (cont.isActive && id == utteranceId) {
                        cont.resumeWithException(IllegalStateException("本地 TTS 播放失败"))
                    }
                }
            })
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            cont.invokeOnCancellation { runCatching { engine.stop() } }
        }
    }

    fun shutdown() {
        tts?.shutdown()
        tts = null
        initOk = null
    }
}

/** 云端优先，失败降级系统 TTS。 */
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
                // 降级到本地
            }
        }
        return local.synthesize(text, lang)
    }
}
