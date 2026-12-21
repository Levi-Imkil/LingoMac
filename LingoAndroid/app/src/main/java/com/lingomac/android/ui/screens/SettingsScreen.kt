package com.lingomac.android.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lingomac.android.state.LingoAppState
import com.lingomac.android.state.UpdateUiState
import com.lingomac.android.system.FloatingOverlayService
import com.lingomac.android.ui.adaptive.AdaptiveWindowState
import com.lingomac.android.ui.adaptive.FoldablePosture
import com.lingomac.android.ui.theme.LingoLogoBadge
import com.lingomac.android.update.ApkUpdateInstaller
import com.lingomac.core.models.AppVersion
import com.lingomac.core.models.LiveProtocolType
import com.lingomac.core.models.LiveProviderPreset
import com.lingomac.core.models.LiveProviderProfile
import com.lingomac.core.models.OCRLanguagePreset
import com.lingomac.core.models.ProviderPreset
import com.lingomac.core.models.ProviderProfile
import com.lingomac.core.models.ScreenshotMode
import com.lingomac.core.models.TargetLanguage
import com.lingomac.core.models.TranslationStyle
import com.lingomac.core.models.UpdateCheckInterval
import com.lingomac.core.models.sanitizeApiKey
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class SettingsSection(val title: String) {
    MODELS("模型"),
    LIVE("实时"),
    TRANSLATION("翻译"),
    ABOUT("关于")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    appState: LingoAppState,
    windowState: AdaptiveWindowState,
    modifier: Modifier = Modifier
) {
    var section by remember { mutableStateOf(SettingsSection.MODELS) }

    Column(modifier = modifier.fillMaxSize()) {
        // Fixed non-scrollable equal-width 4-tab bar
        PrimaryTabRow(
            selectedTabIndex = section.ordinal,
            modifier = Modifier.fillMaxWidth()
        ) {
            SettingsSection.entries.forEach { item ->
                Tab(
                    selected = section == item,
                    onClick = { section = item },
                    text = {
                        Text(
                            text = item.title,
                            maxLines = 1,
                            softWrap = false,
                            fontWeight = if (section == item) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            when (section) {
                SettingsSection.MODELS -> ModelsSection(appState, windowState)
                SettingsSection.LIVE -> LiveModelsSection(appState, windowState)
                SettingsSection.TRANSLATION -> TranslationSection(appState)
                SettingsSection.ABOUT -> SystemAndAboutSection(appState)
            }
        }
    }
}

@Composable
private fun ModelsSection(appState: LingoAppState, windowState: AdaptiveWindowState) {
    val settings by appState.settings.collectAsState()
    var editingProfileId by remember { mutableStateOf<String?>(null) }
    var presetMenuExpanded by remember { mutableStateOf(false) }

    val selected = settings.profiles.firstOrNull { it.id == editingProfileId }
        ?: if (windowState.usesTwoPane) settings.activeProfile else null

    val listPane: @Composable (Modifier) -> Unit = { listModifier ->
        Column(
            modifier = listModifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("模型配置列表", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Box {
                    OutlinedButton(onClick = { presetMenuExpanded = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("添加")
                    }
                    DropdownMenu(expanded = presetMenuExpanded, onDismissRequest = { presetMenuExpanded = false }) {
                        ProviderPreset.entries.forEach { preset ->
                            DropdownMenuItem(
                                text = { Text(preset.displayName) },
                                onClick = {
                                    val created = appState.addProviderPreset(preset)
                                    editingProfileId = created.id
                                    presetMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            settings.profiles.forEach { profile ->
                val isDefault = settings.activeProfileID == profile.id
                val hasKey = appState.apiKey(profile.id).isNotBlank() || !profile.requiresAPIKey
                val isSelected = selected?.id == profile.id && windowState.usesTwoPane
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingProfileId = profile.id },
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(profile.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (isDefault) {
                                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(6.dp)) {
                                        Text("默认", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                                    }
                                }
                            }
                            Text(profile.model, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = "${profile.providerType.displayName} · " + if (hasKey) "已就绪" else "未填 Key",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hasKey) Color(0xFF16A34A) else MaterialTheme.colorScheme.error
                            )
                        }
                        if (!isDefault) {
                            TextButton(onClick = { appState.selectActiveProfile(profile.id) }) {
                                Text("设为默认")
                            }
                        } else {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        }
                        Icon(Icons.Default.Edit, contentDescription = "编辑", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (windowState.usesTwoPane) {
        val gap = if (windowState.posture == FoldablePosture.BOOK_VERTICAL) windowState.hingeGapDp.coerceAtLeast(16.dp) else 14.dp
        Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            listPane(Modifier.weight(0.95f).fillMaxHeight())
            if (selected != null) {
                ModelProfileEditor(
                    appState = appState,
                    profile = selected,
                    showBackButton = false,
                    onBack = { editingProfileId = null },
                    modifier = Modifier.weight(1.25f).fillMaxHeight()
                )
            }
        }
    } else if (editingProfileId != null && selected != null) {
        ModelProfileEditor(
            appState = appState,
            profile = selected,
            showBackButton = true,
            onBack = { editingProfileId = null },
            modifier = Modifier.fillMaxSize()
        )
    } else {
        listPane(Modifier.fillMaxSize())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelProfileEditor(
    appState: LingoAppState,
    profile: ProviderProfile,
    showBackButton: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by appState.settings.collectAsState()
    val scope = rememberCoroutineScope()
    var editingKey by remember(profile.id) { mutableStateOf(appState.apiKey(profile.id)) }
    var testResult by remember(profile.id) { mutableStateOf<String?>(null) }
    var isTesting by remember(profile.id) { mutableStateOf(false) }

    val update: ((ProviderProfile) -> ProviderProfile) -> Unit = { fn ->
        val updatedList = settings.profiles.map { if (it.id == profile.id) fn(it) else it }
        appState.persistSettings(settings.copy(profiles = updatedList))
    }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showBackButton) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("返回列表")
                }
                Spacer(Modifier.weight(1f))
                Text("编辑模型", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("基础信息", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(
                    value = profile.name,
                    onValueChange = { v -> update { it.copy(name = v) } },
                    label = { Text("配置名称") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = profile.baseURL,
                    onValueChange = { v -> update { it.copy(baseURL = v) } },
                    label = { Text("Base URL（支持局域网 / Tailscale / Ollama）") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = profile.model,
                    onValueChange = { v -> update { it.copy(model = v) } },
                    label = { Text("模型名称 (Model)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("鉴权与能力", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(
                    value = editingKey,
                    onValueChange = { key ->
                        val cleaned = sanitizeApiKey(key)
                        editingKey = cleaned
                        appState.saveAPIKey(cleaned, profile.id)
                    },
                    label = { Text("API Key（Android Keystore 加密存储）") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                SwitchRow("支持多模态识图 (Vision)", profile.supportsVision) { v -> update { it.copy(supportsVision = v) } }
                HorizontalDivider()
                SwitchRow("需要 API Key 鉴权", profile.requiresAPIKey) { v -> update { it.copy(requiresAPIKey = v) } }
                HorizontalDivider()
                SwitchRow("开启深度思考 (Thinking)", profile.enableThinking) { v -> update { it.copy(enableThinking = v) } }
                HorizontalDivider()
                Text("Temperature: ${"%.2f".format(profile.temperature)}", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = profile.temperature.toFloat(),
                    onValueChange = { v -> update { it.copy(temperature = v.toDouble()) } },
                    valueRange = 0f..1f
                )
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                enabled = settings.activeProfileID != profile.id,
                onClick = { appState.selectActiveProfile(profile.id) }
            ) {
                Text(if (settings.activeProfileID == profile.id) "当前默认模型" else "设为默认模型")
            }
            OutlinedButton(
                enabled = !isTesting,
                onClick = {
                    isTesting = true
                    testResult = null
                    scope.launch {
                        val res = appState.testProviderConnection(profile, editingKey)
                        isTesting = false
                        testResult = res.fold(
                            onSuccess = { "✓ 连接成功：$it" },
                            onFailure = { "✗ ${it.message}" }
                        )
                    }
                }
            ) {
                if (isTesting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("测试连接")
                }
            }
            if (settings.profiles.size > 1) {
                IconButton(onClick = {
                    appState.deleteProviderProfile(profile.id)
                    onBack()
                }) {
                    Icon(Icons.Default.Delete, contentDescription = "删除配置", tint = MaterialTheme.colorScheme.error)
                }
            }
        }

        testResult?.let { msg ->
            Text(
                text = msg,
                color = if (msg.startsWith("✓")) Color(0xFF16A34A) else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun LiveModelsSection(appState: LingoAppState, windowState: AdaptiveWindowState) {
    val settings by appState.settings.collectAsState()
    var editingLiveId by remember { mutableStateOf<String?>(null) }
    var presetMenuExpanded by remember { mutableStateOf(false) }

    val selected = settings.liveProfiles.firstOrNull { it.id == editingLiveId }
        ?: if (windowState.usesTwoPane) settings.activeLiveProfile else null

    val listPane: @Composable (Modifier) -> Unit = { listModifier ->
        Column(
            modifier = listModifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Live 同传模型", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Box {
                    OutlinedButton(onClick = { presetMenuExpanded = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("添加")
                    }
                    DropdownMenu(expanded = presetMenuExpanded, onDismissRequest = { presetMenuExpanded = false }) {
                        LiveProviderPreset.entries.forEach { preset ->
                            DropdownMenuItem(
                                text = { Text(preset.displayName) },
                                onClick = {
                                    val created = appState.addLivePreset(preset)
                                    editingLiveId = created.id
                                    presetMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            settings.liveProfiles.forEach { profile ->
                val isDefault = settings.activeLiveProfileID == profile.id
                val hasKey = appState.apiKey(profile.id).isNotBlank() || !profile.requiresAPIKey
                val isSelected = selected?.id == profile.id && windowState.usesTwoPane
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingLiveId = profile.id },
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(profile.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (isDefault) {
                                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(6.dp)) {
                                        Text("默认", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                                    }
                                }
                            }
                            Text(profile.model, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = "${profile.protocolType.displayName} · " + if (hasKey) "已就绪" else "未填 Key",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hasKey) Color(0xFF16A34A) else MaterialTheme.colorScheme.error
                            )
                        }
                        if (!isDefault) {
                            TextButton(onClick = { appState.selectActiveLiveProfile(profile.id) }) {
                                Text("设为默认")
                            }
                        } else {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        }
                        Icon(Icons.Default.Edit, contentDescription = "编辑", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    if (windowState.usesTwoPane) {
        val gap = if (windowState.posture == FoldablePosture.BOOK_VERTICAL) windowState.hingeGapDp.coerceAtLeast(16.dp) else 14.dp
        Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            listPane(Modifier.weight(0.95f).fillMaxHeight())
            if (selected != null) {
                LiveProfileEditor(
                    appState = appState,
                    profile = selected,
                    showBackButton = false,
                    onBack = { editingLiveId = null },
                    modifier = Modifier.weight(1.25f).fillMaxHeight()
                )
            }
        }
    } else if (editingLiveId != null && selected != null) {
        LiveProfileEditor(
            appState = appState,
            profile = selected,
            showBackButton = true,
            onBack = { editingLiveId = null },
            modifier = Modifier.fillMaxSize()
        )
    } else {
        listPane(Modifier.fillMaxSize())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveProfileEditor(
    appState: LingoAppState,
    profile: LiveProviderProfile,
    showBackButton: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings by appState.settings.collectAsState()
    val scope = rememberCoroutineScope()
    var editingKey by remember(profile.id) { mutableStateOf(appState.apiKey(profile.id)) }
    var testResult by remember(profile.id) { mutableStateOf<String?>(null) }
    var isTesting by remember(profile.id) { mutableStateOf(false) }

    val update: ((LiveProviderProfile) -> LiveProviderProfile) -> Unit = { fn ->
        val updatedList = settings.liveProfiles.map { if (it.id == profile.id) fn(it) else it }
        appState.persistSettings(settings.copy(liveProfiles = updatedList))
    }

    val recommendedModels = remember(profile.protocolType) {
        if (profile.protocolType == LiveProtocolType.GEMINI_LIVE) {
            LiveProviderProfile.RECOMMENDED_GEMINI_MODELS
        } else {
            LiveProviderProfile.RECOMMENDED_OPENAI_MODELS
        }
    }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showBackButton) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("返回列表")
                }
                Spacer(Modifier.weight(1f))
                Text("编辑 Live 模型", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "连接参数",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            val defaultUrl = LiveProviderProfile.defaultWebSocketURL(profile.protocolType)
                            update { it.copy(websocketURL = defaultUrl) }
                        }
                    ) {
                        Text("填入官方默认地址", style = MaterialTheme.typography.labelMedium)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LiveProtocolType.entries.forEach { type ->
                        val shortTitle = if (type == LiveProtocolType.GEMINI_LIVE) {
                            "Gemini Live"
                        } else {
                            "OpenAI Realtime 兼容"
                        }
                        FilterChip(
                            selected = profile.protocolType == type,
                            onClick = {
                                if (profile.protocolType != type) {
                                    val oldDefaultUrl = LiveProviderProfile.defaultWebSocketURL(profile.protocolType)
                                    val oldDefaultModel = LiveProviderProfile.defaultModel(profile.protocolType)
                                    update { cur ->
                                        val nextUrl = if (cur.websocketURL.isBlank() || cur.websocketURL.trim() == oldDefaultUrl) {
                                            LiveProviderProfile.defaultWebSocketURL(type)
                                        } else {
                                            cur.websocketURL
                                        }
                                        val nextModel = if (cur.model.isBlank() || cur.model.trim() == oldDefaultModel) {
                                            LiveProviderProfile.defaultModel(type)
                                        } else {
                                            cur.model
                                        }
                                        cur.copy(protocolType = type, websocketURL = nextUrl, model = nextModel)
                                    }
                                    testResult = null
                                }
                            },
                            label = { Text(shortTitle, maxLines = 1) }
                        )
                    }
                }
                OutlinedTextField(
                    value = profile.name,
                    onValueChange = { v -> update { it.copy(name = v) } },
                    label = { Text("配置名称") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = profile.websocketURL,
                    onValueChange = { v -> update { it.copy(websocketURL = v) } },
                    label = { Text("WebSocket 地址 (wss://...)") },
                    supportingText = {
                        Text(
                            if (profile.protocolType == LiveProtocolType.GEMINI_LIVE) {
                                "支持 wss:// 或 AI Studio https://generativelanguage.googleapis.com/v1beta 自动规整"
                            } else {
                                "支持 wss:// 或 https://.../v1 自动补全 /realtime"
                            }
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = profile.model,
                    onValueChange = { v -> update { it.copy(model = v) } },
                    label = { Text("Live 模型 ID") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    recommendedModels.forEach { modelId ->
                        val isSelected = profile.model.trim() == modelId ||
                            profile.model.trim() == modelId.removePrefix("models/")
                        FilterChip(
                            selected = isSelected,
                            onClick = { update { it.copy(model = modelId) } },
                            label = {
                                Text(
                                    text = modelId.removePrefix("models/"),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                        )
                    }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("鉴权与语音", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(
                    value = editingKey,
                    onValueChange = { key ->
                        val cleaned = sanitizeApiKey(key)
                        editingKey = cleaned
                        appState.saveAPIKey(cleaned, profile.id)
                    },
                    label = { Text("Live API Key（Keystore 加密存储）") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                SwitchRow("需要 API Key 鉴权", profile.requiresAPIKey) { v ->
                    update { it.copy(requiresAPIKey = v) }
                }
                HorizontalDivider()
                OutlinedTextField(
                    value = profile.voiceName,
                    onValueChange = { v -> update { it.copy(voiceName = v) } },
                    label = { Text("耳机播报音色 (Voice)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                SwitchRow("默认开启耳机语音播报", profile.responseAudioEnabled) { v ->
                    update { it.copy(responseAudioEnabled = v) }
                }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                enabled = settings.activeLiveProfileID != profile.id,
                onClick = { appState.selectActiveLiveProfile(profile.id) }
            ) {
                Text(if (settings.activeLiveProfileID == profile.id) "当前默认 Live" else "设为默认 Live")
            }
            OutlinedButton(
                enabled = !isTesting,
                onClick = {
                    isTesting = true
                    testResult = null
                    scope.launch {
                        val res = appState.testLiveConnection(profile, editingKey)
                        isTesting = false
                        testResult = res.fold(
                            onSuccess = { "✓ $it" },
                            onFailure = { "✗ ${it.message ?: "连接失败"}" }
                        )
                    }
                }
            ) {
                if (isTesting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("测试连接")
                }
            }
            if (settings.liveProfiles.size > 1) {
                IconButton(onClick = {
                    appState.deleteLiveProfile(profile.id)
                    onBack()
                }) {
                    Icon(Icons.Default.Delete, contentDescription = "删除配置", tint = MaterialTheme.colorScheme.error)
                }
            }
        }

        testResult?.let { msg ->
            SelectionContainer {
                Text(
                    text = msg,
                    color = if (msg.startsWith("✓")) Color(0xFF16A34A) else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranslationSection(appState: LingoAppState) {
    val settings by appState.settings.collectAsState()
    val foreignTargets = remember {
        TargetLanguage.selectableTargets.filter { it != TargetLanguage.ZH_HANS && it != TargetLanguage.ZH_HANT }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("自动互译策略", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "默认将所有自动检测到的外文翻译为简体中文。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SwitchRow("输入中文时自动翻译为外文", settings.autoChineseToEnglish) { v ->
                    appState.persistSettings(settings.copy(autoChineseToEnglish = v))
                }
                if (settings.autoChineseToEnglish) {
                    Text("中文默认译为：", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        foreignTargets.forEach { lang ->
                            FilterChip(
                                selected = settings.chineseTargetLanguage == lang,
                                onClick = { appState.setChineseTargetLanguage(lang) },
                                label = { Text(lang.displayName) }
                            )
                        }
                    }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("翻译风格", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TranslationStyle.entries.forEach { style ->
                        FilterChip(
                            selected = settings.translationStyle == style,
                            onClick = { appState.persistSettings(settings.copy(translationStyle = style)) },
                            label = { Text(style.displayName) }
                        )
                    }
                }
                if (settings.translationStyle == TranslationStyle.CUSTOM) {
                    OutlinedTextField(
                        value = settings.customSystemPrompt,
                        onValueChange = { appState.persistSettings(settings.copy(customSystemPrompt = it)) },
                        label = { Text("自定义 System Prompt（支持 {{target_language}}）") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3
                    )
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("截图与离线 OCR", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ScreenshotMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.screenshotMode == mode,
                            onClick = { appState.persistSettings(settings.copy(screenshotMode = mode)) },
                            label = { Text(mode.displayName) }
                        )
                    }
                }
                Text("视觉大模型上传最大边长（本地 OCR 自动使用原图高清识别）", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1024, 1280, 1600, 2048).forEach { dim ->
                        FilterChip(
                            selected = settings.screenshotMaxDimension == dim,
                            onClick = { appState.persistSettings(settings.copy(screenshotMaxDimension = dim)) },
                            label = { Text("${dim}px") }
                        )
                    }
                }
                Text("离线 OCR 语种预设", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OCRLanguagePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = settings.ocrLanguagePreset == preset,
                            onClick = { appState.persistSettings(settings.copy(ocrLanguagePreset = preset)) },
                            label = { Text(preset.displayName) }
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SystemAndAboutSection(appState: LingoAppState) {
    val context = LocalContext.current
    val settings by appState.settings.collectAsState()
    val updateUi by appState.updateUi.collectAsState()
    var repoText by remember(settings.updateRepository) { mutableStateOf(settings.updateRepository) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("系统集成", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                SwitchRow("启用全局悬浮球（单击截屏翻译，长按打开主窗）", settings.floatingOverlayEnabled) { enabled ->
                    if (enabled) {
                        if (Settings.canDrawOverlays(context)) {
                            appState.persistSettings(settings.copy(floatingOverlayEnabled = true))
                            FloatingOverlayService.start(context)
                        } else {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                            context.startActivity(intent)
                        }
                    } else {
                        appState.persistSettings(settings.copy(floatingOverlayEnabled = false))
                        FloatingOverlayService.stop(context)
                    }
                }
                SwitchRow("开机自动启动悬浮球（需开启悬浮球）", settings.launchAtBoot) { v ->
                    appState.persistSettings(settings.copy(launchAtBoot = v))
                }
                Text(
                    "已注册系统划词（选中文本 → Lingo 翻译）、系统分享与下拉快捷磁贴「Lingo 截屏翻译」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SwitchRow("自动定时检查 GitHub 更新", settings.autoCheckUpdates) { v ->
                    appState.persistSettings(settings.copy(autoCheckUpdates = v))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    UpdateCheckInterval.entries.forEach { interval ->
                        FilterChip(
                            selected = settings.updateCheckInterval == interval,
                            enabled = settings.autoCheckUpdates,
                            onClick = { appState.persistSettings(settings.copy(updateCheckInterval = interval)) },
                            label = { Text(interval.displayName) }
                        )
                    }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("关于 Lingo", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LingoLogoBadge(sizeDp = 42.dp)
                    Column {
                        Text("Lingo v${AppVersion.CURRENT_STRING}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Android 原生大模型翻译 · 耳机实时同传 · 全分辨率与折叠屏适配",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                OutlinedTextField(
                    value = repoText,
                    onValueChange = { repoText = it },
                    label = { Text("GitHub 仓库") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = {
                            appState.persistSettings(settings.copy(updateRepository = repoText.trim()))
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = "保存仓库")
                        }
                    }
                )

                Text(
                    text = settings.lastUpdateCheckAtEpochMs?.let {
                        "上次检查：${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(it))}"
                    } ?: "上次检查：尚未检查",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(
                    enabled = updateUi !is UpdateUiState.Checking && updateUi !is UpdateUiState.Downloading,
                    onClick = { appState.checkForUpdates() }
                ) {
                    if (updateUi is UpdateUiState.Checking) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        Text("立即检查更新")
                    }
                }

                when (val u = updateUi) {
                    is UpdateUiState.Idle -> Unit
                    is UpdateUiState.Checking -> Text("正在连接 GitHub API…", style = MaterialTheme.typography.bodySmall)
                    is UpdateUiState.UpToDate -> Text("✓ 当前已是最新版本 (v${AppVersion.CURRENT_STRING})", color = Color(0xFF16A34A), style = MaterialTheme.typography.bodySmall)
                    is UpdateUiState.Available -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("发现新版本 ${u.release.tagName}（来源：${u.release.source.displayName}）", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (u.release.apkAsset != null) {
                                    Button(onClick = { appState.downloadAndInstallUpdate(u.release) }) {
                                        Text("下载并安装 APK")
                                    }
                                }
                                OutlinedButton(onClick = {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(u.release.htmlURL))
                                        .apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                                    context.startActivity(intent)
                                }) {
                                    Text("前往发布页")
                                }
                            }
                        }
                    }
                    is UpdateUiState.Downloading -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("正在下载 ${u.release.tagName}：${(u.progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                            LinearProgressIndicator(progress = { u.progress.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    is UpdateUiState.Downloaded -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("✓ 下载完成，准备安装", color = Color(0xFF16A34A), style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = { ApkUpdateInstaller.launchInstaller(context, u.apkFile) }) {
                                Text("重新拉起安装")
                            }
                        }
                    }
                    is UpdateUiState.Failed -> Text("✗ ${u.message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
