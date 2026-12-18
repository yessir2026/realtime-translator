package com.example.translator.engine

import com.example.translator.core.CloudConfig
import com.example.translator.core.EngineSource
import com.example.translator.core.Lang
import com.google.android.gms.tasks.Task
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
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

    // 有界 LRU：同句复述/固定短语命中即省一次云端往返；整句原文作 key，不同语境不会串译。
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 32
    }

    override suspend fun translate(text: String, from: Lang, to: Lang): TranslationResult {
        val key = "${from.code}>${to.code}|$text"
        synchronized(cacheLock) { cache[key] }?.let { return TranslationResult(it, EngineSource.CLOUD) }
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
                ),
                thinking = if (config.isDeepSeek) ThinkingControl("disabled") else null
            )
        )
        val out = res.choices.firstOrNull()?.message?.content?.trim()
            ?: throw IllegalStateException("云端翻译返回为空")
        synchronized(cacheLock) { cache[key] = out }
        return TranslationResult(out, EngineSource.CLOUD)
    }
}

/**
 * 本地翻译：ML Kit。
 * 关键性能点：Translator 实例与模型就绪状态都缓存复用——
 * 旧实现每句话都 getClient + downloadModelIfNeeded + close，每句都有 Binder 往返，
 * 是「翻译慢」的主要来源。现在首次 prepare 后，后续句子直接复用同一个 translator。
 */
class LocalTranslationEngine : TranslationEngine {
    private data class Key(val from: String, val to: String)
    private val translators = HashMap<Key, Translator>()
    private val readyTasks = HashMap<Key, Task<*>>()

    @Synchronized
    private fun prepare(from: Lang, to: Lang): Pair<Translator, Task<*>> {
        val key = Key(from.mlKitCode, to.mlKitCode)
        val translator = translators.getOrPut(key) {
            Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(from.mlKitCode)
                    .setTargetLanguage(to.mlKitCode)
                    .build()
            )
        }
        // downloadModelIfNeeded 每次返回的是同一个已完成任务，回调立即触发，无额外开销。
        val task = readyTasks.getOrPut(key) { translator.downloadModelIfNeeded() }
        return translator to task
    }

    private fun invalidate(from: Lang, to: Lang) {
        synchronized(this) { readyTasks.remove(Key(from.mlKitCode, to.mlKitCode)) }
    }

    /** 后台预热：启动时把模型下载/初始化完成，第一句话无需等待。 */
    fun warmUp(from: Lang, to: Lang) {
        if (from == to) return
        try {
            prepare(from, to).second.addOnFailureListener { invalidate(from, to) }
        } catch (_: Throwable) {
            // 预热失败不影响后续真实调用重试
        }
    }

    override suspend fun translate(text: String, from: Lang, to: Lang): TranslationResult =
        suspendCancellableCoroutine { cont ->
            if (from == to) {
                cont.resume(TranslationResult(text, EngineSource.LOCAL))
                return@suspendCancellableCoroutine
            }
            val (translator, ready) = try {
                prepare(from, to)
            } catch (t: Throwable) {
                cont.resumeWithException(t)
                return@suspendCancellableCoroutine
            }
            ready.addOnSuccessListener {
                translator.translate(text)
                    .addOnSuccessListener { out ->
                        if (cont.isActive) cont.resume(TranslationResult(out.trim(), EngineSource.LOCAL))
                    }
                    .addOnFailureListener { e ->
                        if (cont.isActive) cont.resumeWithException(e)
                    }
            }.addOnFailureListener { e ->
                invalidate(from, to)
                if (cont.isActive) cont.resumeWithException(e)
            }
            // translator 是缓存实例，取消时不 close，留给后续句子复用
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

    fun warmUp(from: Lang, to: Lang) = local.warmUp(from, to)
}
