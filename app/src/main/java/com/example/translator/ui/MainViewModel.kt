package com.example.translator.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.example.translator.core.AppSettings
import com.example.translator.pipeline.TranslationPipeline

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val pipeline = TranslationPipeline(
        context = application,
        cloudConfig = AppSettings.cloud,
        roomConfig = AppSettings.room,
        vadConfig = AppSettings.vad
    )

    val state = pipeline.state
    val history = pipeline.history
    val mode = pipeline.mode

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
