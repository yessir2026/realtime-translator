package com.example.translator.audio

import kotlin.math.log10
import kotlin.math.sqrt

/** VAD 参数。帧长固定 20ms @16kHz = 320 采样。 */
data class VadConfig(
    val sampleRate: Int = 16000,
    val frameSizeSamples: Int = 320,
    val speechThresholdDb: Float = -40f,
    val silenceThresholdDb: Float = -50f,
    val speechStartFrames: Int = 3,      // 连续 3 帧超阈值→判定说话开始（约 60ms）
    val silenceEndFrames: Int = 11,      // 连续 11 帧低于阈值→判定一句话结束（约 220ms，响应更快）
    val preRollFrames: Int = 5,          // 触发前保留 5 帧，避免吞掉字头（约 100ms）
    val maxSpeechSeconds: Int = 15       // 单句最长，防止一直说话不结束
)

/** VAD 产出的事件。SpeechEnded 携带本句完整 PCM（16bit LE）。 */
sealed class VadEvent {
    data object SpeechStarted : VadEvent()
    data class SpeechEnded(val pcm: ByteArray, val durationMs: Long) : VadEvent()
}

/**
 * 基于能量的语音活动检测器（迟滞双阈值 + 状态机）。
 *
 * 想换成更准的 WebRTC VAD，只需 implements 同一接口替换 process()，
 * 输出同样的 VadEvent 即可，采集层与流水线都不用改。
 */
interface VoiceActivityDetector {
    fun process(frame: ShortArray): VadEvent?
    fun reset()
    fun setSuspended(value: Boolean)
}

class EnergyVadDetector(private val config: VadConfig) : VoiceActivityDetector {

    private enum class State { SILENCE, SPEECH }
    private var state = State.SILENCE
    private var voiceFrames = 0
    private var silentFrames = 0
    private var speechFrameCount = 0
    private var speechStartedAtMs = 0L
    private var suspended = false

    private val preRoll = ArrayDeque<ShortArray>()
    private val speechPcm = java.io.ByteArrayOutputStream()

    override fun setSuspended(value: Boolean) {
        suspended = value
        if (value) reset()
    }

    override fun reset() {
        state = State.SILENCE
        voiceFrames = 0
        silentFrames = 0
        speechFrameCount = 0
        preRoll.clear()
        speechPcm.reset()
    }

    override fun process(frame: ShortArray): VadEvent? {
        if (suspended) return null
        val frameDb = rmsDb(frame)
        return when (state) {
            State.SILENCE -> {
                preRoll.addLast(frame.copyOf())
                while (preRoll.size > config.preRollFrames) preRoll.removeFirst()
                if (frameDb >= config.speechThresholdDb) {
                    voiceFrames++
                    if (voiceFrames >= config.speechStartFrames) startSpeech(frame)
                    else null
                } else {
                    voiceFrames = 0
                    null
                }
            }
            State.SPEECH -> {
                appendPcm(frame)
                speechFrameCount++
                val tooLong = (speechFrameCount * config.frameSizeSamples * 1000L /
                    config.sampleRate) >= config.maxSpeechSeconds * 1000L
                if (frameDb <= config.silenceThresholdDb) {
                    silentFrames++
                    if (silentFrames >= config.silenceEndFrames || tooLong) endSpeech()
                    else null
                } else {
                    silentFrames = 0
                    if (tooLong) endSpeech() else null
                }
            }
        }
    }

    private fun startSpeech(frame: ShortArray): VadEvent {
        state = State.SPEECH
        speechPcm.reset()
        preRoll.forEach { appendPcm(it) }
        preRoll.clear()
        appendPcm(frame)
        speechFrameCount = 1 + config.preRollFrames
        silentFrames = 0
        voiceFrames = 0
        speechStartedAtMs = System.currentTimeMillis()
        return VadEvent.SpeechStarted
    }

    private fun endSpeech(): VadEvent {
        val duration = System.currentTimeMillis() - speechStartedAtMs
        val result = VadEvent.SpeechEnded(speechPcm.toByteArray(), duration)
        reset()
        return result
    }

    private fun appendPcm(frame: ShortArray) {
        val byteArray = ByteArray(frame.size * 2)
        for (i in frame.indices) {
            val v = frame[i].toInt()
            byteArray[i * 2] = (v and 0xFF).toByte()
            byteArray[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        speechPcm.write(byteArray)
    }

    private fun rmsDb(frame: ShortArray): Float {
        if (frame.isEmpty()) return -120f
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        val rms = sqrt(sum / frame.size)
        if (rms <= 0.0) return -120f
        return (20.0 * log10(rms / 32768.0)).toFloat()
    }
}
