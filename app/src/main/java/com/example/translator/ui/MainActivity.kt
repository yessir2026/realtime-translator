package com.example.translator.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.translator.core.LocaleHelper
import com.example.translator.core.SettingsStore

class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* 结果由 ViewModel 侧按需读取；这里只在首次进入时申请 */ }

    // 界面语言在 attachBaseContext 阶段应用，保证 resources 按所选语言加载。
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())

        setContent {
            MaterialTheme {
                // targetSdk 35 强制边到边，内容会绘制到状态栏下方；统一加顶部留白，
                // 避免标题/按钮与状态栏图标重叠。三语界面共用这一处，无需各页面单独处理。
                Surface(modifier = Modifier.statusBarsPadding()) {
                    var showSettings by remember { mutableStateOf(false) }
                    var showPhoto by remember { mutableStateOf(false) }
                    // 配置版本号：保存后 +1，作为 ViewModel 的 key 触发重建。
                    // 关键：recreate() 不会重建 ViewModel（它活在 ViewModelStore，配置变更会保留），
                    // 导致 pipeline 一直用构造时读到的旧配置（如英文），必须换 key 才能强制重建。
                    var configEpoch by remember { mutableIntStateOf(0) }
                    val config = remember(configEpoch) { SettingsStore.load(this@MainActivity) }
                    val currentUiLang = remember(configEpoch) { SettingsStore.getUiLang(this@MainActivity) }
                    val initialDevMode = remember(configEpoch) { SettingsStore.isDevMode(this@MainActivity) }
                    // key 绑定版本号：版本变化时旧 VM 被清除(onCleared 释放 pipeline)，新建 VM 读新配置。
                    val vm: MainViewModel = viewModel(key = "main_$configEpoch")
                    when {
                        showSettings -> SettingsScreen(
                            initial = config,
                            currentUiLang = currentUiLang,
                            initialDevMode = initialDevMode,
                            onSave = { newConfig, newUiLang, newDevMode ->
                                val uiLangChanged = newUiLang != currentUiLang
                                SettingsStore.save(this@MainActivity, newConfig)
                                SettingsStore.saveUiLang(this@MainActivity, newUiLang)
                                SettingsStore.saveDevMode(this@MainActivity, newDevMode)
                                if (uiLangChanged) {
                                    // 界面语言需在 attachBaseContext 阶段重新应用，必须重建 Activity。
                                    recreate()
                                } else {
                                    configEpoch++   // 换 key → 重建 VM 与 pipeline，新配置立即生效
                                    showSettings = false
                                }
                            },
                            onBack = { showSettings = false }
                        )
                        showPhoto -> PhotoTranslateScreen(
                            config = config,
                            onBack = { showPhoto = false }
                        )
                        else -> MainScreen(
                            vm = vm,
                            onOpenSettings = { showSettings = true },
                            onOpenPhoto = { showPhoto = true }
                        )
                    }
                }
            }
        }
    }
}
