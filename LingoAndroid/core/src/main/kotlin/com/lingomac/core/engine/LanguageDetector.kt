package com.lingomac.core.engine

import com.lingomac.core.models.TargetLanguage

class LanguageDetector {
    fun detect(text: String): TargetLanguage? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        var cjkCount = 0
        var kanaCount = 0
        var hangulCount = 0
        var cyrillicCount = 0
        var latinCount = 0
        var frenchGermanAccents = 0
        var spanishAccents = 0
        var germanSharpS = 0
        var traditionalHintCount = 0

        for (ch in trimmed) {
            val code = ch.code
            when {
                code in 0x3040..0x309F || code in 0x30A0..0x30FF -> kanaCount++
                code in 0xAC00..0xD7AF || code in 0x1100..0x11FF -> hangulCount++
                code in 0x0400..0x04FF -> cyrillicCount++
                code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> {
                    cjkCount++
                    if (ch in TRADITIONAL_MARKERS) traditionalHintCount++
                }
                ch in 'a'..'z' || ch in 'A'..'Z' -> latinCount++
                ch == 'ß' || ch == 'ẞ' -> {
                    latinCount++
                    germanSharpS++
                }
                ch in FRENCH_GERMAN_ACCENTS -> {
                    latinCount++
                    frenchGermanAccents++
                }
                ch in SPANISH_ACCENTS -> {
                    latinCount++
                    spanishAccents++
                }
            }
        }

        if (kanaCount > 0) return TargetLanguage.JA
        if (hangulCount > 0 && hangulCount >= cjkCount) return TargetLanguage.KO
        if (cyrillicCount > 0 && cyrillicCount >= latinCount && cyrillicCount >= cjkCount) return TargetLanguage.RU
        if (cjkCount > 0 && cjkCount >= latinCount) {
            return if (traditionalHintCount >= 2) TargetLanguage.ZH_HANT else TargetLanguage.ZH_HANS
        }

