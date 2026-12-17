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
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.translator.core.Direction
import com.example.translator.core.PipelineState
import com.example.translator.pipeline.TranslationPipeline

@Composable
fun MainScreen(
    vm: MainViewModel = viewModel(),
    onOpenSettings: () -> Unit = {},
    onOpenPhoto: () -> Unit = {}
) {
    val state by vm.state.collectAsState()
    val history by vm.history.collectAsState()
    val mode by vm.mode.collectAsState()
    var pressing by remember { mutableStateOf(false) }
    val cfg = vm.currentCloudConfig()
    val cloudOn = cfg.isUsable
    val partnerName = cfg.partnerLang.promptName

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                "即时翻译 · 中$partnerName 双向自动互译",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = onOpenPhoto) { Text("拍照翻译") }
            OutlinedButton(onClick = onOpenSettings) { Text("设置") }
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp)) {
                Text("音频输出：${vm.routeDescription()}", fontSize = 13.sp)
                Text("状态：${stateLabel(state)}", fontSize = 13.sp)
                Text(
                    if (cloudOn) "云端：已启用（翻译/播报走大模型）" else "云端：未启用（纯离线）",
                    fontSize = 13.sp
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = mode == TranslationPipeline.Mode.AUTO,
                onClick = { vm.setMode(TranslationPipeline.Mode.AUTO) },
                label = { Text("自动对话 · 免按键") }
            )
            FilterChip(
                selected = mode == TranslationPipeline.Mode.PTT,
                onClick = { vm.setMode(TranslationPipeline.Mode.PTT) },
                label = { Text("按住说话") }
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
                    Text(if (active) "停止自动对话" else "开始自动对话（VAD 免按键）", fontSize = 16.sp)
                }
                Text(
                    "说中文自动翻成$partnerName、说外文自动翻成中文，免按键。停 0.3 秒切句，播报时暂停拾音。云端 Qwen3-ASR 自动检测语言（需填 Key）。西语译文只显示文字不播报。",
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
                    Text(if (pressing) "松开 · 自动翻译并播报" else "按住说话（自动检测语言）", fontSize = 16.sp)
                }
            }
        }

        Text("对话记录", fontSize = 14.sp, fontWeight = FontWeight.Bold)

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
                            if (mine) "检测到中文 → $partnerName" else "检测到$partnerName → 中文",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text("原文：${event.original}", fontSize = 14.sp)
                        Text("译文：${event.translated}", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "识别:${event.asrSource} 翻译:${event.mtSource} 播报:${event.ttsSource}",
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

private fun stateLabel(state: PipelineState): String = when (state) {
    is PipelineState.Idle -> "空闲"
    is PipelineState.AutoListening -> "自动监听中…"
    is PipelineState.Listening -> "正在听…"
    is PipelineState.Recognizing -> "识别中（${"%.1f".format(state.audioSeconds)} 秒）"
    is PipelineState.Translating -> "翻译中：${state.recognizedText}"
    is PipelineState.Speaking -> "播报中：${state.text}"
    is PipelineState.Error -> "错误：${state.message}"
}
