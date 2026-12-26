package com.lingomac.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.lingomac.android.state.LingoAppState
import com.lingomac.android.ui.adaptive.rememberAdaptiveWindowState
import com.lingomac.android.ui.screens.HistoryScreen
import com.lingomac.android.ui.screens.LiveTranslateScreen
import com.lingomac.android.ui.screens.SettingsScreen
import com.lingomac.android.ui.screens.TranslateScreen
import com.lingomac.android.ui.theme.LingoLogoBadge

enum class LingoDestination(val label: String, val icon: ImageVector) {
    TRANSLATE("翻译", Icons.Default.Translate),
    LIVE("实时", Icons.Default.GraphicEq),
    HISTORY("历史", Icons.Default.History),
    SETTINGS("设置", Icons.Default.Settings)
}

@Composable
fun LingoAppShell(appState: LingoAppState) {
    val windowState = rememberAdaptiveWindowState()
    var activeTab by rememberSaveable { mutableStateOf(LingoDestination.TRANSLATE) }
    val navTick by appState.navigateToTranslateEvent.collectAsState()

    LaunchedEffect(navTick) {
        if (navTick > 0L) {
            activeTab = LingoDestination.TRANSLATE
        }
    }

    val screenContent: @Composable (Modifier) -> Unit = { contentModifier ->
        when (activeTab) {
            LingoDestination.TRANSLATE -> TranslateScreen(appState, windowState, contentModifier)
            LingoDestination.LIVE -> LiveTranslateScreen(appState, windowState, contentModifier)
            LingoDestination.HISTORY -> HistoryScreen(
                appState = appState,
                windowState = windowState,
                onOpenTranslator = { activeTab = LingoDestination.TRANSLATE },
                modifier = contentModifier
            )
            LingoDestination.SETTINGS -> SettingsScreen(appState, windowState, contentModifier)
        }
    }

    if (windowState.usesNavigationRail) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground
        ) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surface,
                    header = {
                        LingoLogoBadge(
                            sizeDp = 30.dp,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    },
                    modifier = Modifier.fillMaxHeight()
                ) {
                    LingoDestination.entries.forEach { dest ->
                        NavigationRailItem(
                            selected = activeTab == dest,
                            onClick = { activeTab = dest },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            label = { Text(dest.label) }
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.End
                            )
                        )
                ) {
                    screenContent(Modifier.fillMaxSize())
                }
            }
        }
    } else {
        val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (!isImeVisible) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        LingoDestination.entries.forEach { dest ->
                            NavigationBarItem(
                                selected = activeTab == dest,
                                onClick = { activeTab = dest },
                                icon = { Icon(dest.icon, contentDescription = dest.label) },
                                label = if (windowState.isCompactCoverScreen) null else {
                                    { Text(dest.label, maxLines = 1) }
                                }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            screenContent(
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            )
        }
    }
}
