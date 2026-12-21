package com.lingomac.android.ocr

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.lingomac.core.models.OCRLanguagePreset
import com.lingomac.core.models.TargetLanguage
import com.lingomac.core.ocr.OcrLayoutProcessor
import com.lingomac.core.ocr.OcrLineBox
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

enum class LeaderLineMode(val label: String) {
    SELECTED_ONLY("仅选中连线"),
    ALL_LINES("全部连线")
}

data class OcrTextBlock(
    val id: String,
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val bgArgb: Int,
    val isDarkBg: Boolean
)

data class TranslatedImageBlock(
    val id: String,
    val sourceText: String,
    val translatedText: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val bgArgb: Int,
    val isDarkBg: Boolean
)

data class ImageTranslationOverlayResult(
    val imageWidth: Int,
    val imageHeight: Int,
    val blocks: List<TranslatedImageBlock>,
    val detectedLangLabel: String,
    val effectiveTargetLabel: String,
    val modelName: String
)

class OfflineOcrService {
    private val latinRecognizer: TextRecognizer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val chineseRecognizer: TextRecognizer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val japaneseRecognizer: TextRecognizer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val koreanRecognizer: TextRecognizer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }

    private fun recognizerFor(preset: OCRLanguagePreset): TextRecognizer = when (preset) {
        OCRLanguagePreset.ENGLISH_FAST -> latinRecognizer
        OCRLanguagePreset.ENGLISH_AND_CHINESE,
        OCRLanguagePreset.AUTO_ALL,
        OCRLanguagePreset.CJK_AND_ENGLISH -> chineseRecognizer
    }

    private suspend fun processWith(recognizer: TextRecognizer, bitmap: Bitmap): Text =
        suspendCancellableCoroutine { cont ->
            val input = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(input)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener { error ->
                    if (cont.isActive) cont.resumeWithException(error)
                }
        }

    suspend fun recognizeText(bitmap: Bitmap, preset: OCRLanguagePreset): String {
        val result = processWith(recognizerFor(preset), bitmap)
        return result.text.trim()
    }

    suspend fun recognizeJapanese(bitmap: Bitmap): String =
        processWith(japaneseRecognizer, bitmap).text.trim()

    suspend fun recognizeKorean(bitmap: Bitmap): String =
        processWith(koreanRecognizer, bitmap).text.trim()

    suspend fun recognizeBlocks(
        bitmap: Bitmap,
        preset: OCRLanguagePreset,
        filterSystemBars: Boolean = false,
        sourceLanguageHint: TargetLanguage = TargetLanguage.AUTO
    ): List<OcrTextBlock> {
        val imgH = bitmap.height

        val fusedLines: List<OcrLineBox> = when (sourceLanguageHint) {
            TargetLanguage.JA -> {
                val ja = extractRawLines(processWith(japaneseRecognizer, bitmap), bitmap, filterSystemBars)
                val en = extractRawLines(processWith(latinRecognizer, bitmap), bitmap, filterSystemBars)
                OcrLayoutProcessor.fuseChineseAndLatinLines(ja, en)
            }
            TargetLanguage.KO -> {
                val ko = extractRawLines(processWith(koreanRecognizer, bitmap), bitmap, filterSystemBars)
                val en = extractRawLines(processWith(latinRecognizer, bitmap), bitmap, filterSystemBars)
                OcrLayoutProcessor.fuseChineseAndLatinLines(ko, en)
            }
            TargetLanguage.EN, TargetLanguage.FR, TargetLanguage.DE, TargetLanguage.ES -> {
                extractRawLines(processWith(latinRecognizer, bitmap), bitmap, filterSystemBars)
            }
            else -> when (preset) {
                OCRLanguagePreset.ENGLISH_FAST -> {
                    val latin = processWith(latinRecognizer, bitmap)
                    extractRawLines(latin, bitmap, filterSystemBars)
                }
                OCRLanguagePreset.ENGLISH_AND_CHINESE -> {
                    val zh = extractRawLines(processWith(chineseRecognizer, bitmap), bitmap, filterSystemBars)
                    val en = extractRawLines(processWith(latinRecognizer, bitmap), bitmap, filterSystemBars)
                    OcrLayoutProcessor.fuseChineseAndLatinLines(zh, en)
                }
                OCRLanguagePreset.CJK_AND_ENGLISH,
                OCRLanguagePreset.AUTO_ALL -> {
                    val zh = extractRawLines(processWith(chineseRecognizer, bitmap), bitmap, filterSystemBars)
                    val en = extractRawLines(processWith(latinRecognizer, bitmap), bitmap, filterSystemBars)
                    var fused = OcrLayoutProcessor.fuseChineseAndLatinLines(zh, en)
                    val ja = runCatching {
                        extractRawLines(processWith(japaneseRecognizer, bitmap), bitmap, filterSystemBars)
                    }.getOrDefault(emptyList())
                    fused = OcrLayoutProcessor.fuseTargetScriptLines(fused, ja) { text -> containsKana(text) }
                    val ko = runCatching {
                        extractRawLines(processWith(koreanRecognizer, bitmap), bitmap, filterSystemBars)
                    }.getOrDefault(emptyList())
                    fused = OcrLayoutProcessor.fuseTargetScriptLines(fused, ko) { text -> containsHangul(text) }
                    fused
                }
            }
        }

        val grouped = OcrLayoutProcessor.process(
            lines = fusedLines,
            imageHeight = imgH,
            hasVerticalBoundary = { left, right -> hasVerticalVisualBoundary(bitmap, left, right) },
            hasHorizontalBoundary = { upper, lower -> hasHorizontalVisualBoundary(bitmap, upper, lower) }
        )

        return grouped.mapIndexed { idx, block ->
            OcrTextBlock(
                id = "b$idx",
                text = block.text,
                left = block.left,
                top = block.top,
                right = block.right,
                bottom = block.bottom,
                bgArgb = block.bgArgb,
                isDarkBg = block.isDarkBg
            )
        }
    }

    private fun extractRawLines(
        result: Text,
        bitmap: Bitmap,
        filterSystemBars: Boolean
    ): List<OcrLineBox> {
        val imgW = bitmap.width
        val imgH = bitmap.height
        val output = mutableListOf<OcrLineBox>()

        fun addLine(rawText: String, rawRect: Rect) {
            val cleaned = cleanLineText(rawText)
            if (cleaned.isEmpty()) return
            if (rawRect.width() < 3 || rawRect.height() < 3) return
            if (filterSystemBars && (rawRect.bottom < imgH * 0.032f || rawRect.top > imgH * 0.972f)) {
                return
            }
            val rect = Rect(
                rawRect.left.coerceIn(0, imgW),
                rawRect.top.coerceIn(0, imgH),
                rawRect.right.coerceIn(0, imgW),
                rawRect.bottom.coerceIn(0, imgH)
            )
            if (rect.width() < 3 || rect.height() < 3) return
            val (bgArgb, isDarkBg) = sampleBorderBackground(bitmap, rect)
            output.add(
                OcrLineBox(
                    text = cleaned,
                    left = rect.left,
                    top = rect.top,
                    right = rect.right,
                    bottom = rect.bottom,
                    bgArgb = bgArgb,
                    isDarkBg = isDarkBg
                )
            )
        }

        for (block in result.textBlocks) {
            val lines = block.lines.filter { it.boundingBox != null && it.text.isNotBlank() }
            if (lines.isEmpty()) {
                val rect = block.boundingBox ?: continue
                addLine(block.text, rect)
            } else {
                for (line in lines) {
                    val rect = line.boundingBox ?: continue
                    addLine(line.text, rect)
                }
            }
        }
        return output
    }

    private fun cleanLineText(raw: String): String = raw
        .lines()
        .map { it.trim().replace(Regex("[ \\t]+"), " ") }
        .filter { it.isNotEmpty() }
        .joinToString(" ")

    private fun hasHorizontalVisualBoundary(
        bitmap: Bitmap,
        upper: OcrLineBox,
        lower: OcrLineBox
    ): Boolean {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return false
        val yStart = (upper.bottom + 1).coerceIn(0, bitmap.height - 1)
        val yEnd = (lower.top - 1).coerceIn(0, bitmap.height - 1)
        val gapH = yEnd - yStart + 1
        if (gapH < 2) return false

        val xStart = min(upper.left, lower.left).coerceIn(0, bitmap.width - 1)
        val xEnd = max(upper.right, lower.right).coerceIn(0, bitmap.width - 1)
        val spanW = xEnd - xStart + 1
        if (spanW < 16) return false

        val colCount = min(24, spanW)
        val colOffsets = sampleIndices(spanW, colCount)
        val rowCoords = sampleRange(yStart, yEnd, 48)
        val required = ceil(colCount * 0.72).toInt()

        val bgLum = (luminance(upper.bgArgb) + luminance(lower.bgArgb)) / 2.0
        val rowBuf = IntArray(spanW)
        val prevBuf = IntArray(spanW)
        val devLums = DoubleArray(colCount)

        for (y in rowCoords) {
            runCatching { bitmap.getPixels(rowBuf, 0, spanW, xStart, y, spanW, 1) }.getOrNull() ?: continue

            var devCount = 0
            for (i in colOffsets.indices) {
                val lum = luminance(rowBuf[colOffsets[i]])
                if (abs(lum - bgLum) >= 18.0) {
                    devLums[devCount++] = lum
                }
            }
            if (devCount >= required && meanAbsDeviation(devLums, devCount) <= 22.0) {
                return true
            }

            if (y >= 2) {
                runCatching { bitmap.getPixels(prevBuf, 0, spanW, xStart, y - 2, spanW, 1) }.getOrNull() ?: continue
                var posCount = 0
                var negCount = 0
                for (i in colOffsets.indices) {
                    val col = colOffsets[i]
                    val diff = luminance(rowBuf[col]) - luminance(prevBuf[col])
                    if (diff >= 22.0) posCount++
                    else if (diff <= -22.0) negCount++
                }
                if (max(posCount, negCount) >= required) {
                    return true
                }
            }
        }
        return false
    }

    private fun hasVerticalVisualBoundary(
        bitmap: Bitmap,
        left: OcrLineBox,
        right: OcrLineBox
    ): Boolean {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return false
        val xStart = (left.right + 1).coerceIn(0, bitmap.width - 1)
        val xEnd = (right.left - 1).coerceIn(0, bitmap.width - 1)
        val gapW = xEnd - xStart + 1
        if (gapW < 2) return false

        val yStart = min(left.top, right.top).coerceIn(0, bitmap.height - 1)
        val yEnd = max(left.bottom, right.bottom).coerceIn(0, bitmap.height - 1)
        val spanH = yEnd - yStart + 1
        if (spanH < 12) return false

        val rowCount = min(16, spanH)
        val rowCoords = sampleRange(yStart, yEnd, rowCount)
        val colOffsets = sampleIndices(gapW, min(48, gapW))
        val required = ceil(rowCount * 0.72).toInt()

        val bgLum = (luminance(left.bgArgb) + luminance(right.bgArgb)) / 2.0
        val stripRows = Array(rowCount) { IntArray(gapW) }
        val prevColPixels = if (xStart >= 2) IntArray(rowCount) else null

        for (r in rowCoords.indices) {
            val y = rowCoords[r]
            runCatching { bitmap.getPixels(stripRows[r], 0, gapW, xStart, y, gapW, 1) }.getOrNull() ?: return false
            if (prevColPixels != null) {
                prevColPixels[r] = runCatching { bitmap.getPixel(xStart - 2, y) }.getOrDefault(stripRows[r][0])
            }
        }

        val devLums = DoubleArray(rowCount)
        for (col in colOffsets) {
            var devCount = 0
            for (r in rowCoords.indices) {
                val lum = luminance(stripRows[r][col])
                if (abs(lum - bgLum) >= 18.0) {
                    devLums[devCount++] = lum
                }
            }
            if (devCount >= required && meanAbsDeviation(devLums, devCount) <= 22.0) {
                return true
            }

            val refX = xStart + col - 2
            if (refX >= 0) {
                var posCount = 0
                var negCount = 0
                for (r in rowCoords.indices) {
                    val curLum = luminance(stripRows[r][col])
                    val refPx = if (col >= 2) {
                        stripRows[r][col - 2]
                    } else {
                        runCatching { bitmap.getPixel(refX, rowCoords[r]) }.getOrDefault(stripRows[r][col])
                    }
                    val diff = curLum - luminance(refPx)
                    if (diff >= 22.0) posCount++
                    else if (diff <= -22.0) negCount++
                }
                if (max(posCount, negCount) >= required) {
                    return true
                }
            }
        }
        return false
    }

    private fun sampleIndices(length: Int, maxCount: Int): IntArray {
        val count = min(length, maxCount).coerceAtLeast(1)
        if (count == 1) return intArrayOf(length / 2)
        return IntArray(count) { i ->
            ((i.toLong() * (length - 1)) / (count - 1)).toInt()
        }
    }

    private fun sampleRange(start: Int, end: Int, maxCount: Int): IntArray {
        val len = (end - start + 1).coerceAtLeast(1)
        val offsets = sampleIndices(len, maxCount)
        return IntArray(offsets.size) { i -> start + offsets[i] }
    }

    private fun luminance(argb: Int): Double {
        val r = Color.red(argb)
        val g = Color.green(argb)
        val b = Color.blue(argb)
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    private fun meanAbsDeviation(values: DoubleArray, count: Int): Double {
        if (count <= 1) return 0.0
        var sum = 0.0
        for (i in 0 until count) sum += values[i]
        val mean = sum / count
        var devSum = 0.0
        for (i in 0 until count) devSum += abs(values[i] - mean)
        return devSum / count
    }

    private fun containsKana(text: String): Boolean =
        text.any { ch -> ch.code in 0x3040..0x30FF }

    private fun containsHangul(text: String): Boolean =
        text.any { ch -> ch.code in 0xAC00..0xD7AF || ch.code in 0x1100..0x11FF }

    internal fun sampleBorderBackground(bitmap: Bitmap, rect: Rect): Pair<Int, Boolean> {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return Color.rgb(15, 23, 42) to true
        }
        val maxX = bitmap.width - 1
        val maxY = bitmap.height - 1
        val xs = listOf(
            rect.left.coerceIn(0, maxX),
            (rect.left + rect.width() / 4).coerceIn(0, maxX),
            rect.centerX().coerceIn(0, maxX),
            (rect.right - rect.width() / 4).coerceIn(0, maxX),
            rect.right.coerceIn(0, maxX)
        )
        val ys = listOf(
            rect.top.coerceIn(0, maxY),
            rect.centerY().coerceIn(0, maxY),
            rect.bottom.coerceIn(0, maxY)
        )
        val topY = (rect.top - 2).coerceIn(0, maxY)
        val bottomY = (rect.bottom + 2).coerceIn(0, maxY)
        val leftX = (rect.left - 2).coerceIn(0, maxX)
        val rightX = (rect.right + 2).coerceIn(0, maxX)

        val rs = ArrayList<Int>(16)
        val gs = ArrayList<Int>(16)
        val bs = ArrayList<Int>(16)

        fun addSample(x: Int, y: Int) {
            if (rs.size >= 16) return
            val px = runCatching { bitmap.getPixel(x, y) }.getOrNull() ?: return
            rs.add(Color.red(px))
            gs.add(Color.green(px))
            bs.add(Color.blue(px))
        }

        for (x in xs) addSample(x, topY)
        for (x in xs) addSample(x, bottomY)
        for (y in ys) addSample(leftX, y)
        for (y in ys) addSample(rightX, y)

        if (rs.isEmpty()) return Color.rgb(15, 23, 42) to true
        rs.sort()
        gs.sort()
        bs.sort()
        val mid = rs.size / 2
        val medR = rs[mid]
        val medG = gs[mid]
        val medB = bs[mid]
        val lum = 0.299 * medR + 0.587 * medG + 0.114 * medB
        return Color.rgb(medR, medG, medB) to (lum < 140.0)
    }

    companion object {
        fun rectIoU(a: Rect, b: Rect): Float {
            val interL = max(a.left, b.left)
            val interT = max(a.top, b.top)
            val interR = min(a.right, b.right)
            val interB = min(a.bottom, b.bottom)
            val interW = (interR - interL).coerceAtLeast(0)
            val interH = (interB - interT).coerceAtLeast(0)
            val interArea = interW.toFloat() * interH.toFloat()
            if (interArea <= 0f) return 0f
            val areaA = a.width().coerceAtLeast(0).toFloat() * a.height().coerceAtLeast(0).toFloat()
            val areaB = b.width().coerceAtLeast(0).toFloat() * b.height().coerceAtLeast(0).toFloat()
            val union = areaA + areaB - interArea
            return if (union > 0f) interArea / union else 0f
        }
    }
}
