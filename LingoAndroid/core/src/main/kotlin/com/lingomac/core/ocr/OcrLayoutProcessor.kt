package com.lingomac.core.ocr

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class OcrLineBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val bgArgb: Int = 0xFF0F172A.toInt(),
    val isDarkBg: Boolean = true
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class OcrGroupedBlock(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val bgArgb: Int,
    val isDarkBg: Boolean
)

object OcrLayoutProcessor {
    private val STANDALONE_NUMERIC_OR_COUNTER = Regex(
        "^(?i)(v?\\d+(?:[.,:/\\-]\\d+)*(?:k|m|b|t|h|min|sec|s|d|w|mo|yr|px|dp|sp|pt|em|rem|kb|mb|gb|tb|hz|khz|mhz|ghz|ms|fps|g|kg|mg|ml|l|cm|mm|km|oz|lb|st|nd|rd|th)?|\\d+g|lte)$"
    )
    private val REAL_LATIN_WORD_3 = Regex("[A-Za-z]{3,}")
    private val ALPHA_SEQ = Regex("[\\p{L}]+")
    private val EDGE_PUNCT = Regex("^[\$€£¥₹#%+~()\\[\\]{}<>.,:;!?\"'/\\-]+|[\$€£¥₹#%+~()\\[\\]{}<>.,:;!?\"'/\\-]+$")

    fun rgbDistance(argb1: Int, argb2: Int): Double {
        val r1 = (argb1 ushr 16) and 0xFF
        val g1 = (argb1 ushr 8) and 0xFF
        val b1 = argb1 and 0xFF
        val r2 = (argb2 ushr 16) and 0xFF
        val g2 = (argb2 ushr 8) and 0xFF
        val b2 = argb2 and 0xFF
        val dr = (r1 - r2).toDouble()
        val dg = (g1 - g2).toDouble()
        val db = (b1 - b2).toDouble()
        return sqrt(dr * dr + dg * dg + db * db)
    }

    fun boxIoU(a: OcrLineBox, b: OcrLineBox): Float {
        val interL = max(a.left, b.left)
        val interT = max(a.top, b.top)
        val interR = min(a.right, b.right)
        val interB = min(a.bottom, b.bottom)
        val interW = (interR - interL).coerceAtLeast(0)
        val interH = (interB - interT).coerceAtLeast(0)
        val interArea = interW.toFloat() * interH.toFloat()
        if (interArea <= 0f) return 0f
        val union = a.width.toFloat() * a.height.toFloat() + b.width.toFloat() * b.height.toFloat() - interArea
        return if (union > 0f) interArea / union else 0f
    }

    fun boxContainment(a: OcrLineBox, b: OcrLineBox): Float {
        val interL = max(a.left, b.left)
        val interT = max(a.top, b.top)
        val interR = min(a.right, b.right)
        val interB = min(a.bottom, b.bottom)
        val interW = (interR - interL).coerceAtLeast(0)
        val interH = (interB - interT).coerceAtLeast(0)
        val interArea = interW.toFloat() * interH.toFloat()
        if (interArea <= 0f) return 0f
        val minArea = min(
            a.width.toFloat() * a.height.toFloat(),
            b.width.toFloat() * b.height.toFloat()
        )
        return if (minArea > 0f) interArea / minArea else 0f
    }