        if (latinCount > 0) {
            if (germanSharpS > 0) return TargetLanguage.DE
            val lowerWords = trimmed.lowercase().split(Regex("[^a-zàâçéèêëîïôùûüÿœæäöñáíóú¿¡]+")).filter { it.isNotEmpty() }.toSet()
            if (spanishAccents > 0 || lowerWords.count { it in SPANISH_STOPWORDS } >= 2) return TargetLanguage.ES
            if (lowerWords.count { it in GERMAN_STOPWORDS } >= 2) return TargetLanguage.DE
            if (frenchGermanAccents > 0 && lowerWords.count { it in FRENCH_STOPWORDS } >= 1) return TargetLanguage.FR
            if (lowerWords.count { it in FRENCH_STOPWORDS } >= 2) return TargetLanguage.FR
            return TargetLanguage.EN
        }
        return null
    }

    fun resolveTargetLanguage(
        text: String,
        requestedTarget: TargetLanguage,
        defaultTarget: TargetLanguage = TargetLanguage.ZH_HANS,
        autoChineseToEnglish: Boolean = true,
        chineseTargetLanguage: TargetLanguage = TargetLanguage.EN,
        sourceLanguageHint: TargetLanguage = TargetLanguage.AUTO
    ): Pair<TargetLanguage?, TargetLanguage> {
        if (sourceLanguageHint != TargetLanguage.AUTO) {
            val effectiveTarget = when {
                requestedTarget != TargetLanguage.AUTO -> requestedTarget
                defaultTarget == TargetLanguage.ZH_HANT -> TargetLanguage.ZH_HANT
                else -> TargetLanguage.ZH_HANS
            }
            return sourceLanguageHint to effectiveTarget
        }

        val detected = detect(text)

        if (requestedTarget != TargetLanguage.AUTO) {
            return detected to requestedTarget
        }

        if (detected == TargetLanguage.ZH_HANS || detected == TargetLanguage.ZH_HANT) {
            if (autoChineseToEnglish && (defaultTarget == TargetLanguage.ZH_HANS || defaultTarget == TargetLanguage.ZH_HANT)) {
                val foreign = if (chineseTargetLanguage == TargetLanguage.AUTO ||
                    chineseTargetLanguage == TargetLanguage.ZH_HANS ||
                    chineseTargetLanguage == TargetLanguage.ZH_HANT
                ) {
                    TargetLanguage.EN
                } else {
                    chineseTargetLanguage
                }
                return detected to foreign
            }
        }
        val fallback = if (defaultTarget == TargetLanguage.AUTO) TargetLanguage.ZH_HANS else defaultTarget
        return detected to fallback
    }

    fun resolveImageTargetLanguage(
        blocks: List<String>,
        requestedTarget: TargetLanguage,
        defaultTarget: TargetLanguage = TargetLanguage.ZH_HANS,
        autoChineseToEnglish: Boolean = true,
        chineseTargetLanguage: TargetLanguage = TargetLanguage.EN,
        sourceLanguageHint: TargetLanguage = TargetLanguage.AUTO
    ): Pair<TargetLanguage?, TargetLanguage> {
        if (sourceLanguageHint != TargetLanguage.AUTO) {
            val effectiveTarget = when {
                requestedTarget != TargetLanguage.AUTO -> requestedTarget
                defaultTarget == TargetLanguage.ZH_HANT -> TargetLanguage.ZH_HANT
                else -> TargetLanguage.ZH_HANS
            }
            return sourceLanguageHint to effectiveTarget
        }

        val combined = blocks.joinToString("\n").trim()
        val detected = detect(combined)
        if (requestedTarget != TargetLanguage.AUTO) {
            return detected to requestedTarget
        }

        val hasSubstantialForeign = blocks.any { block ->
            var hanCount = 0
            var kanaCount = 0
            var hangulCount = 0
            var cyrillicCount = 0
            var latinCount = 0
            for (ch in block) {
                val code = ch.code
                when {
                    code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> hanCount++
                    code in 0x3040..0x309F || code in 0x30A0..0x30FF -> kanaCount++
                    code in 0xAC00..0xD7AF || code in 0x1100..0x11FF -> hangulCount++
                    code in 0x0400..0x04FF -> cyrillicCount++
                    ch in 'a'..'z' || ch in 'A'..'Z' -> latinCount++
                }
            }
            kanaCount > 0 || hangulCount > 0 || cyrillicCount > 0 || (latinCount >= 3 && latinCount > hanCount)
        }

        if (hasSubstantialForeign &&
            (defaultTarget == TargetLanguage.ZH_HANS ||
                defaultTarget == TargetLanguage.ZH_HANT ||
                defaultTarget == TargetLanguage.AUTO)
        ) {
            val target = if (defaultTarget == TargetLanguage.AUTO) TargetLanguage.ZH_HANS else defaultTarget
            val detectedNonZh = blocks.firstNotNullOfOrNull { b ->
                val d = detect(b)
                if (d != null && d != TargetLanguage.ZH_HANS && d != TargetLanguage.ZH_HANT) d else null
            } ?: detected
            return detectedNonZh to target
        }

        return resolveTargetLanguage(
            text = combined,
            requestedTarget = requestedTarget,
            defaultTarget = defaultTarget,
            autoChineseToEnglish = autoChineseToEnglish,
            chineseTargetLanguage = chineseTargetLanguage
        )
    }

    fun shouldSkipBlockForTarget(text: String, effectiveTarget: TargetLanguage): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true

        var hanCount = 0
        var kanaCount = 0
        var hangulCount = 0
        var cyrillicCount = 0
        var latinCount = 0

        for (ch in trimmed) {
            val code = ch.code
            when {
                code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> hanCount++
                code in 0x3040..0x309F || code in 0x30A0..0x30FF -> kanaCount++
                code in 0xAC00..0xD7AF || code in 0x1100..0x11FF -> hangulCount++
                code in 0x0400..0x04FF -> cyrillicCount++
                ch in 'a'..'z' || ch in 'A'..'Z' -> latinCount++
            }
        }

        val foreignLetters = latinCount + kanaCount + hangulCount + cyrillicCount
        return when (effectiveTarget) {
            TargetLanguage.ZH_HANS, TargetLanguage.ZH_HANT -> {
                (hanCount > 0 && foreignLetters == 0) ||
                    (hanCount >= 2 && foreignLetters <= 2 && hanCount >= foreignLetters * 2)
            }
            TargetLanguage.EN -> {
                detect(trimmed) == TargetLanguage.EN &&
                    hanCount == 0 && kanaCount == 0 && hangulCount == 0 && cyrillicCount == 0
            }
            else -> detect(trimmed) == effectiveTarget
        }
    }

    companion object {
        private val TRADITIONAL_MARKERS = setOf(
            '體', '繁', '翻', '譯', '們', '這', '個', '說', '為', '與', '來', '點', '寫', '學', '網', '絡',
            '軟', '電', '腦', '機', '開', '關', '請', '進', '過', '還', '讓', '給', '應', '該',
            '發', '現', '經', '對', '實', '動', '業', '無', '門', '長', '時', '間', '會', '萬', '從'
        )

        private val FRENCH_GERMAN_ACCENTS = setOf('é', 'è', 'ê', 'ë', 'à', 'â', 'ç', 'î', 'ï', 'ô', 'ù', 'û', 'ü', 'ÿ', 'ä', 'ö', 'œ', 'æ', 'É', 'È', 'Ê', 'À', 'Ç', 'Ä', 'Ö', 'Ü')
        private val SPANISH_ACCENTS = setOf('ñ', 'á', 'í', 'ó', 'ú', '¿', '¡', 'Ñ', 'Á', 'Í', 'Ó', 'Ú')
        private val FRENCH_STOPWORDS = setOf("bonjour", "merci", "le", "la", "les", "des", "une", "est", "avec", "pour", "dans", "que", "qui", "pas")
        private val GERMAN_STOPWORDS = setOf("und", "der", "die", "das", "ist", "nicht", "ich", "ein", "eine", "mit", "für", "auf", "danke", "hallo")
        private val SPANISH_STOPWORDS = setOf("hola", "gracias", "el", "la", "los", "las", "una", "por", "para", "con", "que", "como", "está")
    }
}
