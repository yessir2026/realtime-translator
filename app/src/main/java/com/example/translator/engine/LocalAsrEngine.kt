package com.example.translator.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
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
 * 本地离线语音识别：Vosk 中文小模型，识别 16kHz/16bit/mono WAV 文件。
 * 模型首次从 assets 解压到 filesDir，之后复用；解压回调在主线程，其余在 IO 线程。
 */
class LocalAsrEngine(private val context: Context) : AsrEngine {

    companion object {
        @Volatile
        private var cachedModel: Model? = null
        private const val ASSET_MODEL = "vosk-model-small-cn-0.22"
        private const val UNPACK_DIR = "vosk-model-cn"
    }

    override suspend fun transcribe(audio: File, lang: Lang): AsrResult = withContext(Dispatchers.IO) {
        val model = getModel()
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
            AsrResult(text.trim(), EngineSource.LOCAL)
        } finally {
            rec.close()
        }
    }

    private suspend fun getModel(): Model = withContext(Dispatchers.IO) {
        cachedModel?.let { return@withContext it }
        val modelDir = File(context.filesDir, UNPACK_DIR)
        if (!modelDir.exists() || !File(modelDir, "conf").exists()) {
            unpackModel()
        }
        val m = try {
            Model(modelDir.absolutePath)
        } catch (t: Throwable) {
            throw IllegalStateException("加载离线语音模型失败：${t.message ?: "未知错误"}")
        }
        cachedModel = m
        m
    }

    private suspend fun unpackModel() = suspendCancellableCoroutine<Unit> { cont ->
        Handler(Looper.getMainLooper()).post {
            try {
                StorageService.unpack(
                    context, ASSET_MODEL, UNPACK_DIR,
                    { if (cont.isActive) cont.resume(Unit) },
                    { ex ->
                        if (cont.isActive) cont.resumeWithException(
                            IllegalStateException("解压离线语音模型失败：${ex.message ?: "未知错误"}")
                        )
                    }
                )
            } catch (t: Throwable) {
                if (cont.isActive) cont.resumeWithException(t)
            }
        }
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
}
