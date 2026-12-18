package com.example.translator.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.example.translator.core.CloudConfig
import com.example.translator.core.Lang
import java.io.ByteArrayOutputStream

/**
 * 拍照翻译：用云端视觉模型（Qwen-VL）一步完成「识别图中原文 + 翻译成目标语言」。
 * 自动识别原文语言，用户只需指定目标语言。结果只显示文字，不朗读。
 */
class PhotoTranslateEngine(private val config: CloudConfig) {

    private val api = CloudApiFactory.create(config)

    data class Result(
        val sourceLang: Lang,
        val original: String,
        val translated: String,
        val model: String
    )

    /** 图片字节 → 压缩 → base64 dataUrl → VLM。 */
    suspend fun translate(jpegBytes: ByteArray, target: Lang, visionModel: String): Result {
        // 先按 2 的幂采样解码，避免大图全尺寸解码占用数百 MB 触发 OOM；再精确缩到最长边 1600。
        val bitmap = decodeSampled(jpegBytes, 1600)
            ?: throw IllegalArgumentException("无法解码图片")
        val scaled = scaleIfNeeded(bitmap, 1600)
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 80, baos)
        val dataUrl = "data:image/jpeg;base64," +
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

        val prompt = buildPrompt(target)
        val response = api.visionChat(
            auth = "Bearer ${config.apiKey}",
            request = VisionChatRequest(
                model = visionModel,
                messages = listOf(
                    VisionMessage(
                        role = "user",
                        content = listOf(
                            VisionPart(type = "text", text = prompt),
                            VisionPart(type = "image_url", imageUrl = VisionImageUrl(dataUrl))
                        )
                    )
                ),
                temperature = 0.0,
                maxTokens = 2048,
                thinking = if (config.isDeepSeek) ThinkingControl("disabled") else null
            )
        )
        val raw = response.choices.firstOrNull()?.message?.content
            ?: throw IllegalStateException("视觉模型返回为空")
        return parse(raw, target, visionModel)
    }

    private fun buildPrompt(target: Lang): String {
        val targetName = target.promptName // 中文/英文/西班牙文
        return """你是图片文字识别翻译助手。请识别图中所有文字，再把它们翻译成$targetName。
严格按下面格式输出，不要任何多余解释、客套话或markdown符号：
===SRC===原文语言：这里填 中文/英文/西班牙文 之一
原文内容（保持分行）
===DST===$targetName 译文（保持分行）"""
    }

    /** 解析 ===SRC=== / ===DST=== 标记；容错：缺标记时整段当译文。 */
    private fun parse(raw: String, target: Lang, model: String): Result {
        val srcIdx = raw.indexOf("===SRC===")
        val dstIdx = raw.indexOf("===DST===")
        if (srcIdx < 0 || dstIdx < 0 || dstIdx <= srcIdx) {
            // 容错：模型没按格式输出，整段作为译文显示
            return Result(Lang.ZH, "", raw.trim(), model)
        }
        val srcBlock = raw.substring(srcIdx + "===SRC===".length, dstIdx).trim()
        val translated = raw.substring(dstIdx + "===DST===".length).trim()

        // 第一行「原文语言：X」
        val firstLine = srcBlock.lineSequence().firstOrNull()?.trim() ?: ""
        val langLabel = firstLine.removePrefix("原文语言：").removePrefix("原文语言:").trim()
        val sourceLang = when {
            langLabel.contains("西") -> Lang.ES
            langLabel.contains("英") -> Lang.EN
            langLabel.contains("中") -> Lang.ZH
            // 标签没给中文时，按识别文本字符兜底
            else -> guessLang(srcBlock)
        }
        val original = srcBlock.lineSequence()
            .drop(1) // 去掉「原文语言：X」那行
            .joinToString("\n")
            .trim()
            .ifEmpty { srcBlock }
        return Result(sourceLang, original, translated, model)
    }

    /** 按字符构成猜测原文语言（标签缺失时的兜底）。 */
    private fun guessLang(text: String): Lang {
        var han = 0
        var latin = 0
        for (ch in text) {
            when {
                ch.code in 0x4E00..0x9FFF -> han++
                ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
                ch in "ñáéíóúü¿¡" -> latin++ // 西语特殊字符计入拉丁
            }
        }
        if (han > 0 && han >= latin) return Lang.ZH
        if (latin > 0) {
            // 拉丁字母：补西语特征识别，避免西语被误当英文。
            val hasSpanish = text.any { it in "ñáéíóúü¿¡" } ||
                Regex("(hola|gracias|buenos|días|dia|noche|qué|que|como|cómo|estás|estas|señor|por favor|buenas)", RegexOption.IGNORE_CASE)
                    .containsMatchIn(text)
            return if (hasSpanish) Lang.ES else Lang.EN
        }
        return Lang.ZH
    }

    /** 先读边界尺寸按 2 的幂采样解码，降低大图峰值内存，防止 OOM。 */
    private fun decodeSampled(bytes: ByteArray, max: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= max) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /** 最长边超过 max 时等比缩小，降低上传体积与耗时。 */
    private fun scaleIfNeeded(src: Bitmap, max: Int): Bitmap {
        val w = src.width
        val h = src.height
        val longest = maxOf(w, h)
        if (longest <= max) return src
        val ratio = max.toFloat() / longest
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }
}
