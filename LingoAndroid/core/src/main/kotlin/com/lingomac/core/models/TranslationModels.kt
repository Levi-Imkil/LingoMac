package com.lingomac.core.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class TargetLanguage(
    val code: String,
    val displayName: String,
    val promptName: String
) {
    @SerialName("auto")
    AUTO("auto", "自动检测", "Simplified Chinese"),

    @SerialName("zh-Hans")
    ZH_HANS("zh-Hans", "简体中文", "Simplified Chinese (简体中文)"),

    @SerialName("zh-Hant")
    ZH_HANT("zh-Hant", "繁体中文", "Traditional Chinese (繁體中文)"),

    @SerialName("en")
    EN("en", "English", "English"),

    @SerialName("ja")
    JA("ja", "日本語", "Japanese"),

    @SerialName("ko")
    KO("ko", "한국어", "Korean"),

    @SerialName("fr")
    FR("fr", "Français", "French"),

    @SerialName("de")
    DE("de", "Deutsch", "German"),

    @SerialName("es")
    ES("es", "Español", "Spanish"),

    @SerialName("ru")
    RU("ru", "Русский", "Russian");

    companion object {
        val selectableTargets: List<TargetLanguage>
            get() = entries.filter { it != AUTO }

        fun fromCode(code: String?): TargetLanguage? {
            val raw = code?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return when (raw) {
                "auto" -> AUTO
                "zh", "zh-cn", "zh-hans", "zh_cn", "chinese" -> ZH_HANS
                "zh-tw", "zh-hk", "zh-hant", "zh_tw" -> ZH_HANT
                "en", "en-us", "en-gb", "english" -> EN
                "ja", "jp", "japanese" -> JA
                "ko", "kr", "korean" -> KO
                "fr", "french" -> FR
                "de", "german" -> DE
                "es", "spanish" -> ES
                "ru", "russian" -> RU
                else -> entries.firstOrNull { it.code.equals(raw, ignoreCase = true) }
            }
        }
    }
}

@Serializable
enum class TranslationStyle(val displayName: String, val guidance: String) {
    @SerialName("natural")
    NATURAL(
        "自然流畅",
        "Translate naturally, idiomatically, and accurately while preserving the original meaning and tone."
    ),

    @SerialName("technical")
    TECHNICAL(
        "专业技术",
        "Translate accurately for technical documentation and software engineering. Keep standard technical terms, API identifiers, and code snippets intact."
    ),

    @SerialName("literal")
    LITERAL(
        "简洁直译",
        "Translate concisely and faithfully to the original phrasing without unnecessary embellishment."
    ),

    @SerialName("academic")
    ACADEMIC(
        "学术严谨",
        "Translate in formal, precise academic prose appropriate for scholarly papers."
    ),

    @SerialName("custom")
    CUSTOM(
        "自定义提示词",
        ""
    )
}

@Serializable
enum class ScreenshotMode(val displayName: String) {
    @SerialName("vision_direct")
    VISION_DIRECT("多模态大模型整图直译（推荐）"),

    @SerialName("ocr_then_llm")
    OCR_THEN_LLM("离线 OCR 分块连线 → 文本大模型")
}

@Serializable
enum class OCRLanguagePreset(
    val displayName: String,
    val recognitionLanguages: List<String>
) {
    @SerialName("en_zh")
    ENGLISH_AND_CHINESE("中英混合（推荐・快速）", listOf("zh-Hans", "en-US")),

    @SerialName("cjk_en")
    CJK_AND_ENGLISH("中英日韩", listOf("zh-Hans", "zh-Hant", "ja-JP", "ko-KR", "en-US")),

    @SerialName("en_fast")
    ENGLISH_FAST("仅英文 / 代码（极速）", listOf("en-US")),

    @SerialName("auto_all")
    AUTO_ALL("自动全语种（较慢）", listOf("zh-Hans", "en-US", "zh-Hant", "ja-JP", "ko-KR", "fr-FR", "de-DE", "es-ES", "ru-RU"))
}

@Serializable
enum class TranslationEntryKind {
    @SerialName("text")
    TEXT,

    @SerialName("screenshotVision")
    SCREENSHOT_VISION,

    @SerialName("screenshotOCR")
    SCREENSHOT_OCR,

    @SerialName("webPage")
    WEB_PAGE,

    @SerialName("webSelection")
    WEB_SELECTION,

    @SerialName("liveVoice")
    LIVE_VOICE,

    @SerialName("liveVision")
    LIVE_VISION
}

@Serializable
data class TranslationHistoryItem(
    val id: String = UUID.randomUUID().toString(),
    val timestampEpochMs: Long = System.currentTimeMillis(),
    val kind: TranslationEntryKind,
    val sourceText: String,
    val translatedText: String,
    val detectedSourceLang: String? = null,
    val targetLang: TargetLanguage,
    val modelName: String
)

@Serializable
data class BatchTranslationItem(
    val id: String,
    val text: String
)

@Serializable
data class BatchTranslationResult(
    val id: String,
    val translation: String
)

data class BatchTranslationOutput(
    val results: List<BatchTranslationResult>,
    val detectedSourceLang: TargetLanguage?,
    val effectiveTargetLang: TargetLanguage,
    val modelName: String
)

data class TranslationOutput(
    val translatedText: String,
    val detectedSourceLang: TargetLanguage?,
    val effectiveTargetLang: TargetLanguage,
    val modelName: String,
    val fromCache: Boolean
)

data class StreamTranslationChunk(
    val delta: String,
    val accumulated: String,
    val detectedSourceLang: TargetLanguage?,
    val effectiveTargetLang: TargetLanguage,
    val modelName: String,
    val fromCache: Boolean
)

@Serializable
data class VisionBlockHint(
    val id: String,
    val ocr: String,
    val box: List<Int>
)

data class VisionRefinedBlock(
    val id: String,
    val source: String,
    val translation: String
)

data class VisionExtraBlock(
    val source: String,
    val translation: String,
    val ymin: Int,
    val xmin: Int,
    val ymax: Int,
    val xmax: Int
)

data class VisionImageRefineResult(
    val refined: Map<String, VisionRefinedBlock>,
    val extras: List<VisionExtraBlock>,
    val detectedSourceLang: TargetLanguage?,
    val effectiveTargetLang: TargetLanguage,
    val modelName: String
)
