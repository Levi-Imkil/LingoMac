package com.lingomac.android

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lingomac.android.ocr.ImageDecodeHelper
import com.lingomac.android.ocr.OfflineOcrService
import com.lingomac.android.storage.LingoStoreProvider
import com.lingomac.android.ui.theme.LingoLogoBadge
import com.lingomac.android.ui.theme.LingoTheme
import com.lingomac.core.engine.TranslationEngine
import com.lingomac.core.models.ScreenshotMode
import com.lingomac.core.models.TargetLanguage
import com.lingomac.core.models.TranslationEntryKind
import com.lingomac.core.security.CaptureHandoffStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class QuickTranslateActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val settingsStore = LingoStoreProvider.get(this)
        val engine = TranslationEngine(settingsStore = settingsStore)
        val ocrService = OfflineOcrService()

        val textInput = extractTextInput(intent)
        val captureToken = extractCaptureToken(intent)
        val sharedImageUri = extractSharedImageUri(intent)

        setContent {
            LingoTheme {
                var translated by remember { mutableStateOf("") }
                var error by remember { mutableStateOf<String?>(null) }
                var isLoading by remember { mutableStateOf(true) }
                val clipboard = LocalClipboardManager.current

                LaunchedEffect(Unit) {
                    try {
                        when {
                            !textInput.isNullOrBlank() -> {
                                engine.streamTranslateText(
                                    text = textInput,
                                    requestedTarget = TargetLanguage.AUTO,
                                    recordKind = TranslationEntryKind.WEB_SELECTION
                                ).collect { chunk ->
                                    translated = chunk.accumulated
                                }
                            }
                            captureToken != null || sharedImageUri != null -> {
                                val imageBytes = withContext(Dispatchers.IO) {
                                    when {
                                        captureToken != null -> {
                                            val file = CaptureHandoffStore.consume(File(cacheDir, "captures"), captureToken)
                                                ?: return@withContext null
                                            try {
                                                if (file.exists() && file.length() > 0L) file.readBytes() else null
                                            } finally {
                                                runCatching { file.delete() }
                                            }
                                        }
                                        sharedImageUri != null -> {
                                            ImageDecodeHelper.decodeUriForTranslation(this@QuickTranslateActivity, sharedImageUri)
                                        }
                                        else -> null
                                    }
                                }
                                if (imageBytes == null || imageBytes.isEmpty()) {
                                    error = "无法读取待翻译的图片"
                                } else if (settingsStore.settings.screenshotMode == ScreenshotMode.OCR_THEN_LLM) {
                                    val bmp = withContext(Dispatchers.Default) {
                                        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
                                    } ?: throw IllegalStateException("无法解码截图")
                                    val recognized = try {
                                        ocrService.recognizeText(bmp, settingsStore.settings.ocrLanguagePreset)
                                    } finally {
                                        bmp.recycle()
                                    }
                                    if (recognized.isBlank()) {
                                        error = "未在截图中识别到文字"
                                    } else {
                                        engine.streamTranslateText(
                                            text = recognized,
                                            requestedTarget = TargetLanguage.AUTO,
                                            recordKind = TranslationEntryKind.SCREENSHOT_OCR
                                        ).collect { chunk ->
                                            translated = chunk.accumulated
                                        }
                                    }
                                } else {
                                    val visionBytes = withContext(Dispatchers.Default) {
                                        val bmp = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
                                            ?: return@withContext imageBytes
                                        try {
                                            ImageDecodeHelper.encodeBitmapForVisionApi(
                                                bitmap = bmp,
                                                maxDim = settingsStore.settings.screenshotMaxDimension.coerceAtLeast(1600)
                                            )
                                        } finally {
                                            bmp.recycle()
                                        }
                                    }
                                    engine.streamTranslateImage(
                                        imageBytes = visionBytes,
                                        mimeType = "image/jpeg",
                                        requestedTarget = TargetLanguage.AUTO,
                                        recordKind = TranslationEntryKind.SCREENSHOT_VISION
                                    ).collect { chunk ->
                                        translated = chunk.accumulated
                                    }
                                }
                            }
                            else -> error = "未收到待翻译的文本或图片"
                        }
                    } catch (e: Exception) {
                        error = e.message ?: "翻译失败"
                    } finally {
                        isLoading = false
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() }
                        ) { finish() },
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        modifier = Modifier
                            .padding(20.dp)
                            .widthIn(max = 540.dp)
                            .fillMaxWidth()
                            .clickable(
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() }
                            ) {},
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LingoLogoBadge(sizeDp = 24.dp)
                                Text("Lingo 快捷翻译", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.weight(1f))
                                if (isLoading) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                }
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.Default.Close, contentDescription = "关闭")
                                }
                            }

                            if (!textInput.isNullOrBlank()) {
                                Text(
                                    text = textInput,
                                    maxLines = 3,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            error?.let {
                                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 60.dp, max = 320.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = if (translated.isEmpty() && isLoading) "正在翻译…" else translated,
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                }
                            }

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                if (translated.isNotEmpty()) {
                                    TextButton(onClick = { clipboard.setText(AnnotatedString(translated)) }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Text(" 复制")
                                    }
                                }
                                TextButton(onClick = {
                                    startActivity(Intent(this@QuickTranslateActivity, MainActivity::class.java))
                                    finish()
                                }) {
                                    Text("打开主界面")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun extractTextInput(intent: Intent?): String? = when (intent?.action) {
        Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        Intent.ACTION_SEND -> if (intent.type?.startsWith("text/") == true) {
            intent.getStringExtra(Intent.EXTRA_TEXT)
        } else null
        else -> null
    }

    private fun extractCaptureToken(intent: Intent?): String? {
        if (intent?.action != ACTION_TRANSLATE_CAPTURE) return null
        val token = intent.getStringExtra(EXTRA_CAPTURE_TOKEN)
        intent.removeExtra(EXTRA_CAPTURE_TOKEN)
        return token
    }

    private fun extractSharedImageUri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("image/") != true) {
            return null
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    companion object {
        const val ACTION_TRANSLATE_CAPTURE = "com.lingomac.android.action.TRANSLATE_CAPTURE"
        const val EXTRA_CAPTURE_TOKEN = "capture_token"
    }
}
