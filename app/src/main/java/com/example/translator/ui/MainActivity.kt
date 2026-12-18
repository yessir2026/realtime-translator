package com.example.translator.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.example.translator.core.SettingsStore

class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* 结果由 ViewModel 侧按需读取；这里只在首次进入时申请 */ }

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
                Surface {
                    var showSettings by remember { mutableStateOf(false) }
                    var showPhoto by remember { mutableStateOf(false) }
                    // 用 remember 缓存：重组（如键盘/导航切换）不再反复同步读 SharedPreferences。
                    val config = remember { SettingsStore.load(this@MainActivity) }
                    when {
                        showSettings -> SettingsScreen(
                            initial = config,
                            onSave = { newConfig ->
                                SettingsStore.save(this@MainActivity, newConfig)
                                recreate()   // 重建 Activity，让新配置重新注入所有引擎
                            },
                            onBack = { showSettings = false }
                        )
                        showPhoto -> PhotoTranslateScreen(
                            config = config,
                            onBack = { showPhoto = false }
                        )
                        else -> MainScreen(
                            onOpenSettings = { showSettings = true },
                            onOpenPhoto = { showPhoto = true }
                        )
                    }
                }
            }
        }
    }
}
