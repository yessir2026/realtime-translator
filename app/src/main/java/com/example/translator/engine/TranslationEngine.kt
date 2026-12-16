package com.example.translator.engine

import com.example.translator.core.CloudConfig
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class TranslationResult(val text: String, val source: EngineSource)

interface TranslationEngine {
    suspend fun translate(text: String, from: Lang, to: Lang): TranslationResult
}

/** 云端翻译：用 chat/completions 做严格翻译，提示词约束「只输出译文」。 */
class CloudTranslationEngine(private val config: CloudConfig) : TranslationEngine {
    private val api: CloudApi = CloudApiFactory.create(config)

    override suspend fun translate(text: String, from: Lang, to: Lang): TranslationResult {
        val prompt = """
            你是一个专业同声传译引擎。把下面的${from.promptName}翻译成自然、口语化的${to.promptName}。
            要求：只输出译文本身，不要任何解释、引号、前缀或注释；保留语气与数字。
            原文：$text
        """.trimIndent()
        val res = api.chat(
            auth = "Bearer ${config.apiKey}",
            request = ChatRequest(
                model = config.chatModel,
                messages = listOf(
                    ChatMessage("system", "You are a translation engine. Output only the translation."),
                    ChatMessage("user", prompt)
                )
            )
        )
        val out = res.choices.firstOrNull()?.message?.content?.trim()
            ?: throw IllegalStateException("云端翻译返回为空")
        return TranslationResult(out, EngineSource.CLOUD)
    }
}

/** 本地翻译：ML Kit，首次使用需下载模型，之后离线可用。 */
class LocalTranslationEngine : TranslationEngine {
    override suspend fun translate(text: String, from: Lang, to: Lang): TranslationResult =
        suspendCancellableCoroutine { cont ->
            if (from == to) {
                cont.resume(TranslationResult(text, EngineSource.LOCAL)); return@suspendCancellableCoroutine
            }
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(from.mlKitCode)
                .setTargetLanguage(to.mlKitCode)
                .build()
            val translator = Translation.getClient(options)
            translator.downloadModelIfNeeded()
                .addOnSuccessListener {
                    translator.translate(text)
                        .addOnSuccessListener { out ->
                            cont.resume(TranslationResult(out.trim(), EngineSource.LOCAL))
                            translator.close()
                        }
                        .addOnFailureListener { e ->
                            if (cont.isActive) cont.resumeWithException(e)
                            translator.close()
                        }
                }
                .addOnFailureListener { e ->
                    if (cont.isActive) cont.resumeWithException(e)
                    translator.close()
                }
            cont.invokeOnCancellation { runCatching { translator.close() } }
        }
}

/** 云端优先，失败（含无网络、无 Key）自动降级本地 ML Kit。 */
class FallbackTranslationEngine(
    private val cloud: CloudTranslationEngine,
    private val local: LocalTranslationEngine,
    private val config: CloudConfig
) : TranslationEngine {
    override suspend fun translate(text: String, from: Lang, to: Lang): TranslationResult {
        if (config.isUsable) {
            try {
                return cloud.translate(text, from, to)
            } catch (t: Throwable) {
                // 降级到本地
            }
        }
        return local.translate(text, from, to)
    }
}
