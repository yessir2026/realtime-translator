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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import com.example.translator.R
import com.example.translator.core.CloudConfig
import com.example.translator.core.SettingsStore

/**
 * 云端设置页。所有字段本地保存，保存后由调用方重建 Activity 让配置生效。
 * onSave: 保存并立即生效（重建）；onBack: 不保存返回。
 */
@Composable
fun SettingsScreen(
    initial: CloudConfig,
    currentUiLang: String,
    initialDevMode: Boolean,
    onSave: (CloudConfig, String, Boolean) -> Unit,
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
    var uiLang by remember { mutableStateOf(currentUiLang) }
    var showKey by remember { mutableStateOf(false) }
    var showRestoreDialog by remember { mutableStateOf(false) }
    var showSiliconDialog by remember { mutableStateOf(false) }
    var showDevDialog by remember { mutableStateOf(false) }
    var devMode by remember { mutableStateOf(initialDevMode) }

    // 一键预设只改端点与模型名，不动 Key、语言、开发者模式状态。
    fun applyPreset(preset: CloudConfig) {
        baseUrl = preset.baseUrl
        asrModel = preset.asrModel
        chatModel = preset.chatModel
        ttsModel = preset.ttsModel
        ttsVoice = preset.ttsVoice
        visionModel = preset.visionModel
    }

    val enabled = apiKey.isNotBlank() && baseUrl.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(stringResource(R.string.settings_title), fontSize = 20.sp, fontWeight = FontWeight.Bold)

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
                    stringResource(if (enabled) R.string.cloud_enabled_hint else R.string.cloud_disabled_hint),
                    fontSize = 13.sp
                )
            }
        }

        Text(
            stringResource(R.string.key_explain),
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedButton(
            onClick = { showRestoreDialog = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.restore_default_btn))
        }

        // 开发者模式：默认锁定高级字段；解锁需二次确认，解锁后可编辑并切回硅基流动。
        TextButton(
            onClick = { if (devMode) devMode = false else showDevDialog = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(if (devMode) R.string.dev_on_btn else R.string.dev_off_btn))
        }
        if (devMode) {
            Text(
                stringResource(R.string.dev_warning),
                fontSize = 11.sp, color = MaterialTheme.colorScheme.error
            )
            OutlinedButton(
                onClick = { showSiliconDialog = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.preset_siliconflow_btn))
            }
        }

        // 界面语言三选一
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.ui_language_title), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    stringResource(R.string.ui_language_note),
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = uiLang == "zh",
                        onClick = { uiLang = "zh" },
                        label = { Text(stringResource(R.string.lang_zh)) }
                    )
                    FilterChip(
                        selected = uiLang == "en",
                        onClick = { uiLang = "en" },
                        label = { Text(stringResource(R.string.lang_en)) }
                    )
                    FilterChip(
                        selected = uiLang == "es",
                        onClick = { uiLang = "es" },
                        label = { Text(stringResource(R.string.lang_es)) }
                    )
                }
            }
        }

        OutlinedTextField(
            value = apiKey, onValueChange = { apiKey = it },
            label = { Text(stringResource(R.string.api_key_label)) },
            placeholder = { Text(stringResource(R.string.api_key_placeholder)) },
            singleLine = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
            modifier = Modifier.fillMaxWidth()
        )
        Row {
            Button(onClick = { showKey = !showKey }) {
                Text(stringResource(if (showKey) R.string.hide_key else R.string.show_key))
            }
        }

        // 高级配置只读展示：端点与模型名误改会导致云端失效，普通用户不可编辑。
        // 需要重置时走上面的「恢复默认配置」按钮（带二次确认）。
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(if (devMode) R.string.advanced_title_edit else R.string.advanced_title),
                    fontSize = 13.sp, fontWeight = FontWeight.Bold
                )
                Text(
                    stringResource(if (devMode) R.string.dev_note else R.string.advanced_note),
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ConfigField(stringResource(R.string.base_url_label), baseUrl, { baseUrl = it }, devMode)
                ConfigField(stringResource(R.string.asr_model_label), asrModel, { asrModel = it }, devMode)
            }
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.partner_lang_title), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    stringResource(R.string.partner_lang_note),
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = partnerLangCode == "en",
                        onClick = { partnerLangCode = "en" },
                        label = { Text(stringResource(R.string.lang_en)) }
                    )
                    FilterChip(
                        selected = partnerLangCode == "es",
                        onClick = { partnerLangCode = "es" },
                        label = { Text(stringResource(R.string.chip_es_only_text)) }
                    )
                }
            }
        }
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ConfigField(stringResource(R.string.chat_model_label), chatModel, { chatModel = it }, devMode)
                ConfigField(stringResource(R.string.tts_model_label), ttsModel, { ttsModel = it }, devMode)
                ConfigField(stringResource(R.string.tts_voice_label), ttsVoice, { ttsVoice = it }, devMode)
                ConfigField(stringResource(R.string.vision_model_label), visionModel, { visionModel = it }, devMode)
            }
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.get_key_title), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.key_step1), fontSize = 12.sp)
                Text(stringResource(R.string.key_step2), fontSize = 12.sp)
                Text(stringResource(R.string.key_step3), fontSize = 12.sp)
                Text(stringResource(R.string.key_footer), fontSize = 12.sp)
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
                        ),
                        uiLang,
                        devMode
                    )
                },
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.save_apply))
            }
            OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.back))
            }
        }

        Text(
            stringResource(R.string.settings_footer),
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (showRestoreDialog) {
        AlertDialog(
            onDismissRequest = { showRestoreDialog = false },
            title = { Text(stringResource(R.string.restore_dialog_title)) },
            text = { Text(stringResource(R.string.restore_dialog_body)) },
            confirmButton = {
                TextButton(onClick = {
                    applyPreset(SettingsStore.DEFAULT)
                    showRestoreDialog = false
                }) { Text(stringResource(R.string.restore_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreDialog = false }) {
                    Text(stringResource(R.string.restore_cancel))
                }
            }
        )
    }

    if (showSiliconDialog) {
        AlertDialog(
            onDismissRequest = { showSiliconDialog = false },
            title = { Text(stringResource(R.string.silicon_dialog_title)) },
            text = { Text(stringResource(R.string.silicon_dialog_body)) },
            confirmButton = {
                TextButton(onClick = {
                    applyPreset(SettingsStore.SILICONFLOW)
                    showSiliconDialog = false
                }) { Text(stringResource(R.string.silicon_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showSiliconDialog = false }) {
                    Text(stringResource(R.string.restore_cancel))
                }
            }
        )
    }

    if (showDevDialog) {
        AlertDialog(
            onDismissRequest = { showDevDialog = false },
            title = { Text(stringResource(R.string.dev_dialog_title)) },
            text = { Text(stringResource(R.string.dev_dialog_body)) },
            confirmButton = {
                TextButton(onClick = {
                    devMode = true
                    showDevDialog = false
                }) { Text(stringResource(R.string.dev_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showDevDialog = false }) {
                    Text(stringResource(R.string.dev_cancel))
                }
            }
        )
    }
}

/** 高级配置项：默认只读展示；开发者模式解锁后变为可编辑输入框。 */
@Composable
private fun ConfigField(label: String, value: String, onChange: (String) -> Unit, editable: Boolean) {
    if (editable) {
        OutlinedTextField(
            value = value, onValueChange = onChange,
            label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth()
        )
    } else {
        ReadOnlyField(label, value)
    }
}

/** 只读配置项：标签在上、值在下，值可能被截断但整体不换行过多。 */
@Composable
private fun ReadOnlyField(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}
