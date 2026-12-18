package com.example.translator.core

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import java.util.Locale

/**
 * 界面语言（per-app locale）工具。
 * 在 Activity.attachBaseContext 里用 wrap() 包一层，让 resources 按用户所选语言加载 strings.xml。
 * 只提供 zh / en / es 三套，其余系统语言回退到中文（见 SettingsStore.getUiLang）。
 */
object LocaleHelper {

    fun localeFor(code: String): Locale = when (code) {
        "en" -> Locale.ENGLISH
        "es" -> Locale("es", "ES")
        else -> Locale.SIMPLIFIED_CHINESE
    }

    /** 用用户所选界面语言包装 Context；在 attachBaseContext 中调用。 */
    fun wrap(context: Context): Context {
        val code = SettingsStore.getUiLang(context)
        val locale = localeFor(code)
        Locale.setDefault(locale)

        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.createConfigurationContext(config)
        } else {
            @Suppress("DEPRECATION")
            context.resources.updateConfiguration(config, context.resources.displayMetrics)
            context
        }
    }
}