    fun verticalOverlapRatio(a: OcrLineBox, b: OcrLineBox): Float {
        val overlap = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0)
        val minH = min(a.height, b.height).coerceAtLeast(1)
        return overlap.toFloat() / minH.toFloat()
    }

    // Stage 1: Line-level multi-script fusion
    fun fuseChineseAndLatinLines(
        chinese: List<OcrLineBox>,
        latin: List<OcrLineBox>
    ): List<OcrLineBox> {
        val merged = chinese.toMutableList()
        for (latinLine in latin) {
            val matchIdx = findBestLineOverlap(merged, latinLine)
            if (matchIdx == null) {
                if (REAL_LATIN_WORD_3.containsMatchIn(latinLine.text)) {
                    merged.add(latinLine)
                }
                continue
            }
            val zhLine = merged[matchIdx]
            val latinLetters = countLatinLetters(latinLine.text)
            val hanCount = countHanChars(zhLine.text)
            val zhLatinLetters = countLatinLetters(zhLine.text)
            val shouldReplace = latinLetters >= 2 && (
                hanCount <= 1 || (hanCount == 0 && zhLatinLetters < latinLetters)
                )
            if (shouldReplace) {
                merged[matchIdx] = latinLine
            }
        }
        return merged
    }

    fun fuseTargetScriptLines(
        base: List<OcrLineBox>,
        candidates: List<OcrLineBox>,
        hasTargetScript: (String) -> Boolean
    ): List<OcrLineBox> {
        val merged = base.toMutableList()
        for (cand in candidates) {
            if (!hasTargetScript(cand.text)) continue
            if (cand.text.count { !it.isWhitespace() } < 2) continue
            val matchIdx = findBestLineOverlap(merged, cand)
            if (matchIdx == null) {
                merged.add(cand)
            } else if (!hasTargetScript(merged[matchIdx].text)) {
                merged[matchIdx] = cand
            }
        }
        return merged
    }

    private fun findBestLineOverlap(existing: List<OcrLineBox>, candidate: OcrLineBox): Int? {
        var bestIdx: Int? = null
        var bestScore = 0f
        for (i in existing.indices) {
            val cur = existing[i]
            val vOverlap = verticalOverlapRatio(cur, candidate)
            if (vOverlap < 0.50f) continue
            val iou = boxIoU(cur, candidate)
            val containment = boxContainment(cur, candidate)
            if (iou >= 0.45f || containment >= 0.65f) {
                val score = max(iou, containment)
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = i
                }
            }
        }
        return bestIdx
    }

    // Stage 2: Same-line horizontal merging (respecting vertical dividers and background color boundaries)
    fun mergeSameLineFragments(
        lines: List<OcrLineBox>,
        hasVerticalBoundary: (OcrLineBox, OcrLineBox) -> Boolean = { _, _ -> false }
    ): List<OcrLineBox> {
        if (lines.size <= 1) return lines
        val working = lines
            .filter { it.text.isNotBlank() && it.width > 0 && it.height > 0 }
            .sortedWith(compareBy({ it.top }, { it.left }))
            .toMutableList()

        var mergedAny = true
        while (mergedAny) {
            mergedAny = false
            var i = 0
            while (i < working.size) {
                var a = working[i]
                var j = i + 1
                while (j < working.size) {
                    val b = working[j]
                    val leftBox = if (a.left <= b.left) a else b
                    val rightBox = if (a.left <= b.left) b else a

                    val vOverlap = verticalOverlapRatio(leftBox, rightBox)
                    val maxH = max(leftBox.height, rightBox.height).coerceAtLeast(1)
                    val minH = min(leftBox.height, rightBox.height).coerceAtLeast(1)
                    val avgH = (leftBox.height + rightBox.height) / 2f
                    val centerDiff = abs(leftBox.centerY - rightBox.centerY)
                    val heightRatio = maxH.toFloat() / minH.toFloat()
                    val gapX = rightBox.left - leftBox.right
                    val minGapX = (-minH * 0.35f).toInt()
                    val maxGapX = (avgH * 1.8f).toInt()
                    val sameBg = leftBox.isDarkBg == rightBox.isDarkBg &&
                        rgbDistance(leftBox.bgArgb, rightBox.bgArgb) < 36.0

                    if (vOverlap >= 0.50f &&
                        centerDiff <= maxH * 0.45f &&
                        heightRatio <= 1.65f &&
                        gapX in minGapX..maxGapX &&
                        sameBg &&
                        !hasVerticalBoundary(leftBox, rightBox)
                    ) {
                        val combinedText = joinInlineText(leftBox.text, rightBox.text)
                        a = OcrLineBox(
                            text = combinedText,
                            left = min(leftBox.left, rightBox.left),
                            top = min(leftBox.top, rightBox.top),
                            right = max(leftBox.right, rightBox.right),
                            bottom = max(leftBox.bottom, rightBox.bottom),
                            bgArgb = leftBox.bgArgb,
                            isDarkBg = leftBox.isDarkBg
                        )
                        working[i] = a
                        working.removeAt(j)
                        mergedAny = true
                    } else {
                        j++
                    }
                }
                i++
            }
        }
        return working.sortedWith(compareBy({ it.top }, { it.left }))
    }

    private data class MutableParagraph(
        var text: String,
        var left: Int,
        var top: Int,
        var right: Int,
        var bottom: Int,
        var lastLine: OcrLineBox,
        var lineCount: Int,
        var avgLineH: Float,
        val bgArgb: Int,
        val isDarkBg: Boolean
    ) {
        val width: Int get() = (right - left).coerceAtLeast(1)
        val centerX: Float get() = (left + right) / 2f
    }

    // Stage 3: Natural paragraph grouping (respecting horizontal dividers and background color boundaries)
    fun groupLinesIntoParagraphs(
        lines: List<OcrLineBox>,
        imageHeight: Int,
        hasHorizontalBoundary: (OcrLineBox, OcrLineBox) -> Boolean = { _, _ -> false }
    ): List<OcrGroupedBlock> {
        if (lines.isEmpty()) return emptyList()
        val maxBlockH = (imageHeight * 0.45f).toInt().coerceAtLeast(1)
        val sorted = lines.sortedWith(compareBy({ it.top }, { it.left }))
        val groups = mutableListOf<MutableParagraph>()

        for (line in sorted) {
            var bestIdx: Int? = null
            var bestGap = Int.MAX_VALUE

            for (idx in groups.indices) {
                val g = groups[idx]
                val gapY = line.top - g.lastLine.bottom
                val minGapY = (-g.avgLineH * 0.25f).toInt()
                val maxGapY = (g.avgLineH * 1.15f).toInt()
                if (gapY !in minGapY..maxGapY) continue

                val maxH = max(g.avgLineH, line.height.toFloat()).coerceAtLeast(1f)
                val minH = min(g.avgLineH, line.height.toFloat()).coerceAtLeast(1f)
                if (maxH / minH > 1.45f) continue

                val unionTop = min(g.top, line.top)
                val unionBottom = max(g.bottom, line.bottom)
                if (unionBottom - unionTop > maxBlockH) continue

                if (g.isDarkBg != line.isDarkBg || rgbDistance(g.bgArgb, line.bgArgb) >= 36.0) continue

                val overlapX = min(g.right, line.right) - max(g.left, line.left)
                val minW = min(g.width, line.width).coerceAtLeast(1)
                val unionW = max(g.right, line.right) - min(g.left, line.left)
                val maxW = max(g.width, line.width)
                val passesProjection = (overlapX >= minW * 0.35f || abs(line.left - g.left) <= g.avgLineH * 1.2f) &&
                    unionW <= maxW + (g.avgLineH * 2.5f).toInt()
                if (!passesProjection) continue

                val leftAligned = abs(line.left - g.left) <= max(g.avgLineH * 1.2f, g.width * 0.08f)
                val firstLineIndent = g.lineCount == 1 &&
                    (g.left - line.left) in 0..(g.avgLineH * 2.8f).toInt() &&
                    abs(line.right - g.right) <= g.avgLineH * 2.0f
                val centered = abs(line.centerX - g.centerX) <= g.avgLineH * 1.2f
                val rightAligned = abs(line.right - g.right) <= g.avgLineH * 1.2f
                if (!(leftAligned || firstLineIndent || centered || rightAligned)) continue

                if (hasHorizontalBoundary(g.lastLine, line)) continue

                val absGap = abs(gapY)
                if (absGap < bestGap) {
                    bestGap = absGap
                    bestIdx = idx
                }
            }

            if (bestIdx != null) {
                val g = groups[bestIdx]
                g.text = joinParagraphLines(g.text, line.text)
                g.left = min(g.left, line.left)
                g.top = min(g.top, line.top)
                g.right = max(g.right, line.right)
                g.bottom = max(g.bottom, line.bottom)
                g.avgLineH = (g.avgLineH * g.lineCount + line.height) / (g.lineCount + 1)
                g.lineCount++
                g.lastLine = line
            } else {
                groups.add(
                    MutableParagraph(
                        text = line.text.trim(),
                        left = line.left,
                        top = line.top,
                        right = line.right,
                        bottom = line.bottom,
                        lastLine = line,
                        lineCount = 1,
                        avgLineH = line.height.toFloat().coerceAtLeast(1f),
                        bgArgb = line.bgArgb,
                        isDarkBg = line.isDarkBg
                    )
                )
            }
        }

        return groups.map {
            OcrGroupedBlock(
                text = it.text,
                left = it.left,
                top = it.top,
                right = it.right,
                bottom = it.bottom,
                bgArgb = it.bgArgb,
                isDarkBg = it.isDarkBg
            )
        }
    }

    // Stage 4: Filter standalone numbers, prices, dates, times, versions, counters, and single-char icon noise
    fun isTranslatableBlock(rawText: String): Boolean {
        val text = rawText.trim()
        val compact = text.filterNot { it.isWhitespace() }
        if (compact.length <= 1) return false

        val cjkLikeCount = text.count { ch -> isCjkOrKanaOrHangul(ch) }
        if (cjkLikeCount >= 2) return true

        val tokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        for (token in tokens) {
            val cleaned = token.replace(EDGE_PUNCT, "")
            if (cleaned.isEmpty()) continue
            if (STANDALONE_NUMERIC_OR_COUNTER.matches(cleaned)) continue
            val hasWord = ALPHA_SEQ.findAll(cleaned).any { it.value.length >= 2 }
            if (hasWord) return true
        }
        return false
    }

    fun process(
        lines: List<OcrLineBox>,
        imageHeight: Int,
        hasVerticalBoundary: (OcrLineBox, OcrLineBox) -> Boolean = { _, _ -> false },
        hasHorizontalBoundary: (OcrLineBox, OcrLineBox) -> Boolean = { _, _ -> false }
    ): List<OcrGroupedBlock> {
        val mergedLines = mergeSameLineFragments(lines, hasVerticalBoundary)
        val grouped = groupLinesIntoParagraphs(mergedLines, imageHeight, hasHorizontalBoundary)
        return grouped
            .filter { isTranslatableBlock(it.text) }
            .sortedWith(compareBy({ it.top / 20 }, { it.left }))
    }

    private fun joinInlineText(left: String, right: String): String {
        val l = left.trimEnd()
        val r = right.trimStart()
        if (l.isEmpty()) return r
        if (r.isEmpty()) return l
        return if (isHanOrKana(l.last()) && isHanOrKana(r.first())) {
            "$l$r"
        } else {
            "$l $r"
        }
    }

    private fun joinParagraphLines(prev: String, next: String): String {
        val p = prev.trimEnd()
        val n = next.trimStart()
        if (p.isEmpty()) return n
        if (n.isEmpty()) return p
        if (p.endsWith('-') && n.first().isLowerCase() && p.length >= 2 && p[p.length - 2].isLetter()) {
            return p.dropLast(1) + n
        }
        return if (isHanOrKana(p.last()) && isHanOrKana(n.first())) {
            "$p$n"
        } else {
            "$p $n"
        }
    }

    private fun countHanChars(text: String): Int =
        text.count { ch -> ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF }

    private fun countLatinLetters(text: String): Int =
        text.count { ch -> ch in 'a'..'z' || ch in 'A'..'Z' }

    private fun isHanOrKana(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0x3040..0x30FF
    }

    private fun isCjkOrKanaOrHangul(ch: Char): Boolean {
        val code = ch.code
        return isHanOrKana(ch) || code in 0xAC00..0xD7AF || code in 0x1100..0x11FF
    }
}
