package com.lingomac.android.ui.adaptive

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.util.Consumer
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo

enum class WidthTier {
    COMPACT,
    MEDIUM,
    EXPANDED
}

enum class FoldablePosture {
    NORMAL,
    BOOK_VERTICAL,
    TABLETOP_HORIZONTAL
}

data class AdaptiveWindowState(
    val widthTier: WidthTier,
    val widthDp: Int,
    val heightDp: Int,
    val isCompactCoverScreen: Boolean,
    val posture: FoldablePosture,
    val hingeGapDp: Dp
) {
    val usesNavigationRail: Boolean
        get() = widthTier != WidthTier.COMPACT || posture == FoldablePosture.BOOK_VERTICAL

    val usesTwoPane: Boolean
        get() = widthTier != WidthTier.COMPACT || posture == FoldablePosture.BOOK_VERTICAL
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun rememberAdaptiveWindowState(): AdaptiveWindowState {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val config = LocalConfiguration.current
    val density = LocalDensity.current

    var layoutInfo by remember { mutableStateOf<WindowLayoutInfo?>(null) }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.LaunchedEffect(activity, lifecycleOwner) {
        if (activity != null) {
            WindowInfoTracker.getOrCreate(activity)
                .windowLayoutInfo(activity)
                .collect { info ->
                    layoutInfo = info
                }
        }
    }

    val widthDp = config.screenWidthDp
    val heightDp = config.screenHeightDp
    val widthTier = when {
        widthDp >= 840 -> WidthTier.EXPANDED
        widthDp >= 600 -> WidthTier.MEDIUM
        else -> WidthTier.COMPACT
    }
    val isCompactCover = widthDp <= 360 || (widthDp < 600 && heightDp < 520)

    val foldingFeature = layoutInfo?.displayFeatures?.filterIsInstance<FoldingFeature>()?.firstOrNull()
    val posture = when {
        foldingFeature == null -> FoldablePosture.NORMAL
        foldingFeature.state == FoldingFeature.State.HALF_OPENED &&
            foldingFeature.orientation == FoldingFeature.Orientation.HORIZONTAL -> FoldablePosture.TABLETOP_HORIZONTAL
        foldingFeature.orientation == FoldingFeature.Orientation.VERTICAL &&
            foldingFeature.isSeparating -> FoldablePosture.BOOK_VERTICAL
        else -> FoldablePosture.NORMAL
    }

    val hingeGapDp = if (foldingFeature != null) {
        val rawPx = if (foldingFeature.orientation == FoldingFeature.Orientation.HORIZONTAL) {
            foldingFeature.bounds.height()
        } else {
            foldingFeature.bounds.width()
        }
        with(density) { rawPx.toDp().coerceAtLeast(16.dp) }
    } else {
        0.dp
    }

    return AdaptiveWindowState(
        widthTier = widthTier,
        widthDp = widthDp,
        heightDp = heightDp,
        isCompactCoverScreen = isCompactCover,
        posture = posture,
        hingeGapDp = hingeGapDp
    )
}

@Composable
fun AdaptiveSplitPane(
    windowState: AdaptiveWindowState,
    firstPane: @Composable () -> Unit,
    secondPane: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    flipFirstInTabletop: Boolean = false,
    firstWeight: Float = 1f,
    secondWeight: Float = 1f
) {
    when {
        windowState.posture == FoldablePosture.TABLETOP_HORIZONTAL -> {
            Column(modifier = modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(firstWeight)
                        .fillMaxWidth()
                        .let { if (flipFirstInTabletop) it.rotate(180f) else it }
                ) {
                    firstPane()
                }
                Spacer(modifier = Modifier.height(windowState.hingeGapDp.coerceAtLeast(16.dp)))
                Box(
                    modifier = Modifier
                        .weight(secondWeight)
                        .fillMaxWidth()
                ) {
                    secondPane()
                }
            }
        }
        windowState.posture == FoldablePosture.BOOK_VERTICAL -> {
            Row(modifier = modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(firstWeight)
                        .fillMaxHeight()
                ) {
                    firstPane()
                }
                Spacer(modifier = Modifier.width(windowState.hingeGapDp.coerceAtLeast(16.dp)))
                Box(
                    modifier = Modifier
                        .weight(secondWeight)
                        .fillMaxHeight()
                ) {
                    secondPane()
                }
            }
        }
        windowState.usesTwoPane -> {
            Row(
                modifier = modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(firstWeight)
                        .fillMaxHeight()
                ) {
                    firstPane()
                }
                Box(
                    modifier = Modifier
                        .weight(secondWeight)
                        .fillMaxHeight()
                ) {
                    secondPane()
                }
            }
        }
        else -> {
            Column(
                modifier = modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(firstWeight)
                        .fillMaxWidth()
                ) {
                    firstPane()
                }
                Box(
                    modifier = Modifier
                        .weight(secondWeight)
                        .fillMaxWidth()
                ) {
                    secondPane()
                }
            }
        }
    }
}
