package com.example.translator.engine

import com.example.translator.core.CloudConfig
import com.squareup.moshi.Json
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import com.squareup.moshi.Moshi
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Streaming

/** OpenAI 兼容协议的精简接口。只声明本项目用到的三个端点。 */
interface CloudApi {

    @Multipart
    @POST("audio/transcriptions")
    suspend fun transcribe(
        @Header("Authorization") auth: String,
        @Part("model") model: okhttp3.RequestBody,
        @Part("language") language: okhttp3.RequestBody?,
        @Part("response_format") responseFormat: okhttp3.RequestBody,
        @Part file: MultipartBody.Part
    ): AsrResponse

    /**
     * DeepSeek 语音识别：/v1/tools/asr，只收 file 字段，无 model/language 参数，
     * 自动识别语种（含西语）。返回 {text, ...}，自动判定语言靠识别文本本身。
     */
    @Multipart
    @POST("v1/tools/asr")
    suspend fun transcribeDeepSeek(
        @Header("Authorization") auth: String,
        @Part file: MultipartBody.Part
    ): DeepSeekAsrResponse

    /** DeepSeek TTS：/v1/tools/tts，JSON {text, voice_id, format}，返回 wav 字节流。 */
    @POST("v1/tools/tts")
    suspend fun speechDeepSeek(
        @Header("Authorization") auth: String,
        @Body request: DeepSeekSpeechRequest
    ): ResponseBody

    @POST("chat/completions")
    suspend fun chat(
        @Header("Authorization") auth: String,
        @Body request: ChatRequest
    ): ChatResponse

    /** 拍照翻译：多模态消息（图片 base64 + 指令），走视觉模型。 */
    @POST("chat/completions")
    suspend fun visionChat(
        @Header("Authorization") auth: String,
        @Body request: VisionChatRequest
    ): ChatResponse

    @Streaming
    @POST("audio/speech")
    suspend fun speech(
        @Header("Authorization") auth: String,
        @Body request: SpeechRequest
    ): ResponseBody
}

/** 共享工厂：统一 baseUrl 与 Moshi 配置，避免三处重复建设。 */
object CloudApiFactory {
    // 全局共享 OkHttpClient：识别/翻译/TTS/拍照四个引擎复用同一连接池与 TLS 会话，
    // 省去每条请求重复握手（语音链路是三次云端串行往返，握手开销占比可观）。
    // 视觉模型处理大图较慢，读超时放宽到 90 秒（默认 10 秒会误判为失败）。
    private val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    fun create(config: CloudConfig): CloudApi {
        val moshi = Moshi.Builder()
            .add(KotlinJsonAdapterFactory())
            .build()
        val base = config.baseUrl.let { if (it.endsWith("/")) it else "$it/" }
        return Retrofit.Builder()
            .baseUrl(base)
            .client(sharedClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(CloudApi::class.java)
    }
}

/**
 * 云端识别结果。
 * - text: 识别文本（所有兼容接口都有）
 * - language: Qwen3-ASR 会额外返回英文全称（Chinese/English/Spanish...），
 *   旧接口 SenseVoice 没有该字段，Moshi 用默认值 "" 兜底。
 */
data class AsrResponse(val text: String, val language: String = "")

/** DeepSeek ASR 响应：只有 text 有用，request_id / duration_ms 由 Moshi 忽略。 */
data class DeepSeekAsrResponse(val text: String)

/** DeepSeek TTS 请求：voice_id 为 stella（女）或 tide（男），format 为 wav/pcm。 */
data class DeepSeekSpeechRequest(
    val text: String,
    @Json(name = "voice_id") val voiceId: String = "stella",
    val format: String = "wav"
)

/** DeepSeek 默认开思考模式（effort=high），翻译场景必须显式关闭，否则又慢又贵。 */
data class ThinkingControl(val type: String = "disabled")

data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Double = 0.2,
    @Json(name = "max_tokens") val maxTokens: Int = 512,
    // null 时 Moshi 不序列化该字段，硅基流动等兼容服务不受影响
    val thinking: ThinkingControl? = null
)

data class ChatMessage(val role: String, val content: String)

/** 多模态 chat 请求（Qwen-VL 视觉模型）。content 为部件数组：text + image_url。 */
data class VisionChatRequest(
    val model: String,
    val messages: List<VisionMessage>,
    val temperature: Double = 0.0,
    @Json(name = "max_tokens") val maxTokens: Int = 1024,
    val thinking: ThinkingControl? = null
)

data class VisionMessage(val role: String, val content: List<VisionPart>)

data class VisionPart(
    val type: String,
    val text: String? = null,
    @Json(name = "image_url") val imageUrl: VisionImageUrl? = null
)

data class VisionImageUrl(val url: String)

data class ChatResponse(val choices: List<ChatChoice>)

data class ChatChoice(val message: ChatMessage)

data class SpeechRequest(
    val model: String,
    val input: String,
    val voice: String,
    @Json(name = "response_format") val responseFormat: String = "mp3"
)
