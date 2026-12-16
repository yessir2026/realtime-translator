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
