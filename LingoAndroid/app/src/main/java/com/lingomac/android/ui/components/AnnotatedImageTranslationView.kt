package com.lingomac.android.ui.components

import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.lingomac.android.ocr.ImageTranslationOverlayResult
import com.lingomac.android.ocr.LeaderLineMode
import com.lingomac.android.ocr.TranslatedImageBlock
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.min

private val BLOCK_PALETTE = listOf(
    Color(0xFF2563EB),
    Color(0xFF059669),
    Color(0xFFD97706),
    Color(0xFF7C3AED),
    Color(0xFFE11D48),
    Color(0xFF0891B2),
    Color(0xFF4F46E5),
    Color(0xFF0D9488)
)

@Composable
fun AnnotatedImageTranslationView(
    imageBytes: ByteArray,
    overlay: ImageTranslationOverlayResult,
    isSideBySide: Boolean,
    lineMode: LeaderLineMode,
    onLineModeChange: (LeaderLineMode) -> Unit,
    onCopyText: (String) -> Unit,
    showFullscreenButton: Boolean = true,
    onRequestFullscreen: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val imageBitmap = remember(imageBytes) {
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)?.asImageBitmap()
    }
    var selectedBlockId by remember(overlay) { mutableStateOf<String?>(null) }
    val scaleAnim = remember(overlay) { Animatable(1f) }
    val panXAnim = remember(overlay) { Animatable(0f) }
    val panYAnim = remember(overlay) { Animatable(0f) }
    var zoomJob by remember(overlay) { mutableStateOf<Job?>(null) }
    val scale = scaleAnim.value
    val panOffset = Offset(panXAnim.value, panYAnim.value)
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val textMeasurer = rememberTextMeasurer()

    var rootOrigin by remember { mutableStateOf(Offset.Zero) }
    var imagePaneBounds by remember { mutableStateOf<Rect?>(null) }
    var listPaneBounds by remember { mutableStateOf<Rect?>(null) }
    var imagePaneSize by remember { mutableStateOf(Size.Zero) }
    val cardBoundsById = remember(overlay) { mutableStateMapOf<String, Rect>() }

    fun colorForIndex(idx: Int): Color = BLOCK_PALETTE[idx % BLOCK_PALETTE.size]

    fun clampPan(rawX: Float, rawY: Float, targetScale: Float, paneW: Float, paneH: Float): Offset {
        if (targetScale <= 1.01f || paneW <= 0f || paneH <= 0f) return Offset.Zero
        val fitRect = computeFitRect(paneW, paneH, overlay.imageWidth, overlay.imageHeight)
        val maxX = ((fitRect.width * targetScale - paneW) / 2f).coerceAtLeast(0f)
        val maxY = ((fitRect.height * targetScale - paneH) / 2f).coerceAtLeast(0f)
        return Offset(
            x = rawX.coerceIn(-maxX, maxX),
            y = rawY.coerceIn(-maxY, maxY)
        )
    }

    fun animateViewportTo(targetScale: Float, targetPan: Offset) {
        zoomJob?.cancel()
        val spec = tween<Float>(durationMillis = 260, easing = FastOutSlowInEasing)
        zoomJob = coroutineScope.launch {
            launch { scaleAnim.animateTo(targetScale, animationSpec = spec) }
            launch { panXAnim.animateTo(targetPan.x, animationSpec = spec) }
            launch { panYAnim.animateTo(targetPan.y, animationSpec = spec) }
        }
    }

    fun resetViewport() {
        animateViewportTo(1f, Offset.Zero)
    }

    fun focusOnBlock(block: TranslatedImageBlock) {
        val paneW = imagePaneSize.width
        val paneH = imagePaneSize.height
        if (paneW <= 0f || paneH <= 0f || overlay.imageWidth <= 0 || overlay.imageHeight <= 0) return
        val fitRect = computeFitRect(paneW, paneH, overlay.imageWidth, overlay.imageHeight)
        val rx = fitRect.width / overlay.imageWidth.toFloat()
        val ry = fitRect.height / overlay.imageHeight.toFloat()
        val baseL = fitRect.left + block.left * rx
        val baseT = fitRect.top + block.top * ry
        val baseR = fitRect.left + block.right * rx
        val baseB = fitRect.top + block.bottom * ry
        val baseW = (baseR - baseL).coerceAtLeast(1f)
        val baseH = (baseB - baseT).coerceAtLeast(1f)
        val baseCx = (baseL + baseR) / 2f
        val baseCy = (baseT + baseB) / 2f

        val fitScaleW = (paneW * 0.65f) / baseW
        val fitScaleH = (paneH * 0.55f) / baseH
        val maxSafeScale = min((paneW * 0.92f) / baseW, (paneH * 0.85f) / baseH)
        val desiredScale = min(fitScaleW, fitScaleH).coerceIn(1.6f, 3.2f)
        val targetScale = min(desiredScale, maxSafeScale.coerceAtLeast(1.15f)).coerceIn(1.15f, 3.2f)

        val rawPanX = -(baseCx - paneW / 2f) * targetScale
        val rawPanY = -(baseCy - paneH / 2f) * targetScale
        val clamped = clampPan(rawPanX, rawPanY, targetScale, paneW, paneH)
        animateViewportTo(targetScale, clamped)
    }

    fun computeTransformedBlockRect(
        block: TranslatedImageBlock,
        paneW: Float,
        paneH: Float
    ): Rect {
        if (paneW <= 0f || paneH <= 0f || overlay.imageWidth <= 0 || overlay.imageHeight <= 0) {
            return Rect.Zero
        }
        val fitRect = computeFitRect(paneW, paneH, overlay.imageWidth, overlay.imageHeight)
        val rx = fitRect.width / overlay.imageWidth.toFloat()
        val ry = fitRect.height / overlay.imageHeight.toFloat()
        val baseL = fitRect.left + block.left * rx
        val baseT = fitRect.top + block.top * ry
        val baseR = fitRect.left + block.right * rx
        val baseB = fitRect.top + block.bottom * ry
        val cx = paneW / 2f
        val cy = paneH / 2f
        return Rect(
            left = (baseL - cx) * scale + cx + panOffset.x,
            top = (baseT - cy) * scale + cy + panOffset.y,
            right = (baseR - cx) * scale + cx + panOffset.x,
            bottom = (baseB - cy) * scale + cy + panOffset.y
        )
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Compact toolbar (36.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(30.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 8.dp)
                ) {
                    Text(
                        text = "已识别 ${overlay.blocks.size} 处",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1
                    )
                }
            }

            Row(
                modifier = Modifier
                    .height(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                LeaderLineMode.entries.forEach { mode ->
                    val selected = lineMode == mode
                    Surface(
                        onClick = { onLineModeChange(mode) },
                        shape = RoundedCornerShape(6.dp),
                        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            if (scale > 1.05f) {
                TextButton(
                    onClick = { resetViewport() },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Icon(Icons.Default.ZoomOutMap, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("重置", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }

            if (showFullscreenButton) {
                IconButton(
                    onClick = onRequestFullscreen,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Default.Fullscreen,
                        contentDescription = "全屏查看",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Shared coordinate root hosting clean original image, separated list, and leader-line overlay
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .onGloballyPositioned { coords ->
                    rootOrigin = coords.positionInRoot()
                }
        ) {
            val imagePane: @Composable (Modifier) -> Unit = { paneModifier ->
                BoxWithConstraints(
                    modifier = paneModifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF0F172A))
                        .onGloballyPositioned { coords ->
                            val pos = coords.positionInRoot() - rootOrigin
                            val size = coords.size.toSize()
                            imagePaneBounds = Rect(pos, size)
                            imagePaneSize = size
                        }
                        .pointerInput(overlay, imagePaneSize) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                zoomJob?.cancel()
                                val newScale = (scaleAnim.value * zoom).coerceIn(1f, 4f)
                                val paneW = imagePaneSize.width
                                val paneH = imagePaneSize.height
                                val clamped = clampPan(
                                    rawX = panXAnim.value + pan.x,
                                    rawY = panYAnim.value + pan.y,
                                    targetScale = newScale,
                                    paneW = paneW,
                                    paneH = paneH
                                )
                                coroutineScope.launch {
                                    scaleAnim.snapTo(newScale)
                                    panXAnim.snapTo(clamped.x)
                                    panYAnim.snapTo(clamped.y)
                                }
                            }
                        }
                        .pointerInput(overlay) {
                            detectTapGestures(
                                onDoubleTap = {
                                    selectedBlockId = null
                                    resetViewport()
                                },
                                onTap = { tap ->
                                    val paneW = imagePaneSize.width
                                    val paneH = imagePaneSize.height
                                    val hitIdx = overlay.blocks.indices
                                        .filter { idx ->
                                            val r = computeTransformedBlockRect(overlay.blocks[idx], paneW, paneH)
                                            r.inflate(4f * density).contains(tap)
                                        }
                                        .minByOrNull { idx ->
                                            val r = computeTransformedBlockRect(overlay.blocks[idx], paneW, paneH)
                                            r.width * r.height
                                        }
                                    if (hitIdx != null) {
                                        val hitBlock = overlay.blocks[hitIdx]
                                        if (selectedBlockId == hitBlock.id) {
                                            selectedBlockId = null
                                            resetViewport()
                                        } else {
                                            selectedBlockId = hitBlock.id
                                            focusOnBlock(hitBlock)
                                            coroutineScope.launch {
                                                listState.animateScrollToItem(hitIdx)
                                            }
                                        }
                                    } else {
                                        selectedBlockId = null
                                        resetViewport()
                                    }
                                }
                            )
                        }
                ) {
                    val paneW = constraints.maxWidth.toFloat()
                    val paneH = constraints.maxHeight.toFloat()
                    val boxModifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = panOffset.x,
                            translationY = panOffset.y
                        )

                    if (imageBitmap != null) {
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = "原图区域",
                            contentScale = ContentScale.Fit,
                            modifier = boxModifier
                        )
                    }

                    // Draw ONLY numbered highlight outlines over the original image (NEVER translated text)
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val badgeSize = 16f * density
                        val badgeRadius = 4f * density
                        val hasSelection = selectedBlockId != null

                        overlay.blocks.forEachIndexed { idx, block ->
                            val r = computeTransformedBlockRect(block, paneW, paneH)
                            if (r.isEmpty || r.right < 0f || r.left > size.width || r.bottom < 0f || r.top > size.height) {
                                return@forEachIndexed
                            }
                            val baseColor = colorForIndex(idx)
                            val isSelected = block.id == selectedBlockId
                            val fillAlpha = when {
                                isSelected -> 0.24f
                                hasSelection -> 0.04f
                                else -> 0.08f
                            }
                            val strokeAlpha = when {
                                isSelected -> 1.0f
                                hasSelection -> 0.35f
                                else -> 0.85f
                            }
                            val strokeW = (if (isSelected) 2.5f else 1.5f) * density

                            drawRoundRect(
                                color = baseColor.copy(alpha = fillAlpha),
                                topLeft = Offset(r.left, r.top),
                                size = Size(r.width.coerceAtLeast(1f), r.height.coerceAtLeast(1f)),
                                cornerRadius = CornerRadius(4f * density, 4f * density)
                            )
                            drawRoundRect(
                                color = baseColor.copy(alpha = strokeAlpha),
                                topLeft = Offset(r.left, r.top),
                                size = Size(r.width.coerceAtLeast(1f), r.height.coerceAtLeast(1f)),
                                cornerRadius = CornerRadius(4f * density, 4f * density),
                                style = Stroke(width = strokeW)
                            )

                            val labelText = "${idx + 1}"
                            val measured = textMeasurer.measure(
                                text = labelText,
                                style = TextStyle(
                                    color = Color.White,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                            val bxW = maxOf(badgeSize, measured.size.width + 6f * density)
                            val bxL = (r.left - 2f * density).coerceIn(0f, (size.width - bxW).coerceAtLeast(0f))
                            val bxT = (r.top - badgeSize * 0.45f).coerceIn(0f, (size.height - badgeSize).coerceAtLeast(0f))

                            drawRoundRect(
                                color = baseColor.copy(alpha = if (hasSelection && !isSelected) 0.55f else 0.96f),
                                topLeft = Offset(bxL, bxT),
                                size = Size(bxW, badgeSize),
                                cornerRadius = CornerRadius(badgeRadius, badgeRadius)
                            )
                            drawText(
                                textLayoutResult = measured,
                                topLeft = Offset(
                                    bxL + (bxW - measured.size.width) / 2f,
                                    bxT + (badgeSize - measured.size.height) / 2f
                                )
                            )
                        }
                    }
                }
            }

            val listPane: @Composable (Modifier) -> Unit = { paneModifier ->
                LazyColumn(
                    state = listState,
                    modifier = paneModifier
                        .onGloballyPositioned { coords ->
                            val pos = coords.positionInRoot() - rootOrigin
                            listPaneBounds = Rect(pos, coords.size.toSize())
                        },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    itemsIndexed(overlay.blocks, key = { _, b -> b.id }) { idx, block ->
                        val accentColor = colorForIndex(idx)
                        val isSelected = block.id == selectedBlockId

                        DisposableEffect(block.id) {
                            onDispose {
                                cardBoundsById.remove(block.id)
                            }
                        }

                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) {
                                    accentColor.copy(alpha = 0.12f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)
                                }
                            ),
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) accentColor else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { coords ->
                                    val pos = coords.positionInRoot() - rootOrigin
                                    cardBoundsById[block.id] = Rect(pos, coords.size.toSize())
                                }
                                .clickable {
                                    if (isSelected) {
                                        selectedBlockId = null
                                        resetViewport()
                                    } else {
                                        selectedBlockId = block.id
                                        focusOnBlock(block)
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(4.dp)
                                        .fillMaxHeight()
                                        .background(accentColor)
                                )
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Surface(
                                            color = accentColor,
                                            shape = RoundedCornerShape(5.dp)
                                        ) {
                                            Text(
                                                text = "${idx + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                            )
                                        }
                                        Spacer(Modifier.weight(1f))
                                        IconButton(
                                            onClick = { onCopyText(block.translatedText) },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.ContentCopy,
                                                contentDescription = "复制译文",
                                                modifier = Modifier.size(15.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    SelectionContainer {
                                        Text(
                                            text = block.translatedText,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Text(
                                        text = block.sourceText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isSideBySide) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.Top
                ) {
                    imagePane(
                        Modifier
                            .weight(0.47f)
                            .fillMaxHeight()
                    )
                    Spacer(Modifier.width(28.dp))
                    listPane(
                        Modifier
                            .weight(0.53f)
                            .fillMaxHeight()
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    imagePane(
                        Modifier
                            .fillMaxWidth()
                            .weight(0.45f)
                    )
                    Spacer(Modifier.height(20.dp))
                    listPane(
                        Modifier
                            .fillMaxWidth()
                            .weight(0.55f)
                    )
                }
            }

            // Smooth Bézier leader-line overlay (non-interactive; touches pass straight through)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val imgBounds = imagePaneBounds ?: return@Canvas
                val lstBounds = listPaneBounds ?: return@Canvas
                if (imgBounds.isEmpty || lstBounds.isEmpty || imagePaneSize.width <= 0f || imagePaneSize.height <= 0f) {
                    return@Canvas
                }
                val hasSelection = selectedBlockId != null

                val indicesToDraw = overlay.blocks.indices
                    .filter { idx ->
                        val block = overlay.blocks[idx]
                        lineMode == LeaderLineMode.ALL_LINES || block.id == selectedBlockId
                    }
                    .sortedBy { idx -> if (overlay.blocks[idx].id == selectedBlockId) 1 else 0 }

                for (idx in indicesToDraw) {
                    val block = overlay.blocks[idx]
                    val cardRect = cardBoundsById[block.id] ?: continue
                    val localBox = computeTransformedBlockRect(block, imagePaneSize.width, imagePaneSize.height)
                    if (localBox.isEmpty) continue

                    val boxRect = Rect(
                        left = imgBounds.left + localBox.left,
                        top = imgBounds.top + localBox.top,
                        right = imgBounds.left + localBox.right,
                        bottom = imgBounds.top + localBox.bottom
                    )
                    if (!boxRect.overlaps(imgBounds)) continue

                    val baseColor = colorForIndex(idx)
                    val isSelected = block.id == selectedBlockId
                    val lineAlpha = when {
                        isSelected -> 0.96f
                        hasSelection -> 0.14f
                        else -> 0.58f
                    }
                    val strokeW = when {
                        isSelected -> 2.6f * density
                        hasSelection -> 1.0f * density
                        else -> 1.6f * density
                    }
                    val dotRadius = (if (isSelected) 4.5f else 3.5f) * density
                    val haloColor = Color.White.copy(alpha = if (isSelected) 0.85f else lineAlpha * 0.65f)

                    val start: Offset
                    val end: Offset
                    val path = Path()

                    if (isSideBySide) {
                        if (cardRect.bottom < lstBounds.top + 2f || cardRect.top > lstBounds.bottom - 2f) {
                            continue
                        }
                        val inset = 2f * density
                        start = Offset(
                            x = boxRect.right.coerceIn(imgBounds.left + inset, imgBounds.right - inset),
                            y = boxRect.center.y.coerceIn(imgBounds.top + inset, imgBounds.bottom - inset)
                        )
                        end = Offset(
                            x = cardRect.left.coerceAtLeast(lstBounds.left),
                            y = cardRect.center.y.coerceIn(lstBounds.top + 4f * density, lstBounds.bottom - 4f * density)
                        )
                        val midX = (imgBounds.right + lstBounds.left) / 2f
                        path.moveTo(start.x, start.y)
                        path.cubicTo(midX, start.y, midX, end.y, end.x, end.y)
                    } else {
                        if (cardRect.top < lstBounds.top - 4f || cardRect.top > lstBounds.bottom - 4f) {
                            continue
                        }
                        val inset = 2f * density
                        start = Offset(
                            x = boxRect.center.x.coerceIn(imgBounds.left + inset, imgBounds.right - inset),
                            y = boxRect.bottom.coerceIn(imgBounds.top + inset, imgBounds.bottom - inset)
                        )
                        end = Offset(
                            x = (cardRect.left + 18f * density).coerceIn(lstBounds.left, lstBounds.right),
                            y = cardRect.top.coerceAtLeast(lstBounds.top)
                        )
                        val stagger = ((idx % 5) - 2) * 2.5f * density
                        val gutterY = (imgBounds.bottom + lstBounds.top) / 2f + stagger
                        path.moveTo(start.x, start.y)
                        path.cubicTo(start.x, gutterY, end.x, gutterY, end.x, end.y)
                    }

                    // Subtle white halo underneath for crisp contrast across image/card backgrounds
                    drawPath(
                        path = path,
                        color = haloColor,
                        style = Stroke(width = strokeW + 2.2f * density, cap = StrokeCap.Round)
                    )
                    drawPath(
                        path = path,
                        color = baseColor.copy(alpha = lineAlpha),
                        style = Stroke(width = strokeW, cap = StrokeCap.Round)
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = if (hasSelection && !isSelected) 0.45f else 0.92f),
                        radius = dotRadius + 1.2f * density,
                        center = start
                    )
                    drawCircle(
                        color = baseColor.copy(alpha = lineAlpha),
                        radius = dotRadius,
                        center = start
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = if (hasSelection && !isSelected) 0.45f else 0.92f),
                        radius = dotRadius + 1.2f * density,
                        center = end
                    )
                    drawCircle(
                        color = baseColor.copy(alpha = lineAlpha),
                        radius = dotRadius,
                        center = end
                    )
                }
            }
        }
    }
}

private fun computeFitRect(boxW: Float, boxH: Float, imgW: Int, imgH: Int): Rect {
    if (boxW <= 0f || boxH <= 0f || imgW <= 0 || imgH <= 0) {
        return Rect.Zero
    }
    val scale = min(boxW / imgW.toFloat(), boxH / imgH.toFloat())
    val drawnW = imgW * scale
    val drawnH = imgH * scale
    val left = (boxW - drawnW) / 2f
    val top = (boxH - drawnH) / 2f
    return Rect(left, top, left + drawnW, top + drawnH)
}
