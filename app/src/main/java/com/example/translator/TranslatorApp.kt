package com.example.translator

import android.app.Application
import android.content.Context

class TranslatorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        appContext = applicationContext
    }

    companion object {
        lateinit var appContext: Context private set
    }
}
