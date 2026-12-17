package com.example.translator.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil.compose.rememberAsyncImagePainter
import com.example.translator.core.CloudConfig
import com.example.translator.core.Lang
import com.example.translator.engine.PhotoTranslateEngine
import java.io.File

/**
 * 拍照翻译页：拍照 / 相册选图 → 云端 VLM 自动识别原文语言 + 翻译成目标语言。
 * 结果只显示文字，不朗读。
 */
@Composable
fun PhotoTranslateScreen(config: CloudConfig, onBack: () -> Unit) {
    val context = LocalContext.current

    var targetLang by remember { mutableStateOf(Lang.EN) }
    var photoUri by remember { mutableStateOf<Uri?>(null) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    var original by remember { mutableStateOf("") }
    var translated by remember { mutableStateOf("") }
    var sourceLang by remember { mutableStateOf<Lang?>(null) }
    var modelName by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    // 拍摄用临时文件（高分辨率）
    fun prepareCameraUri(): Uri {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Camera")
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "photo_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        cameraUri = uri
        return uri
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        if (success && cameraUri != null) {
            photoUri = cameraUri
            error = ""
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val uri = prepareCameraUri()
            takePictureLauncher.launch(uri)
        } else {
            Toast.makeText(context, "需要相机权限才能拍照翻译", Toast.LENGTH_SHORT).show()
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            photoUri = uri
            error = ""
        }
    }

    fun startCamera() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            val uri = prepareCameraUri()
            takePictureLauncher.launch(uri)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // 图片或目标语言变化后：读取字节 → 调云端引擎翻译（切换语言即时重译）
    LaunchedEffect(photoUri, targetLang) {
        val uri = photoUri ?: return@LaunchedEffect
        if (!config.isUsable) {
            error = "请先在设置页填写 API Key 并保存，拍照翻译需要云端视觉模型"
            return@LaunchedEffect
        }
        loading = true
        error = ""
        original = ""
        translated = ""
        sourceLang = null
        try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("读取图片失败")
            val engine = PhotoTranslateEngine(config)
            val result = engine.translate(bytes, targetLang, config.visionModel)
            original = result.original
            translated = result.translated
            sourceLang = result.sourceLang
            modelName = result.model
        } catch (e: Exception) {
            error = "翻译失败：${e.message ?: "未知错误"}"
        } finally {
            loading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "拍照翻译",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = onBack) { Text("返回") }
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp)) {
                Text("自动识别图中文字（中/英/西），翻译成你选的语言。只显示文字，不朗读。", fontSize = 13.sp)
            }
        }

        // 目标语言三选一
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("翻译成", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = targetLang == Lang.ZH, onClick = { targetLang = Lang.ZH }, label = { Text("中文") })
                    FilterChip(selected = targetLang == Lang.EN, onClick = { targetLang = Lang.EN }, label = { Text("英文") })
                    FilterChip(selected = targetLang == Lang.ES, onClick = { targetLang = Lang.ES }, label = { Text("西语") })
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { startCamera() }, modifier = Modifier.weight(1f)) { Text("拍照") }
            OutlinedButton(onClick = { galleryLauncher.launch("image/*") }, modifier = Modifier.weight(1f)) {
                Text("相册选图")
            }
        }

        // 图片预览
        photoUri?.let { uri ->
            Image(
                painter = rememberAsyncImagePainter(uri),
                contentDescription = "待翻译图片",
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp),
                contentScale = ContentScale.Crop
            )
        }

        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.height(20.dp))
                Text("识别并翻译中…", fontSize = 13.sp)
            }
        }

        if (error.isNotBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(error, modifier = Modifier.padding(12.dp), fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }

        if (translated.isNotBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val srcName = when (sourceLang) {
                        Lang.ZH -> "中文"
                        Lang.EN -> "英文"
                        Lang.ES -> "西语"
                        else -> "原文"
                    }
                    Text("原文（$srcName）", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(original, fontSize = 14.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text("译文（${targetLang.promptName}）", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(translated, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text("模型：$modelName", fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f))
                }
            }
        }
    }
}
