package com.example.translator.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 免按键流式采集：AudioRecord 持续读麦克风 → VAD 判定一句话 → 输出 WAV 文件。
 *
 * 回声消除（AEC）：
 *  - 采集源用 VOICE_COMMUNICATION，这是 Android AcousticEchoCanceler 正常工作的前提。
 *  - 但蓝牙 A2DP 播放的是数字流，AEC 拿不到「自己耳机里那句译文」作为参考，
 *    单靠 AEC 无法消除耳机漏进麦克风的回声。因此再加一层 gate：
 *    本端正在 TTS 播报时 setGated(true)，VAD 直接丢弃这一段音频，杜绝自激。
 *  - 换句话说：AEC 负责声学回声，gate 负责「自己播放的译文被自己录回去」。
 *
 * 线程：start() 在 IO 线程阻塞读取，回调 onSegment 切回调用方 scope。
 */
class StreamAudioCapture(
    private val context: Context,
    private val config: VadConfig = VadConfig(),
    private val onSpeechStart: () -> Unit = {},
    private val onSegment: (File, Float) -> Unit
) {
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var vad: VoiceActivityDetector = EnergyVadDetector(config)
    private var running = false
    private var gated = false

    val isRunning: Boolean get() = running

    /** 播报译文期间置 true，VAD 暂停并清空缓冲，避免把自己的译文录进去。 */
    fun setGated(value: Boolean) {
        gated = value
        vad.setSuspended(value)
    }

    suspend fun start() = withContext(Dispatchers.IO) {
        if (running) return@withContext
        val minBuf = AudioRecord.getMinBufferSize(
            config.sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, config.frameSizeSamples * 4)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            config.sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord 初始化失败：麦克风被占用或权限不足")
        }

        // 挂 AEC 到同一 audio session
        if (AcousticEchoCanceler.isAvailable()) {
            aec = AcousticEchoCanceler.create(record.audioSessionId)?.apply { isEnabled = true }
        }
        vad.reset()
        record.startRecording()
        audioRecord = record
        running = true

        val frame = ShortArray(config.frameSizeSamples)
        try {
            while (running) {
                val read = record.read(frame, 0, frame.size)
                if (read <= 0) continue
                when (val event = vad.process(frame.copyOf(read))) {
                    VadEvent.SpeechStarted -> onSpeechStart()
                    is VadEvent.SpeechEnded -> {
                        val file = File(context.cacheDir, "vad_${System.currentTimeMillis()}.wav")
                        WavWriter.writePcm(file, event.pcm, config.sampleRate)
                        onSegment(file, event.durationMs / 1000f)
                    }
                    null -> Unit
                }
            }
        } finally {
            record.stop()
            record.release()
            aec?.release()
            aec = null
            audioRecord = null
            running = false
        }
    }

    fun stop() {
        running = false
    }
}
