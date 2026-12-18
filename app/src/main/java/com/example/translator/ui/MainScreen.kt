package com.example.translator.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.example.translator.R
import com.example.translator.core.Direction
import com.example.translator.core.Lang
import com.example.translator.core.PipelineState
import com.example.translator.pipeline.TranslationPipeline

@Composable
fun MainScreen(
    vm: MainViewModel,
    onOpenSettings: () -> Unit = {},
    onOpenPhoto: () -> Unit = {}
) {
    val state by vm.state.collectAsState()
    val history by vm.history.collectAsState()
    val mode by vm.mode.collectAsState()
    var pressing by remember { mutableStateOf(false) }
    val cfg = vm.currentCloudConfig()
    val cloudOn = cfg.isUsable
    val partnerName = langDisplayName(cfg.partnerLang)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                stringResource(R.string.title_pattern, partnerName),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = onOpenPhoto) { Text(stringResource(R.string.photo_translate)) }
            OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.settings)) }
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(stringResource(R.string.audio_output, vm.routeDescription()), fontSize = 13.sp)
                Text(stringResource(R.string.status_line, stateLabel(state)), fontSize = 13.sp)
                Text(
                    stringResource(if (cloudOn) R.string.cloud_on else R.string.cloud_off),
                    fontSize = 13.sp
                )
            }
        }

        // 两个模式按钮等宽均分：西语/英文的「自动对话」文案很长，
        // 若不约束宽度会把「按住说话」挤成细长竖条。weight(1f) 让各占一半，
        // 长文案自动换行成两行，三语界面都能正常显示。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = mode == TranslationPipeline.Mode.AUTO,
                onClick = { vm.setMode(TranslationPipeline.Mode.AUTO) },
                label = { Text(stringResource(R.string.mode_auto), fontSize = 13.sp) },
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = mode == TranslationPipeline.Mode.PTT,
                onClick = { vm.setMode(TranslationPipeline.Mode.PTT) },
                label = { Text(stringResource(R.string.mode_ptt), fontSize = 13.sp) },
                modifier = Modifier.weight(1f)
            )
        }

        when (mode) {
            TranslationPipeline.Mode.AUTO -> {
                val active = state is PipelineState.AutoListening ||
                    state is PipelineState.Listening ||
                    state is PipelineState.Recognizing ||
                    state is PipelineState.Translating
                Button(
                    onClick = { if (active) vm.stopAuto() else vm.startAuto() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (active) Color(0xFFC62828) else MaterialTheme.colorScheme.primary
                    )
                ) {
                    Text(stringResource(if (active) R.string.stop_auto else R.string.start_auto), fontSize = 16.sp)
                }
                Text(
                    stringResource(R.string.auto_hint, partnerName),
                    fontSize = 12.sp
                )
            }
            TranslationPipeline.Mode.PTT -> {
                Button(
                    onClick = {
                        if (!pressing) { vm.startListening(); pressing = true }
                        else { vm.stopListening(); pressing = false }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (pressing) Color(0xFFC62828) else MaterialTheme.colorScheme.primary
                    )
                ) {
                    Text(stringResource(if (pressing) R.string.ptt_release else R.string.ptt_hold), fontSize = 16.sp)
                }
            }
        }

        Text(stringResource(R.string.conversation_history), fontSize = 14.sp, fontWeight = FontWeight.Bold)

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(history) { event ->
                val mine = event.direction == Direction.MY_TO_OTHER
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (mine)
                            MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.tertiaryContainer
                    )
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            stringResource(if (mine) R.string.dir_my else R.string.dir_other, partnerName),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(stringResource(R.string.original_line, event.original), fontSize = 14.sp)
                        Text(stringResource(R.string.translated_line, event.translated), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            stringResource(R.string.engines_line, event.asrSource.name, event.mtSource.name, event.ttsSource.name),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

/** 语言显示名，跟随界面语言本地化。 */
@Composable
private fun langDisplayName(lang: Lang): String = when (lang) {
    Lang.ZH -> stringResource(R.string.lang_zh)
    Lang.EN -> stringResource(R.string.lang_en)
    Lang.ES -> stringResource(R.string.lang_es)
    Lang.JA -> stringResource(R.string.lang_ja)
    Lang.KO -> stringResource(R.string.lang_ko)
    Lang.FR -> stringResource(R.string.lang_fr)
    Lang.DE -> stringResource(R.string.lang_de)
}

@Composable
private fun stateLabel(state: PipelineState): String = when (state) {
    is PipelineState.Idle -> stringResource(R.string.state_idle)
    is PipelineState.AutoListening -> stringResource(R.string.state_auto_listening)
    is PipelineState.Listening -> stringResource(R.string.state_listening)
    is PipelineState.Recognizing -> stringResource(R.string.state_recognizing, "%.1f".format(state.audioSeconds))
    is PipelineState.Translating -> stringResource(R.string.state_translating, state.recognizedText)
    is PipelineState.Speaking -> stringResource(R.string.state_speaking, state.text)
    is PipelineState.Error -> stringResource(R.string.state_error, state.message)
}
