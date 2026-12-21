package com.lingomac.android.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lingomac.android.state.LingoAppState
import com.lingomac.android.ui.adaptive.AdaptiveSplitPane
import com.lingomac.android.ui.adaptive.AdaptiveWindowState
import com.lingomac.core.models.TranslationHistoryItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    appState: LingoAppState,
    windowState: AdaptiveWindowState,
    onOpenTranslator: () -> Unit,
    modifier: Modifier = Modifier
) {
    val history by appState.history.collectAsState()
    val clipboard = LocalClipboardManager.current

    var query by remember { mutableStateOf("") }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var showClearDialog by remember { mutableStateOf(false) }

    val filtered = remember(history, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) history else history.filter {
            it.sourceText.lowercase().contains(q) ||
                it.translatedText.lowercase().contains(q) ||
                it.modelName.lowercase().contains(q)
        }
    }
    val selected = remember(filtered, selectedId) {
        filtered.firstOrNull { it.id == selectedId } ?: filtered.firstOrNull()
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清空翻译历史") },
            text = { Text("确定要清空全部本地翻译历史记录吗？此操作无法撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        appState.clearHistory()
                        selectedId = null
                        showClearDialog = false
                    }
                ) {
                    Text("清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text("搜索原文、译文或模型…") }
            )
            IconButton(
                enabled = history.isNotEmpty(),
                onClick = { showClearDialog = true }
            ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "清空历史")
            }
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (history.isEmpty()) "暂无翻译历史" else "未找到匹配记录",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            return@Column
        }

        val listContent: @Composable () -> Unit = {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.id }) { item ->
                    val isSelected = selected?.id == item.id && windowState.usesTwoPane
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (windowState.usesTwoPane) {
                                    selectedId = item.id
                                } else {
                                    appState.loadHistoryIntoTranslator(item)
                                    onOpenTranslator()
                                }
                            },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.surface
                            }
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "${item.kind.name} · ${item.targetLang.displayName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = formatTime(item.timestampEpochMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = item.sourceText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = item.translatedText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            if (!windowState.usesTwoPane) {
                                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                    IconButton(onClick = { clipboard.setText(AnnotatedString(item.translatedText)) }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "复制")
                                    }
                                    IconButton(
                                        onClick = {
                                            appState.loadHistoryIntoTranslator(item)
                                            onOpenTranslator()
                                        }
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "回填翻译")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (windowState.usesTwoPane) {
            AdaptiveSplitPane(
                windowState = windowState,
                modifier = Modifier.weight(1f),
                firstPane = listContent,
                secondPane = {
                    val item = selected
                    if (item == null) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("请选择一条历史记录")
                        }
                    } else {
                        HistoryDetailPane(
                            item = item,
                            onCopy = { clipboard.setText(AnnotatedString(item.translatedText)) },
                            onLoad = {
                                appState.loadHistoryIntoTranslator(item)
                                onOpenTranslator()
                            }
                        )
                    }
                }
            )
        } else {
            Box(modifier = Modifier.weight(1f)) {
                listContent()
            }
        }
    }
}

@Composable
private fun HistoryDetailPane(
    item: TranslationHistoryItem,
    onCopy: () -> Unit,
    onLoad: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxSize(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("详情", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onCopy) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "复制译文")
                }
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = onLoad) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "载入翻译页")
                }
            }
            Text("模型：${item.modelName} · ${formatTime(item.timestampEpochMs)}", style = MaterialTheme.typography.labelSmall)
            Text("原文", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(item.sourceText, style = MaterialTheme.typography.bodyMedium)
            Text("译文", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(item.translatedText, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

private fun formatTime(epochMs: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
