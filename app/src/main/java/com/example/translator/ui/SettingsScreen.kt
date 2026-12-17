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
import androidx.compose.material3.FilterChip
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
    var partnerLangCode by remember { mutableStateOf(initial.partnerLangCode) }
    var visionModel by remember { mutableStateOf(initial.visionModel) }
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
                    if (enabled) "云端已启用：识别用 Qwen3-ASR（中英西日韩等 52 语），翻译/播报走大模型，失败自动降级本地"
                    else "云端未启用（未填 Key）：本地识别仅支持中英日韩粤，无西班牙语——要西语必须填 Key",
                    fontSize = 13.sp
                )
            }
        }

        Text(
            "不填 Key 可纯离线用中英互译。填 Key 后识别升级为 Qwen3-ASR，支持西班牙语等 52 种语言自动检测。说明：对方说西语会翻成中文播报；你说中文翻成西语时只显示文字（端上没有地道西语音色）。",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedButton(
            onClick = {
                baseUrl = SettingsStore.SILICONFLOW.baseUrl
                asrModel = SettingsStore.SILICONFLOW.asrModel
                chatModel = SettingsStore.SILICONFLOW.chatModel
                ttsModel = SettingsStore.SILICONFLOW.ttsModel
                ttsVoice = SettingsStore.SILICONFLOW.ttsVoice
                partnerLangCode = SettingsStore.SILICONFLOW.partnerLangCode
                visionModel = SettingsStore.SILICONFLOW.visionModel
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("一键填入硅基流动配置（只填模型，不含 Key）")
        }

        OutlinedTextField(
            value = apiKey, onValueChange = { apiKey = it },
            label = { Text("API Key（sk- 或 pk- 开头）") },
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
            label = { Text("语音识别模型 asrModel（要西语用 Qwen/Qwen3-ASR-1.7B）") },
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("对方语言（你说中文时翻成哪门语言）", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    "对方说外文时一律翻成中文给你听，不受此项影响。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = partnerLangCode == "en",
                        onClick = { partnerLangCode = "en" },
                        label = { Text("英文") }
                    )
                    FilterChip(
                        selected = partnerLangCode == "es",
                        onClick = { partnerLangCode = "es" },
                        label = { Text("西语（只出文字）") }
                    )
                }
            }
        }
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
        OutlinedTextField(
            value = visionModel, onValueChange = { visionModel = it },
            label = { Text("拍照翻译视觉模型 visionModel") },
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
                            ttsModel = ttsModel, ttsVoice = ttsVoice,
                            partnerLangCode = partnerLangCode,
                            visionModel = visionModel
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
