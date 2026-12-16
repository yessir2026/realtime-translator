package com.example.translator.engine

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.example.translator.core.Lang

/**
 * 无 API Key 时的本地语音识别：直接监听实时麦克风（SpeechRecognizer 只能听实时流，
 * 无法识别已录好的文件）。所有 SpeechRecognizer 操作都在主线程执行。
 *
 * - start()：开始一次识别；continuous=true 时，说完一句会自动重启，实现免按键连续对话。
 * - stop()：停止，continuous 循环也会终止。
 * - pauseForPlayback()/resumeAfterPlayback()：播报译文期间暂停拾音，防止自激。
 */
class SystemVoiceAsr(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var onText: ((String) -> Unit)? = null
    private var onError: ((String) -> Unit)? = null
    private var lang: Lang = Lang.ZH
    private var continuous = false
    private var wantListening = false      // 是否处于"应该监听"状态
    private var paused = false             // 播报期间临时暂停
    private var destroyed = false

    fun start(lang: Lang, continuous: Boolean, onText: (String) -> Unit, onError: (String) -> Unit) {
        mainHandler.post {
            this.lang = lang
            this.continuous = continuous
            this.onText = onText
            this.onError = onError
            this.wantListening = true
            this.paused = false
            startOnce()
        }
    }

    /** 停止监听（含 continuous 循环）。 */
    fun stop() {
        mainHandler.post {
            wantListening = false
            runCatching { recognizer?.stopListening() }
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
    }

    /** PTT 松开：结束本句，让识别器把已说的话通过 onResults 回调出来。 */
    fun finishCurrent() {
        mainHandler.post {
            wantListening = false
            runCatching { recognizer?.stopListening() }
        }
    }

    /** 播报译文期间暂停拾音。 */
    fun pauseForPlayback() {
        mainHandler.post {
            paused = true
            runCatching { recognizer?.stopListening() }
        }
    }

    /** 播报结束后，若仍处于监听状态则重新开始。 */
    fun resumeAfterPlayback() {
        mainHandler.post {
            paused = false
            if (wantListening) startOnce()
        }
    }

    fun release() {
        destroyed = true
        stop()
    }

    private fun startOnce() {
        if (destroyed || !wantListening || paused) return
        // 先释放上一次实例，避免重复会话
        runCatching { recognizer?.destroy() }
        recognizer = null

        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError?.invoke("此手机没有可用的系统语音识别服务（需系统语音引擎）")
            wantListening = false
            return
        }

        val rec = try {
            SpeechRecognizer.createSpeechRecognizer(context)
        } catch (t: Throwable) {
            onError?.invoke("无法创建语音识别器：${t.message ?: "未知错误"}")
            wantListening = false
            return
        }
        recognizer = rec
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                if (text.isNotEmpty()) {
                    // 连续模式下先暂停拾音，等调用方播报完再 resume 重启，避免录到自己的译文
                    if (continuous && wantListening) paused = true
                    onText?.invoke(text)
                }
                if (continuous && wantListening && !paused) {
                    startOnce()
                }
            }

            override fun onError(error: Int) {
                val msg = errorText(error)
                // NO_MATCH / TIMEOUT 属常见空听，连续模式下静默重启；PTT 模式下报告
                if (continuous && wantListening && !paused &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) {
                    startOnce()
                } else {
                    if (error != SpeechRecognizer.ERROR_RECOGNIZER_BUSY &&
                        error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        onError?.invoke(msg)
                    }
                    if (continuous && wantListening && !paused) startOnce()
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.code)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang.code)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try {
            rec.startListening(intent)
        } catch (t: Throwable) {
            onError?.invoke("启动语音识别失败：${t.message ?: "未知错误"}")
        }
    }

    private fun errorText(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "音频错误"
        SpeechRecognizer.ERROR_CLIENT -> "客户端错误"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "缺少麦克风权限"
        SpeechRecognizer.ERROR_NETWORK -> "网络错误（系统语音识别需联网）"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "网络超时"
        SpeechRecognizer.ERROR_NO_MATCH -> "没听清，请再说一次"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "识别服务忙"
        SpeechRecognizer.ERROR_SERVER -> "语音服务错误"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "未检测到语音"
        else -> "语音识别错误($error)"
    }
}
