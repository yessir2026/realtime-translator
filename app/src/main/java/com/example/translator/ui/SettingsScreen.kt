package com.example.translator.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.translator.core.CloudConfig
import com.example.translator.core.SettingsStore

/**
 * 云端设置页。所有字段本地保存，保存后由调用方重建 Activity 让配置生效。
 * onSave: 保存并立即生效（重建）；onBack: 不保存返回。
 */
@Composable
fun SettingsScreen(
    initial: CloudConfig,
    onSave: (CloudConfig) -> Unit,
    onBack: () -> Unit
) {
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var asrModel by remember { mutableStateOf(initial.asrModel) }
    var chatModel by remember { mutableStateOf(initial.chatModel) }
    var ttsModel by remember { mutableStateOf(initial.ttsModel) }
    var ttsVoice by remember { mutableStateOf(initial.ttsVoice) }
    var showKey by remember { mutableStateOf(false) }

    val enabled = apiKey.isNotBlank() && baseUrl.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("云端设置", fontSize = 20.sp, fontWeight = FontWeight.Bold)

        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (enabled)
                    MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.secondaryContainer
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    if (enabled) "云端已启用：翻译/播报优先走大模型，失败自动降级本地"
                    else "云端未启用（未填 Key）：全部走本地离线引擎，识别/翻译/TTS 均不联网",
                    fontSize = 13.sp
                )
            }
        }

        Text(
            "不填 Key 也能正常用（纯离线）。填了 Key 后翻译质量和播报音色会明显提升。识别固定走本地 SenseVoice（自带语言判断，最可靠）。",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedButton(
            onClick = {
                baseUrl = SettingsStore.SILICONFLOW.baseUrl
                asrModel = SettingsStore.SILICONFLOW.asrModel
                chatModel = SettingsStore.SILICONFLOW.chatModel
                ttsModel = SettingsStore.SILICONFLOW.ttsModel
                ttsVoice = SettingsStore.SILICONFLOW.ttsVoice
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("一键填入硅基流动配置（只填模型，不含 Key）")
        }

        OutlinedTextField(
            value = apiKey, onValueChange = { apiKey = it },
            label = { Text("API Key（sk- 开头）") },
            placeholder = { Text("留空则纯离线") },
            singleLine = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
            modifier = Modifier.fillMaxWidth()
        )
        Row {
            Button(onClick = { showKey = !showKey }) {
                Text(if (showKey) "隐藏 Key" else "显示 Key")
            }
        }

        OutlinedTextField(
            value = baseUrl, onValueChange = { baseUrl = it },
            label = { Text("baseUrl（OpenAI 兼容端点）") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = asrModel, onValueChange = { asrModel = it },
            label = { Text("语音识别模型 asrModel") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = chatModel, onValueChange = { chatModel = it },
            label = { Text("翻译模型 chatModel") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = ttsModel, onValueChange = { ttsModel = it },
            label = { Text("语音合成模型 ttsModel") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = ttsVoice, onValueChange = { ttsVoice = it },
            label = { Text("音色 ttsVoice") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("获取 Key（硅基流动）：", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text("1. cloud.siliconflow.cn 注册并实名认证", fontSize = 12.sp)
                Text("2. 活动中心领 16 元认证专享礼", fontSize = 12.sp)
                Text("3. 账户 / API Key 新建并复制 sk-...（只显示一次）", fontSize = 12.sp)
                Text("默认模型均为免费或券覆盖；云端不可用时自动降级本地。", fontSize = 12.sp)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    onSave(
                        CloudConfig(
                            baseUrl = baseUrl, apiKey = apiKey,
                            asrModel = asrModel, chatModel = chatModel,
                            ttsModel = ttsModel, ttsVoice = ttsVoice
                        )
                    )
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("保存并生效")
            }
            OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) {
                Text("返回")
            }
        }

        Text(
            "说明：保存后 App 会自动重启以加载新配置。Key 仅保存在本机，不会上传。",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
