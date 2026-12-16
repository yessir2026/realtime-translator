package com.example.translator.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/**
 * 麦克风采集：按「按键说话」录一段，生成 m4a 文件交给 ASR。
 * 对话式实时流式采集应改成 AudioRecord + VAD；这里用最简可用的按键说话模型，
 * 先把整条链路打通，再替换采集方式不影响其余模块。
 */
class AudioCapture(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startedAt: Long = 0L

    val isRecording: Boolean get() = recorder != null

    fun start(): File {
        stop()
        val file = File(context.cacheDir, "seg_${System.currentTimeMillis()}.m4a")
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        rec.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(16000)
            setAudioChannels(1)
            setAudioEncodingBitRate(64000)
            setOutputFile(file.absolutePath)
            prepare()
            start()
        }
        recorder = rec
        outputFile = file
        startedAt = System.currentTimeMillis()
        return file
    }

    /** 返回本段录音文件与时长（秒）。 */
    fun stop(): Pair<File, Float>? {
        val rec = recorder ?: return null
        val file = outputFile ?: return null
        val elapsedMs = System.currentTimeMillis() - startedAt
        try {
            rec.stop()
        } catch (_: RuntimeException) {
        } finally {
            rec.release()
            recorder = null
        }
        outputFile = null
        return file to (elapsedMs / 1000f)
    }

    fun discard() {
        stop()?.first?.delete()
    }
}
