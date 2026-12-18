package com.example.translator.audio

import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * 蓝牙音频路由。
 *
 * 关键点：A2DP（媒体音频）不需要 App 主动切换——只要系统当前音频输出是蓝牙耳机，
 * 用 USAGE_MEDIA / CONTENT_TYPE_SPEECH 播放就会自动走蓝牙。
 * 这里负责「检测是否连着蓝牙耳机」并提示用户，老式 SCO 耳机则主动开 SCO 通道。
 */
class BluetoothAudioRoute(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    /**
     * 是否连着 A2DP 蓝牙耳机（音乐/媒体通道）。
     * 注意：部分厂商 ROM（如 OPPO/联发科）的 getConnectedDevices 对某些 profile
     * 会抛 IllegalArgumentException("Profile not supported")，而非 SecurityException，
     * 因此这里必须捕获所有 Exception，避免界面查询状态时崩溃。
     */
    fun isA2dpConnected(): Boolean = try {
        bluetoothManager.getConnectedDevices(BluetoothProfile.A2DP).isNotEmpty()
    } catch (_: Exception) {
        false
    }

    /** 是否连着 SCO 蓝牙耳机（通话通道）。同样捕获所有异常以兼容厂商 ROM。 */
    fun isScoConnected(): Boolean = try {
        bluetoothManager.getConnectedDevices(BluetoothProfile.HEADSET).isNotEmpty()
    } catch (_: Exception) {
        false
    }

    fun anyHeadsetConnected(): Boolean = isA2dpConnected() || isScoConnected()

    /** 若只有 SCO 连接（老式耳机/车机），开启 SCO 让 TTS 走通话通道。 */
    fun ensureOutputRoute() {
        runCatching {
            if (isA2dpConnected()) return
            if (isScoConnected()) {
                audioManager.isBluetoothScoOn = true
                audioManager.startBluetoothSco()
            }
        }
    }

    /** 界面展示用；任何异常都降级为默认输出，绝不让状态查询把界面搞崩。 */
    fun routeDescription(): String = runCatching {
        when {
            isA2dpConnected() && audioManager.isBluetoothA2dpOn -> "蓝牙耳机（媒体音频）"
            isScoConnected() && audioManager.isBluetoothScoOn -> "蓝牙耳机（通话音频）"
            audioManager.isSpeakerphoneOn -> "手机扬声器"
            else -> "默认输出"
        }
    }.getOrDefault("默认输出")

    /** 播放一段音频字节（来自云端 TTS），自动走当前媒体输出（蓝牙耳机）。 */
    suspend fun playBytes(bytes: ByteArray) {
        // 硅基流动返回 mp3，DeepSeek 返回 wav。按文件头（RIFF）判断，避免扩展名误导解码器。
        val isWav = bytes.size >= 4 && bytes[0] == 'R'.toByte() && bytes[1] == 'I'.toByte() &&
            bytes[2] == 'F'.toByte() && bytes[3] == 'F'.toByte()
        val file = File.createTempFile("tts_", if (isWav) ".wav" else ".mp3", context.cacheDir)
        file.writeBytes(bytes)
        playFile(file)
    }

    /** 用 MediaPlayer 播放文件，USAGE_MEDIA 保证走 A2DP。 */
    suspend fun playFile(file: File): Unit = withContext(Dispatchers.Main) {
        ensureOutputRoute()
        val mp = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            setDataSource(file.absolutePath)
            prepare()
        }
        suspendCancellableCoroutine<Unit> { cont ->
            mp.setOnCompletionListener {
                if (cont.isActive) cont.resume(Unit)
                mp.release()
                file.delete()
            }
            mp.setOnErrorListener { _, _, _ ->
                if (cont.isActive) cont.resume(Unit)
                mp.release()
                file.delete()
                true
            }
            cont.invokeOnCancellation { runCatching { mp.stop(); mp.release(); file.delete() } }
            mp.start()
        }
    }
}
