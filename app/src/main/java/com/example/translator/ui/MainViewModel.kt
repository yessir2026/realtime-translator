package com.example.translator.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.example.translator.core.AppSettings
import com.example.translator.core.SettingsStore
import com.example.translator.pipeline.TranslationPipeline

class MainViewModel(application: Application) : AndroidViewModel(application) {
    // 云端配置从本地持久化读取（设置页可改），不再写死在 AppSettings.cloud。
    private val cloudConfig = SettingsStore.load(application)

    private val pipeline = TranslationPipeline(
        context = application,
        cloudConfig = cloudConfig,
        roomConfig = AppSettings.room,
        vadConfig = AppSettings.vad
    )

    val state = pipeline.state
    val history = pipeline.history
    val mode = pipeline.mode

    /** 当前云端配置，供设置页回显。 */
    fun currentCloudConfig() = cloudConfig

    init {
        pipeline.connect()
    }

    fun setMode(next: TranslationPipeline.Mode) = pipeline.setMode(next)

    fun startListening() = pipeline.startListening()

    fun stopListening() = pipeline.stopListening()

    fun startAuto() = pipeline.startAuto()

    fun stopAuto() = pipeline.stopAuto()

    fun routeDescription(): String = pipeline.routeDescription()

    override fun onCleared() {
        pipeline.release()
        super.onCleared()
    }
}
