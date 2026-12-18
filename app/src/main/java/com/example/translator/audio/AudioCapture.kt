package com.example.translator.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 按键说话采集：AudioRecord 16bit LE PCM → 标准 WAV 文件交给 ASR。
 *
 * 原先走 MediaRecorder/MPEG-4 产出 m4a，硅基流动能用，但 DeepSeek ASR 只接受
 * 16-bit PCM WAV 或 Ogg Opus（见官方 /v1/tools/asr 文档），m4a 会返回 400。
 * 改为 WAV 后两家服务商都能用。VOICE_COMMUNICATION 源保留回声消除。
 */
class AudioCapture(private val context: Context) {
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private var outputFile: File? = null
    private var startedAt: Long = 0L
    @Volatile private var running = false

    private val sampleRate = 16000

    val isRecording: Boolean get() = audioRecord != null

    fun start(): File {
        stop()
        val file = File(context.cacheDir, "seg_${System.currentTimeMillis()}.wav")
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBuf > 0) { "AudioRecord 缓冲区初始化失败" }
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )
        check(rec.state == AudioRecord.STATE_INITIALIZED) {
            "AudioRecord 初始化失败：麦克风被占用或权限不足"
        }
        val pcm = ByteArrayOutputStream()
        val buffer = ShortArray(minBuf / 2)
        rec.startRecording()
        running = true
        val thread = Thread {
            try {
                while (running) {
                    val n = rec.read(buffer, 0, buffer.size)
                    if (n > 0) {
                        val bytes = ByteArray(n * 2)
                        for (i in 0 until n) {
                            val s = buffer[i].toInt()
                            bytes[i * 2] = (s and 0xFF).toByte()
                            bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                        }
                        synchronized(pcm) { pcm.write(bytes, 0, bytes.size) }
                    }
                }
            } finally {
                try { rec.stop() } catch (_: RuntimeException) {}
                rec.release()
                val data = synchronized(pcm) { pcm.toByteArray() }
                WavWriter.writePcm(file, data, sampleRate)
            }
        }
        thread.start()
        audioRecord = rec
        captureThread = thread
        outputFile = file
        startedAt = System.currentTimeMillis()
        return file
    }

    /** 返回本段录音文件与时长（秒）。等待录音线程把 WAV 写完再返回。 */
    fun stop(): Pair<File, Float>? {
        audioRecord ?: return null
        val file = outputFile ?: return null
        val elapsedMs = System.currentTimeMillis() - startedAt
        running = false
        try { captureThread?.join(2000) } catch (_: InterruptedException) {}
        captureThread = null
        audioRecord = null
        outputFile = null
        return file to (elapsedMs / 1000f)
    }

    fun discard() {
        stop()?.first?.delete()
    }
}
