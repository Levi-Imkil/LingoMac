package com.lingomac.android.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.lingomac.android.live.LiveCameraPreview
import com.lingomac.android.state.LingoAppState
import com.lingomac.android.ui.adaptive.AdaptiveWindowState
import com.lingomac.android.ui.adaptive.FoldablePosture
import com.lingomac.core.live.LiveInterpretMode
import com.lingomac.core.live.LiveSessionState
import com.lingomac.core.models.TargetLanguage

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LiveTranslateScreen(
    appState: LingoAppState,
    windowState: AdaptiveWindowState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings by appState.settings.collectAsState()
    val sessionState by appState.liveSessionState.collectAsState()
    val transcript by appState.liveTranscript.collectAsState()
    val inputLevel by appState.liveInputLevel.collectAsState()
    val isMicMuted by appState.isMicMuted.collectAsState()
    val audioOutput by appState.liveAudioOutputEnabled.collectAsState()
    val liveError by appState.liveError.collectAsState()
    val interpretMode by appState.liveInterpretMode.collectAsState()
    val foreignLang by appState.liveForeignLanguage.collectAsState()
    val visionEnabled by appState.isLiveVisionEnabled.collectAsState()
    val audioRoute by appState.audioRoute.collectAsState()

    var liveMenuExpanded by remember { mutableStateOf(false) }
    var foreignMenuExpanded by remember { mutableStateOf(false) }

    val foreignTargets = remember {
        TargetLanguage.selectableTargets.filter { it != TargetLanguage.ZH_HANS && it != TargetLanguage.ZH_HANT }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(transcript.segments.size, transcript.activeTranslatedText) {
        val total = transcript.segments.size + if (transcript.activeSourceText.isNotEmpty() || transcript.activeTranslatedText.isNotEmpty()) 1 else 0
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val hasRecordAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasRecordAudio) {
            appState.startLiveSession(enableVision = visionEnabled)
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        appState.setLiveVisionEnabled(granted)
    }

    val isRunning = sessionState == LiveSessionState.CONNECTING ||
        sessionState == LiveSessionState.READY ||
        sessionState == LiveSessionState.ACTIVE

    val startOrStop: () -> Unit = {
        if (isRunning) {
            appState.stopLiveSession()
        } else {
            val needed = mutableListOf<String>()
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (needed.isEmpty()) {
                appState.startLiveSession(enableVision = visionEnabled)
            } else {
                permissionLauncher.launch(needed.toTypedArray())
            }
        }
    }

    val statusText = when (sessionState) {
        LiveSessionState.DISCONNECTED -> "未连接"
        LiveSessionState.CONNECTING -> "正在连接 Live 模型…"
        LiveSessionState.READY -> "已连接，等待语音…"
        LiveSessionState.ACTIVE -> when (interpretMode) {
            LiveInterpretMode.LISTEN_FOREIGN_TO_CHINESE -> "同传中 · 中文语音推送至${audioRoute.label}"
            LiveInterpretMode.SPEAK_CHINESE_TO_FOREIGN -> "同传中 · 外文大字显屏给对方看"
            LiveInterpretMode.AUTO_BIDIRECTIONAL -> "双向自动同传中"
        }
        LiveSessionState.ERROR -> "连接异常"
    }

    val statusColor = when (sessionState) {
        LiveSessionState.ACTIVE -> Color(0xFF16A34A)
        LiveSessionState.CONNECTING, LiveSessionState.READY -> MaterialTheme.colorScheme.primary
        LiveSessionState.ERROR -> MaterialTheme.colorScheme.error
        LiveSessionState.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val topControlsBlock: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Row 1: Equal-height model selector, foreign language selector, and audio output route badge
            val liveModelPill: @Composable (Modifier, Boolean) -> Unit = { pillModifier, fillWidth ->
                Box(modifier = pillModifier) {
                    Surface(
                        onClick = { liveMenuExpanded = true },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = (if (fillWidth) Modifier.fillMaxWidth() else Modifier).height(36.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = settings.activeLiveProfile?.name ?: "选择 Live",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = if (fillWidth) Modifier.weight(1f) else Modifier.weight(1f, fill = false)
                            )
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "切换 Live 模型",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    DropdownMenu(expanded = liveMenuExpanded, onDismissRequest = { liveMenuExpanded = false }) {
                        settings.liveProfiles.forEach { profile ->
                            DropdownMenuItem(
                                text = { Text(profile.name) },
                                onClick = {
                                    appState.selectActiveLiveProfile(profile.id)
                                    liveMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            val foreignLangPill: @Composable () -> Unit = {
                Box {
                    Surface(
                        onClick = { foreignMenuExpanded = true },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "外文: ${foreignLang.displayName}",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "切换外语",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    DropdownMenu(expanded = foreignMenuExpanded, onDismissRequest = { foreignMenuExpanded = false }) {
                        foreignTargets.forEach { lang ->
                            DropdownMenuItem(
                                text = { Text(lang.displayName) },
                                onClick = {
                                    appState.setLiveForeignLanguage(lang)
                                    foreignMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            val audioRouteBadge: @Composable () -> Unit = {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (audioRoute.isHeadsetConnected) {
                        Color(0xFF16A34A).copy(alpha = 0.14f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    modifier = Modifier
                        .height(36.dp)
                        .widthIn(max = 124.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (audioRoute.isHeadsetConnected) Icons.Default.Headset else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = if (audioRoute.isHeadsetConnected) Color(0xFF16A34A) else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = audioRoute.label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (audioRoute.isHeadsetConnected) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (windowState.isCompactCoverScreen || (windowState.usesTwoPane && windowState.widthDp < 840)) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    liveModelPill(Modifier.widthIn(max = 180.dp), false)
                    foreignLangPill()
                    audioRouteBadge()
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    liveModelPill(Modifier.weight(1f), true)
                    foreignLangPill()
                    audioRouteBadge()
                }
            }

            // Row 2: Fixed equal-width 3-mode Simultaneous Interpretation switcher
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val modes = LiveInterpretMode.entries
                modes.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = interpretMode == mode,
                        onClick = { appState.setLiveInterpretMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                        icon = {}
                    ) {
                        Text(
                            text = mode.shortLabel,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
    }

    val displayStageBlock: @Composable (Modifier) -> Unit = { stageModifier ->
        Card(
            modifier = stageModifier,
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
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.GraphicEq, contentDescription = null, tint = statusColor, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = interpretMode.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconButton(
                        onClick = {
                            if (visionEnabled) {
                                appState.setLiveVisionEnabled(false)
                            } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                appState.setLiveVisionEnabled(true)
                            } else {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        }
                    ) {
                        Icon(
                            imageVector = if (visionEnabled) Icons.Default.Videocam else Icons.Default.VideocamOff,
                            contentDescription = "实时镜头",
                            tint = if (visionEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { appState.clearLiveTranscripts() }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "清空字幕")
                    }
                }

                if (visionEnabled) {
                    LiveCameraPreview(
                        enabled = true,
                        onJpegFrame = { jpeg ->
                            if (isRunning) {
                                appState.sendLiveVideoFrame(jpeg)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                }

                val hasContent = transcript.segments.isNotEmpty() ||
                    transcript.activeSourceText.isNotEmpty() ||
                    transcript.activeTranslatedText.isNotEmpty()

                if (!hasContent) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "${interpretMode.subtitle}\n\n点击下方「开始同声传译」即可开始",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else if (interpretMode == LiveInterpretMode.SPEAK_CHINESE_TO_FOREIGN) {
                    // Big-text stage for showing your translated words directly to the listener
                    val latestForeign = transcript.activeTranslatedText.ifBlank {
                        transcript.segments.lastOrNull()?.translatedText.orEmpty()
                    }
                    val latestSource = transcript.activeSourceText.ifBlank {
                        transcript.segments.lastOrNull()?.sourceText.orEmpty()
                    }
                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = latestForeign.ifBlank { "等待你说中文…" },
                                    fontSize = 26.sp,
                                    lineHeight = 34.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                if (latestSource.isNotBlank()) {
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = latestSource,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f)
                                    )
                                }
                            }
                        }

                        if (transcript.segments.size > 1) {
                            LazyColumn(
                                modifier = Modifier.height(76.dp).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(transcript.segments.dropLast(1).takeLast(3), key = { it.id }) { seg ->
                                    Text(
                                        text = seg.translatedText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Scrollable bilingual simultaneous subtitle feed
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(transcript.segments, key = { it.id }) { seg ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                if (seg.sourceText.isNotEmpty()) {
                                    Text(
                                        text = seg.sourceText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (seg.translatedText.isNotEmpty()) {
                                    Text(
                                        text = seg.translatedText,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                        if (transcript.activeSourceText.isNotEmpty() || transcript.activeTranslatedText.isNotEmpty()) {
                            item(key = "active_turn") {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        if (transcript.activeSourceText.isNotEmpty()) {
                                            Text(
                                                text = transcript.activeSourceText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                        if (transcript.activeTranslatedText.isNotEmpty()) {
                                            Text(
                                                text = transcript.activeTranslatedText,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val bottomDockBlock: @Composable () -> Unit = {
        Surface(
            shape = RoundedCornerShape(14.dp),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                LinearProgressIndicator(
                    progress = { inputLevel.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                )

                liveError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = startOrStop,
                        modifier = Modifier.weight(1f),
                        colors = if (isRunning) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        }
                    ) {
                        Icon(
                            imageVector = if (isRunning) Icons.Default.CallEnd else Icons.Default.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (isRunning) "停止同声传译" else "开始同声传译", maxLines = 1)
                    }

                    FilledTonalIconButton(
                        onClick = { appState.toggleMicMute() },
                        enabled = isRunning
                    ) {
                        Icon(
                            if (isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                            contentDescription = "静音麦克风"
                        )
                    }

                    FilledTonalIconButton(
                        onClick = { appState.toggleLiveAudioOutput() }
                    ) {
                        Icon(
                            if (audioOutput) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                            contentDescription = "耳机语音播报开关"
                        )
                    }
                }
            }
        }
    }

    val hPad = if (windowState.isCompactCoverScreen) 10.dp else 14.dp
    when {
        windowState.posture == FoldablePosture.TABLETOP_HORIZONTAL -> {
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .imePadding()
                    .padding(horizontal = hPad, vertical = 8.dp)
            ) {
                displayStageBlock(Modifier.weight(1f).fillMaxWidth())
                Spacer(Modifier.height(windowState.hingeGapDp.coerceAtLeast(16.dp)))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    topControlsBlock()
                    bottomDockBlock()
                }
            }
        }
        windowState.usesTwoPane -> {
            Row(
                modifier = modifier
                    .fillMaxSize()
                    .imePadding()
                    .padding(horizontal = hPad, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(
                    if (windowState.posture == FoldablePosture.BOOK_VERTICAL) windowState.hingeGapDp.coerceAtLeast(16.dp) else 12.dp
                )
            ) {
                Column(
                    modifier = Modifier
                        .weight(0.95f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    topControlsBlock()
                    bottomDockBlock()
                }
                displayStageBlock(Modifier.weight(1.35f).fillMaxHeight())
            }
        }
        else -> {
            // Compact portrait: top wrap-content + flexible weight(1f) stage + pinned wrap-content dock (zero clipping!)
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .imePadding()
                    .padding(horizontal = hPad, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                topControlsBlock()
                displayStageBlock(Modifier.weight(1f).fillMaxWidth())
                bottomDockBlock()
            }
        }
    }
}
