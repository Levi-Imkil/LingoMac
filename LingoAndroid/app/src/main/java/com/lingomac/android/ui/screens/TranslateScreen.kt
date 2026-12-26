package com.lingomac.android.ui.screens

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lingomac.android.state.LingoAppState
import com.lingomac.android.ui.adaptive.AdaptiveSplitPane
import com.lingomac.android.ui.adaptive.AdaptiveWindowState
import com.lingomac.android.ui.adaptive.WidthTier
import com.lingomac.android.ui.components.AnnotatedImageTranslationView
import com.lingomac.core.models.ScreenshotMode
import com.lingomac.core.models.TargetLanguage

@Composable
fun TranslateScreen(
    appState: LingoAppState,
    windowState: AdaptiveWindowState,
    modifier: Modifier = Modifier
) {
    val ui by appState.translateUi.collectAsState()
    val settings by appState.settings.collectAsState()
    val clipboard = LocalClipboardManager.current
    val focusManager = LocalFocusManager.current
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val compactForIme = isImeVisible && !windowState.usesTwoPane

    var modelMenuExpanded by remember { mutableStateOf(false) }
    var sourceForeignMenuExpanded by remember { mutableStateOf(false) }
    var targetMenuExpanded by remember { mutableStateOf(false) }
    var foreignMenuExpanded by remember { mutableStateOf(false) }
    var showFullscreenImage by remember { mutableStateOf(false) }

    val foreignTargets = remember {
        TargetLanguage.selectableTargets.filter { it != TargetLanguage.ZH_HANS && it != TargetLanguage.ZH_HANT }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            appState.translateImageUri(uri)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = if (windowState.isCompactCoverScreen) 10.dp else 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val targetDropdownMenu: @Composable () -> Unit = {
            DropdownMenu(
                expanded = targetMenuExpanded,
                onDismissRequest = { targetMenuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("自动互译（外文→中文 / 中文→外文）") },
                    trailingIcon = if (ui.requestedTarget == TargetLanguage.AUTO) {
                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                    onClick = {
                        appState.setRequestedTarget(TargetLanguage.AUTO)
                        targetMenuExpanded = false
                    }
                )
                HorizontalDivider()
                TargetLanguage.selectableTargets.forEach { lang ->
                    DropdownMenuItem(
                        text = { Text("固定译为：${lang.displayName}") },
                        trailingIcon = if (ui.requestedTarget == lang) {
                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        onClick = {
                            appState.setRequestedTarget(lang)
                            targetMenuExpanded = false
                        }
                    )
                }
            }
        }

        val modelSelector: @Composable (Modifier) -> Unit = { selModifier ->
            Box(modifier = selModifier) {
                Surface(
                    onClick = { modelMenuExpanded = true },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = settings.activeProfile?.name ?: "选择模型",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "切换模型",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                DropdownMenu(
                    expanded = modelMenuExpanded,
                    onDismissRequest = { modelMenuExpanded = false }
                ) {
                    settings.profiles.forEach { profile ->
                        DropdownMenuItem(
                            text = { Text("${profile.name} (${profile.model})") },
                            trailingIcon = if (settings.activeProfileID == profile.id) {
                                { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                            onClick = {
                                appState.selectActiveProfile(profile.id)
                                modelMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }

        val imageButton: @Composable () -> Unit = {
            FilledTonalButton(
                onClick = {
                    imagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(38.dp)
            ) {
                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (windowState.isCompactCoverScreen) "识图" else "图片翻译",
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        val languageBar: @Composable (Modifier) -> Unit = { barModifier ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = barModifier.height(38.dp)
            ) {
                if (ui.requestedTarget == TargetLanguage.AUTO) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            val selectedForeign = settings.foreignSourceLanguage
                            val hasExplicitSource = selectedForeign != TargetLanguage.AUTO
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable { sourceForeignMenuExpanded = true }
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = if (windowState.isCompactCoverScreen) {
                                        "${shortLangLabel(selectedForeign)}→中"
                                    } else if (hasExplicitSource) {
                                        "${selectedForeign.displayName} → 中文"
                                    } else {
                                        "外文 → 中文"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (hasExplicitSource) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (hasExplicitSource) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = "选择源外文语种",
                                    tint = if (hasExplicitSource) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = sourceForeignMenuExpanded,
                                onDismissRequest = { sourceForeignMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("自动检测外文 → 中文") },
                                    trailingIcon = if (selectedForeign == TargetLanguage.AUTO) {
                                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                    } else null,
                                    onClick = {
                                        appState.setForeignSourceLanguage(TargetLanguage.AUTO)
                                        sourceForeignMenuExpanded = false
                                    }
                                )
                                HorizontalDivider()
                                foreignTargets.forEach { lang ->
                                    DropdownMenuItem(
                                        text = { Text("${lang.displayName} → 中文") },
                                        trailingIcon = if (selectedForeign == lang) {
                                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                        } else null,
                                        onClick = {
                                            appState.setForeignSourceLanguage(lang)
                                            sourceForeignMenuExpanded = false
                                        }
                                    )
                                }
                                HorizontalDivider()
                                TargetLanguage.selectableTargets.forEach { lang ->
                                    DropdownMenuItem(
                                        text = { Text("固定译为：${lang.displayName}") },
                                        onClick = {
                                            appState.setRequestedTarget(lang)
                                            sourceForeignMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(18.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant)
                        )

                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable { foreignMenuExpanded = true }
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = if (windowState.isCompactCoverScreen) {
                                        "中→${settings.chineseTargetLanguage.displayName}"
                                    } else {
                                        "中文 → ${settings.chineseTargetLanguage.displayName}"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = "选择中文目标外文",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = foreignMenuExpanded,
                                onDismissRequest = { foreignMenuExpanded = false }
                            ) {
                                foreignTargets.forEach { lang ->
                                    DropdownMenuItem(
                                        text = { Text("中文自动译为：${lang.displayName}") },
                                        trailingIcon = if (settings.chineseTargetLanguage == lang) {
                                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                        } else null,
                                        onClick = {
                                            appState.setChineseTargetLanguage(lang)
                                            foreignMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 12.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable { targetMenuExpanded = true },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "固定译为 · ${ui.requestedTarget.displayName}",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = "切换目标语言",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            targetDropdownMenu()
                        }
                        TextButton(
                            onClick = { appState.setRequestedTarget(TargetLanguage.AUTO) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Text(
                                text = "切回自动",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        if (windowState.widthTier == WidthTier.EXPANDED) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                modelSelector(Modifier.weight(0.9f))
                languageBar(Modifier.weight(1.4f))
                imageButton()
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    modelSelector(Modifier.weight(1f))
                    imageButton()
                }
                languageBar(Modifier.fillMaxWidth())
            }
        }

        val firstPaneContent: @Composable () -> Unit = {
            Card(
                modifier = Modifier.fillMaxSize(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(if (compactForIme) 10.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compactForIme) 6.dp else 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("原文", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = {
                                clipboard.getText()?.text?.let { appState.updateSourceText(it) }
                            },
                            modifier = Modifier.size(if (compactForIme) 32.dp else 40.dp)
                        ) {
                            Icon(
                                Icons.Default.ContentPaste,
                                contentDescription = "粘贴",
                                modifier = Modifier.size(if (compactForIme) 18.dp else 22.dp)
                            )
                        }
                        if (ui.sourceText.isNotEmpty() || ui.translatedText.isNotEmpty()) {
                            IconButton(
                                onClick = { appState.clearTranslation() },
                                modifier = Modifier.size(if (compactForIme) 32.dp else 40.dp)
                            ) {
                                Icon(
                                    Icons.Default.Clear,
                                    contentDescription = "清空",
                                    modifier = Modifier.size(if (compactForIme) 18.dp else 22.dp)
                                )
                            }
                        }
                        if (compactForIme) {
                            if (ui.isTranslating) {
                                OutlinedButton(
                                    onClick = { appState.cancelTranslation() },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    modifier = Modifier.height(32.dp)
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("停止", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                }
                            } else {
                                Button(
                                    onClick = {
                                        focusManager.clearFocus()
                                        appState.translateCurrentText()
                                    },
                                    enabled = ui.sourceText.isNotBlank(),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    modifier = Modifier.height(32.dp)
                                ) {
                                    Icon(Icons.Default.Translate, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("翻译", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = ui.sourceText,
                        onValueChange = { appState.updateSourceText(it) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        placeholder = { Text("输入或粘贴文本，默认自动翻译为简体中文…") }
                    )

                    if (!compactForIme) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            if (ui.isTranslating) {
                                OutlinedButton(onClick = { appState.cancelTranslation() }) {
                                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("停止")
                                }
                            } else {
                                Button(
                                    onClick = {
                                        focusManager.clearFocus()
                                        appState.translateCurrentText()
                                    },
                                    enabled = ui.sourceText.isNotBlank()
                                ) {
                                    Icon(Icons.Default.Translate, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("翻译")
                                }
                            }
                        }
                    }
                }
            }
        }

        val secondPaneContent: @Composable (Modifier) -> Unit = { cardModifier ->
            Card(
                modifier = cardModifier,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text("译文", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        if (ui.detectedLangLabel.isNotEmpty() || ui.effectiveTargetLabel.isNotEmpty()) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = if (ui.detectedLangLabel.isNotEmpty()) {
                                        "${ui.detectedLangLabel} → ${ui.effectiveTargetLabel}"
                                    } else {
                                        ui.effectiveTargetLabel
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (ui.fromCache) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = "缓存",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        if (ui.imagePreviewBytes != null && !ui.isTranslating) {
                            if (ui.imageOverlayResult == null) {
                                TextButton(
                                    onClick = { appState.translateCurrentImageWithOcrLines() },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Icon(Icons.Default.AccountTree, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("连线对照", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                }
                            } else if (settings.effectiveVisionProfile?.supportsVision == true) {
                                TextButton(
                                    onClick = { appState.translateImageWithVisionDirectOnly() },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("整图直译", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                }
                            }
                        }
                        if (ui.isTranslating) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                        if (ui.translatedText.isNotEmpty()) {
                            IconButton(
                                onClick = { clipboard.setText(AnnotatedString(ui.translatedText)) }
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "复制译文")
                            }
                        }
                    }

                    val overlay = ui.imageOverlayResult
                    val previewBytes = ui.imagePreviewBytes
                    if (previewBytes != null && overlay != null) {
                        AnnotatedImageTranslationView(
                            imageBytes = previewBytes,
                            overlay = overlay,
                            isSideBySide = windowState.usesTwoPane,
                            lineMode = ui.leaderLineMode,
                            onLineModeChange = { appState.setLeaderLineMode(it) },
                            onCopyText = { clipboard.setText(AnnotatedString(it)) },
                            showFullscreenButton = true,
                            onRequestFullscreen = { showFullscreenImage = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    } else if (previewBytes != null) {
                        val bitmap = remember(previewBytes) {
                            BitmapFactory.decodeByteArray(previewBytes, 0, previewBytes.size)?.asImageBitmap()
                        }
                        val previewContent: @Composable (Modifier) -> Unit = { imgModifier ->
                            ZoomableImageBox(
                                bitmap = bitmap,
                                showFullscreenButton = true,
                                onRequestFullscreen = { showFullscreenImage = true },
                                modifier = imgModifier
                            )
                        }
                        val textContent: @Composable (Modifier) -> Unit = { txtModifier ->
                            Column(
                                modifier = txtModifier,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ui.errorMessage?.let { err ->
                                    Text(
                                        text = err,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                if (ui.canOfferManualVisionFallback && !ui.isTranslating) {
                                    FilledTonalButton(
                                        onClick = { appState.translateImageWithVisionDirectOnly() },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("改用多模态整图直译", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    if (ui.translatedText.isEmpty() && ui.isTranslating) {
                                        Text(
                                            text = "正在高清识别图片文字并校验翻译…",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else if (ui.translatedText.isEmpty() && !ui.isTranslating) {
                                        Text(
                                            text = "译文将在这里显示",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        SelectionContainer {
                                            Text(
                                                text = ui.translatedText,
                                                style = MaterialTheme.typography.bodyLarge
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (windowState.usesTwoPane) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                previewContent(
                                    Modifier
                                        .weight(0.46f)
                                        .fillMaxHeight()
                                )
                                textContent(
                                    Modifier
                                        .weight(0.54f)
                                        .fillMaxHeight()
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                previewContent(
                                    Modifier
                                        .fillMaxWidth()
                                        .weight(0.44f)
                                )
                                textContent(
                                    Modifier
                                        .fillMaxWidth()
                                        .weight(0.56f)
                                )
                            }
                        }
                    } else {
                        ui.errorMessage?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                        ) {
                            if (ui.translatedText.isEmpty() && !ui.isTranslating) {
                                Text(
                                    text = "译文将在这里流式显示",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                SelectionContainer {
                                    Text(
                                        text = ui.translatedText,
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                }
                            }
                        }
                    }

                    if (ui.activeModelLabel.isNotEmpty()) {
                        Text(
                            text = "模型：${ui.activeModelLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (ui.imagePreviewBytes != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val count = ui.imageOverlayResult?.blocks?.size
                    val isVisionWholeDefault = settings.screenshotMode == ScreenshotMode.VISION_DIRECT &&
                        settings.effectiveVisionProfile?.supportsVision == true
                    Text(
                        text = when {
                            count != null -> "图片分块连线（已识别 $count 处）"
                            isVisionWholeDefault -> "多模态整图翻译模式"
                            else -> "图片翻译模式"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { appState.clearTranslation() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("返回文本翻译", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    IconButton(
                        onClick = { appState.clearTranslation() },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.Clear, contentDescription = "清除图片", modifier = Modifier.size(18.dp))
                    }
                }
            }
            secondPaneContent(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        } else {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (compactForIme && maxHeight < 300.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(176.dp)
                        ) {
                            firstPaneContent()
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(148.dp)
                        ) {
                            secondPaneContent(Modifier.fillMaxSize())
                        }
                    }
                } else {
                    AdaptiveSplitPane(
                        windowState = windowState,
                        modifier = Modifier.fillMaxSize(),
                        firstWeight = if (compactForIme) 1.65f else 1f,
                        secondWeight = 1f,
                        firstPane = firstPaneContent,
                        secondPane = { secondPaneContent(Modifier.fillMaxSize()) }
                    )
                }
            }
        }
    }

    val fullOverlay = ui.imageOverlayResult
    val fullBytes = ui.imagePreviewBytes
    if (showFullscreenImage && fullBytes != null) {
        Dialog(
            onDismissRequest = { showFullscreenImage = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (fullOverlay != null) "原图与译文连线对照" else "原图全屏查看（双指缩放）",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { showFullscreenImage = false }) {
                            Icon(Icons.Default.Close, contentDescription = "关闭全屏")
                        }
                    }
                    if (fullOverlay != null) {
                        AnnotatedImageTranslationView(
                            imageBytes = fullBytes,
                            overlay = fullOverlay,
                            isSideBySide = windowState.usesTwoPane,
                            lineMode = ui.leaderLineMode,
                            onLineModeChange = { appState.setLeaderLineMode(it) },
                            onCopyText = { clipboard.setText(AnnotatedString(it)) },
                            showFullscreenButton = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    } else {
                        val fullBitmap = remember(fullBytes) {
                            BitmapFactory.decodeByteArray(fullBytes, 0, fullBytes.size)?.asImageBitmap()
                        }
                        ZoomableImageBox(
                            bitmap = fullBitmap,
                            showFullscreenButton = false,
                            onRequestFullscreen = {},
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
            }
        }
    }
}

private fun shortLangLabel(lang: TargetLanguage): String = when (lang) {
    TargetLanguage.AUTO -> "外"
    TargetLanguage.ZH_HANS -> "简"
    TargetLanguage.ZH_HANT -> "繁"
    TargetLanguage.EN -> "英"
    TargetLanguage.JA -> "日"
    TargetLanguage.KO -> "韩"
    TargetLanguage.FR -> "法"
    TargetLanguage.DE -> "德"
    TargetLanguage.ES -> "西"
    TargetLanguage.RU -> "俄"
}

@Composable
private fun ZoomableImageBox(
    bitmap: androidx.compose.ui.graphics.ImageBitmap?,
    showFullscreenButton: Boolean,
    onRequestFullscreen: () -> Unit,
    modifier: Modifier = Modifier
) {
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var panOffset by remember(bitmap) { mutableStateOf(Offset.Zero) }

    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0F172A))
            .pointerInput(bitmap) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, 4f)
                    val maxX = (size.width * (newScale - 1f)) / 2f
                    val maxY = (size.height * (newScale - 1f)) / 2f
                    panOffset = if (newScale <= 1.01f) {
                        Offset.Zero
                    } else {
                        Offset(
                            x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                            y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                        )
                    }
                    scale = newScale
                }
            }
            .pointerInput(bitmap) {
                detectTapGestures(
                    onDoubleTap = {
                        scale = 1f
                        panOffset = Offset.Zero
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "待翻译原图",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = panOffset.x,
                        translationY = panOffset.y
                    )
            )
        }
        if (showFullscreenButton) {
            Surface(
                color = Color.Black.copy(alpha = 0.55f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
            ) {
                IconButton(
                    onClick = onRequestFullscreen,
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = "全屏看图",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
