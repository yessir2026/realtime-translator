package com.example.translator.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.translator.core.CloudConfig
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import kotlinx.coroutines.Dispatchers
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
 * 双语对话时 A 端(中文)加载中文模型，B 端(英文)加载英文模型，互不干扰。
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
            val text = parseText(rec.finalResult).ifBlank { parseText(rec.result) }
            Log.d(TAG, "ASR 识别「${text.take(16)}」耗时 ${System.currentTimeMillis() - t0}ms")
            AsrResult(text.trim(), EngineSource.LOCAL)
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

    private fun parseText(json: String): String = try {
        JSONObject(json).optString("text", "")
    } catch (_: Exception) {
        ""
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

    fun warmUp(lang: Lang) = local.warmUp(lang)
}
