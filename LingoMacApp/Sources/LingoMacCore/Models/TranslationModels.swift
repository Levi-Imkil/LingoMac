import Foundation

public enum TargetLanguage: String, Codable, CaseIterable, Identifiable, Sendable {
    case auto = "auto"
    case zhHans = "zh-Hans"
    case zhHant = "zh-Hant"
    case en = "en"
    case ja = "ja"
    case ko = "ko"
    case fr = "fr"
    case de = "de"
    case es = "es"
    case ru = "ru"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .auto: return "自动检测"
        case .zhHans: return "简体中文"
        case .zhHant: return "繁体中文"
        case .en: return "English"
        case .ja: return "日本語"
        case .ko: return "한국어"
        case .fr: return "Français"
        case .de: return "Deutsch"
        case .es: return "Español"
        case .ru: return "Русский"
        }
    }

    public var promptName: String {
        switch self {
        case .auto: return "Simplified Chinese"
        case .zhHans: return "Simplified Chinese (简体中文)"
        case .zhHant: return "Traditional Chinese (繁體中文)"
        case .en: return "English"
        case .ja: return "Japanese"
        case .ko: return "Korean"
        case .fr: return "French"
        case .de: return "German"
        case .es: return "Spanish"
        case .ru: return "Russian"
        }
    }

    public static var selectableTargets: [TargetLanguage] {
        allCases.filter { $0 != .auto }
    }

    public static func from(code: String?) -> TargetLanguage? {
        guard let raw = code?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !raw.isEmpty else {
            return nil
        }
        switch raw {
        case "auto": return .auto
        case "zh", "zh-cn", "zh-hans", "zh_cn", "chinese": return .zhHans
        case "zh-tw", "zh-hk", "zh-hant", "zh_tw": return .zhHant
        case "en", "en-us", "en-gb", "english": return .en
        case "ja", "jp", "japanese": return .ja
        case "ko", "kr", "korean": return .ko
        case "fr", "french": return .fr
        case "de", "german": return .de
        case "es", "spanish": return .es
        case "ru", "russian": return .ru
        default: return TargetLanguage(rawValue: raw)
        }
    }
}

public enum TranslationStyle: String, Codable, CaseIterable, Identifiable, Sendable {
    case natural = "natural"
    case technical = "technical"
    case literal = "literal"
    case academic = "academic"
    case custom = "custom"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .natural: return "自然流畅"
        case .technical: return "专业技术"
        case .literal: return "简洁直译"
        case .academic: return "学术严谨"
        case .custom: return "自定义提示词"
        }
    }

    public var guidance: String {
        switch self {
        case .natural:
            return "Translate naturally, idiomatically, and accurately while preserving the original meaning and tone."
        case .technical:
            return "Translate accurately for technical documentation and software engineering. Keep standard technical terms, API identifiers, and code snippets intact."
        case .literal:
            return "Translate concisely and faithfully to the original phrasing without unnecessary embellishment."
        case .academic:
            return "Translate in formal, precise academic prose appropriate for scholarly papers."
        case .custom:
            return ""
        }
    }
}

public enum ScreenshotMode: String, Codable, CaseIterable, Identifiable, Sendable {
    case visionDirect = "vision_direct"
    case ocrThenLLM = "ocr_then_llm"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .visionDirect: return "多模态大模型直接识图翻译"
        case .ocrThenLLM: return "系统 OCR 提取文字 → 文本大模型翻译"
        }
    }
}

public enum OCRLanguagePreset: String, Codable, CaseIterable, Identifiable, Sendable {
    case englishAndChinese = "en_zh"
    case cjkAndEnglish = "cjk_en"
    case englishFast = "en_fast"
    case autoAll = "auto_all"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .englishAndChinese: return "中英混合（推荐・快速）"
        case .cjkAndEnglish: return "中英日韩"
        case .englishFast: return "仅英文 / 代码（极速）"
        case .autoAll: return "自动全语种（较慢）"
        }
    }

    public var recognitionLanguages: [String] {
        switch self {
        case .englishAndChinese:
            // zh-Hans MUST come first in Apple Vision so both Chinese and English/Latin decode cleanly
            return ["zh-Hans", "en-US"]
        case .cjkAndEnglish:
            return ["zh-Hans", "zh-Hant", "ja-JP", "ko-KR", "en-US"]
        case .englishFast:
            return ["en-US"]
        case .autoAll:
            return ["zh-Hans", "en-US", "zh-Hant", "ja-JP", "ko-KR", "fr-FR", "de-DE", "es-ES", "ru-RU"]
        }
    }

    public var usesFastLevel: Bool {
        self == .englishFast
    }

    public var usesAutoDetect: Bool {
        self == .autoAll
    }
}

public enum TranslationEntryKind: String, Codable, Sendable {
    case text
    case screenshotVision
    case screenshotOCR
    case chromePage
    case chromeSelection
}

public struct TranslationHistoryItem: Codable, Identifiable, Equatable, Sendable {
    public var id: UUID
    public var timestamp: Date
    public var kind: TranslationEntryKind
    public var sourceText: String
    public var translatedText: String
    public var detectedSourceLang: String?
    public var targetLang: TargetLanguage
    public var modelName: String

    public init(
        id: UUID = UUID(),
        timestamp: Date = Date(),
        kind: TranslationEntryKind,
        sourceText: String,
        translatedText: String,
        detectedSourceLang: String? = nil,
        targetLang: TargetLanguage,
        modelName: String
    ) {
        self.id = id
        self.timestamp = timestamp
        self.kind = kind
        self.sourceText = sourceText
        self.translatedText = translatedText
        self.detectedSourceLang = detectedSourceLang
        self.targetLang = targetLang
        self.modelName = modelName
    }
}

public struct BatchTranslationItem: Codable, Equatable, Sendable {
    public var id: String
    public var text: String

    public init(id: String, text: String) {
        self.id = id
        self.text = text
    }
}

public struct BatchTranslationResult: Codable, Equatable, Sendable {
    public var id: String
    public var translation: String

    public init(id: String, translation: String) {
        self.id = id
        self.translation = translation
    }
}

public struct TranslationOutput: Equatable, Sendable {
    public var translatedText: String
    public var detectedSourceLang: TargetLanguage?
    public var effectiveTargetLang: TargetLanguage
    public var modelName: String
    public var fromCache: Bool

    public init(
        translatedText: String,
        detectedSourceLang: TargetLanguage?,
        effectiveTargetLang: TargetLanguage,
        modelName: String,
        fromCache: Bool
    ) {
        self.translatedText = translatedText
        self.detectedSourceLang = detectedSourceLang
        self.effectiveTargetLang = effectiveTargetLang
        self.modelName = modelName
        self.fromCache = fromCache
    }
}
