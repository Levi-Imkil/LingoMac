package com.lingomac.android.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import com.lingomac.core.engine.LanguageDetector
import com.lingomac.core.engine.TranslationEngine
import com.lingomac.core.models.BatchTranslationItem
import com.lingomac.core.models.OCRLanguagePreset
import com.lingomac.core.models.ScreenshotMode
import com.lingomac.core.models.TargetLanguage
import com.lingomac.core.models.TranslationEntryKind
import com.lingomac.core.models.VisionBlockHint

class InImageTranslator(
    private val ocrService: OfflineOcrService,
    private val engine: TranslationEngine,
    private val detector: LanguageDetector = LanguageDetector()
) {
    suspend fun translateBitmap(
        bitmap: Bitmap,
        preset: OCRLanguagePreset,
        requestedTarget: TargetLanguage = TargetLanguage.AUTO,
        recordKind: TranslationEntryKind = TranslationEntryKind.SCREENSHOT_OCR,
        filterSystemBars: Boolean = false,
        allowVisionRefine: Boolean = false,
        sourceLanguageHint: TargetLanguage = TargetLanguage.AUTO
    ): ImageTranslationOverlayResult? {
        val rawBlocks = ocrService.recognizeBlocks(
            bitmap = bitmap,
            preset = preset,
            filterSystemBars = filterSystemBars,
            sourceLanguageHint = sourceLanguageHint
        )

        val settings = engine.currentSettings()
        val (detected, effectiveTarget) = if (rawBlocks.isNotEmpty()) {
            detector.resolveImageTargetLanguage(
                blocks = rawBlocks.map { it.text },
                requestedTarget = requestedTarget,
                defaultTarget = settings.defaultTargetLanguage,
                autoChineseToEnglish = settings.autoChineseToEnglish,
                chineseTargetLanguage = settings.chineseTargetLanguage,
                sourceLanguageHint = sourceLanguageHint
            )
        } else {
            val fallback = when {
                requestedTarget != TargetLanguage.AUTO -> requestedTarget
                sourceLanguageHint != TargetLanguage.AUTO ->
                    if (settings.defaultTargetLanguage == TargetLanguage.ZH_HANT) TargetLanguage.ZH_HANT else TargetLanguage.ZH_HANS
                settings.defaultTargetLanguage == TargetLanguage.AUTO -> TargetLanguage.ZH_HANS
                else -> settings.defaultTargetLanguage
            }
            sourceLanguageHint.takeIf { it != TargetLanguage.AUTO } to fallback
        }

        val blocksToTranslate = when {
            rawBlocks.isEmpty() -> emptyList()
            requestedTarget == TargetLanguage.AUTO &&
                sourceLanguageHint == TargetLanguage.AUTO &&
                rawBlocks.size >= 2 -> {
                val filtered = rawBlocks.filterNot { detector.shouldSkipBlockForTarget(it.text, effectiveTarget) }
                filtered.ifEmpty { rawBlocks }
            }
            else -> rawBlocks
        }

        val canUseVision = allowVisionRefine &&
            settings.effectiveVisionProfile?.supportsVision == true

        if (canUseVision) {
            val w = bitmap.width.coerceAtLeast(1)
            val h = bitmap.height.coerceAtLeast(1)
            val hints = blocksToTranslate.map { block ->
                VisionBlockHint(
                    id = block.id,
                    ocr = block.text,
                    box = listOf(
                        (block.top * 1000 / h).coerceIn(0, 1000),
                        (block.left * 1000 / w).coerceIn(0, 1000),
                        (block.bottom * 1000 / h).coerceIn(0, 1000),
                        (block.right * 1000 / w).coerceIn(0, 1000)
                    )
                )
            }
            val visionBytes = ImageDecodeHelper.encodeBitmapForVisionApi(
                bitmap = bitmap,
                maxDim = settings.screenshotMaxDimension.coerceAtLeast(1600)
            )
            val visionResult = runCatching {
                engine.refineImageBlocksWithVision(
                    imageBytes = visionBytes,
                    mimeType = "image/jpeg",
                    hints = hints,
                    requestedTarget = effectiveTarget,
                    recordKind = TranslationEntryKind.SCREENSHOT_VISION,
                    sourceLanguageHint = sourceLanguageHint
                )
            }.getOrNull()

            if (visionResult != null) {
                val mergedBlocks = mutableListOf<TranslatedImageBlock>()
                val existingRects = mutableListOf<Rect>()

                for (block in blocksToTranslate) {
                    val refined = visionResult.refined[block.id]
                    val src = refined?.source?.ifBlank { block.text } ?: block.text
                    val dst = refined?.translation?.ifBlank { block.text } ?: block.text
                    mergedBlocks.add(
                        TranslatedImageBlock(
                            id = block.id,
                            sourceText = src,
                            translatedText = dst,
                            left = block.left,
                            top = block.top,
                            right = block.right,
                            bottom = block.bottom,
                            bgArgb = block.bgArgb,
                            isDarkBg = block.isDarkBg
                        )
                    )
                    existingRects.add(Rect(block.left, block.top, block.right, block.bottom))
                }

                for (extra in visionResult.extras) {
                    val left = (extra.xmin * w / 1000).coerceIn(0, w)
                    val top = (extra.ymin * h / 1000).coerceIn(0, h)
                    val right = (extra.xmax * w / 1000).coerceIn(0, w)
                    val bottom = (extra.ymax * h / 1000).coerceIn(0, h)
                    if (right - left < 4 || bottom - top < 4) continue
                    val rect = Rect(left, top, right, bottom)
                    if (existingRects.any { OfflineOcrService.rectIoU(it, rect) >= 0.35f }) {
                        continue
                    }
                    val (bgArgb, isDarkBg) = ocrService.sampleBorderBackground(bitmap, rect)
                    mergedBlocks.add(
                        TranslatedImageBlock(
                            id = "e${existingRects.size}",
                            sourceText = extra.source,
                            translatedText = extra.translation,
                            left = left,
                            top = top,
                            right = right,
                            bottom = bottom,
                            bgArgb = bgArgb,
                            isDarkBg = isDarkBg
                        )
                    )
                    existingRects.add(rect)
                }

                if (mergedBlocks.isNotEmpty()) {
                    val reindexed = mergedBlocks
                        .sortedWith(compareBy({ it.top / 20 }, { it.left }))
                        .mapIndexed { idx, block -> block.copy(id = "b$idx") }
                    return ImageTranslationOverlayResult(
                        imageWidth = bitmap.width,
                        imageHeight = bitmap.height,
                        blocks = reindexed,
                        detectedLangLabel = detected?.displayName
                            ?: visionResult.detectedSourceLang?.displayName
                            ?: "图片",
                        effectiveTargetLabel = visionResult.effectiveTargetLang.displayName,
                        modelName = visionResult.modelName
                    )
                }
            }
        }

        if (blocksToTranslate.isEmpty()) return null

        val items = blocksToTranslate.map { BatchTranslationItem(id = it.id, text = it.text) }
        val batchOut = engine.translateBatchWithMeta(
            items = items,
            requestedTarget = effectiveTarget,
            recordKind = recordKind,
            isImageOcr = true,
            sourceLanguageHint = sourceLanguageHint
        )
        val byId = batchOut.results.associateBy { it.id }

        val finalBlocks = blocksToTranslate.map { block ->
            val translated = byId[block.id]?.translation?.trim().orEmpty().ifEmpty { block.text }
            TranslatedImageBlock(
                id = block.id,
                sourceText = block.text,
                translatedText = translated,
                left = block.left,
                top = block.top,
                right = block.right,
                bottom = block.bottom,
                bgArgb = block.bgArgb,
                isDarkBg = block.isDarkBg
            )
        }

        return ImageTranslationOverlayResult(
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            blocks = finalBlocks,
            detectedLangLabel = detected?.displayName ?: batchOut.detectedSourceLang?.displayName ?: "OCR",
            effectiveTargetLabel = batchOut.effectiveTargetLang.displayName,
            modelName = batchOut.modelName
        )
    }
}
