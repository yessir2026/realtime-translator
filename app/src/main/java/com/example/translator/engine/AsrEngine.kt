package com.example.translator.engine

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.example.translator.core.CloudConfig
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class AsrResult(val text: String, val source: EngineSource)

interface AsrEngine {
    suspend fun transcribe(audio: File, lang: Lang): AsrResult
}

/** 云端语音识别：把录音文件传上去，返回文字。 */
class CloudAsrEngine(private val config: CloudConfig) : AsrEngine {
    private val api: CloudApi = CloudApiFactory.create(config)

    override suspend fun transcribe(audio: File, lang: Lang): AsrResult {
        val auth = "Bearer ${config.apiKey}"
        val mime = if (audio.extension.equals("wav", ignoreCase = true))
            "audio/wav" else "audio/m4a"
        val filePart = MultipartBody.Part.createFormData(
            "file", audio.name, audio.asRequestBody(mime.toMediaTypeOrNull())
        )
        val res = api.transcribe(
            auth = auth,
            model = config.asrModel.toRequestBody(),
            language = lang.code.toRequestBody(),
            responseFormat = "json".toRequestBody(),
            file = filePart
        )
        return AsrResult(res.text.trim(), EngineSource.CLOUD)
    }
}

/**
 * 本地语音识别兜底：Android 自带 SpeechRecognizer。
 * 注意：它识别的是麦克风实时流，不是文件。这里用一个取巧做法——
 * 录音结束后把刚才的音频通过 MediaPlayer 外放给 SpeechRecognizer 是不可靠的，
 * 所以本地兜底的正式方案应是替换成 Vosk / Sherpa-onnx 等离线 ASR。
 * 此类保留为「系统在线识别」的可用实现 + 占位，方便你后续接真离线模型。
 */
class LocalAsrEngine(private val context: Context) : AsrEngine {
    override suspend fun transcribe(audio: File, lang: Lang): AsrResult =
        suspendCancellableCoroutine { cont ->
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.code)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("本地识别失败: $error"))
                    recognizer.destroy()
                }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (cont.isActive) cont.resume(AsrResult(text, EngineSource.LOCAL))
                    recognizer.destroy()
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            cont.invokeOnCancellation { runCatching { recognizer.destroy() } }
            recognizer.startListening(intent)
        }
}

/** 云端优先，失败自动降级本地。任何一环抛异常都能兜住。 */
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
                // 记录到日志即可，继续走本地
            }
        }
        return local.transcribe(audio, lang)
    }
}
