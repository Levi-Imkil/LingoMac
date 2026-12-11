import Foundation
import NaturalLanguage

public struct LanguageDetector: Sendable {
    public init() {}

    public func detect(_ text: String) -> TargetLanguage? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        // Fast CJK heuristic for short phrases where NLLanguageRecognizer can be uncertain
        let scalars = trimmed.unicodeScalars
        var cjkCount = 0
        var kanaCount = 0
        var hangulCount = 0
        var latinCount = 0

        for scalar in scalars {
            let v = scalar.value
            if (0x3040...0x309F).contains(v) || (0x30A0...0x30FF).contains(v) {
                kanaCount += 1
            } else if (0xAC00...0xD7AF).contains(v) || (0x1100...0x11FF).contains(v) {
                hangulCount += 1
            } else if (0x4E00...0x9FFF).contains(v) || (0x3400...0x4DBF).contains(v) {
                cjkCount += 1
            } else if (0x0041...0x005A).contains(v) || (0x0061...0x007A).contains(v) {
                latinCount += 1
            }
        }

        if kanaCount > 0 { return .ja }
        if hangulCount > 0 && hangulCount >= cjkCount { return .ko }

        let recognizer = NLLanguageRecognizer()
        recognizer.processString(trimmed)
        if let dominant = recognizer.dominantLanguage {
            switch dominant {
            case .simplifiedChinese: return .zhHans
            case .traditionalChinese: return .zhHant
            case .english: return .en
            case .japanese: return .ja
            case .korean: return .ko
            case .french: return .fr
            case .german: return .de
            case .spanish: return .es
            case .russian: return .ru
            default: break
            }
        }

        if cjkCount > 0 && cjkCount >= latinCount {
            return .zhHans
        }
        if latinCount > 0 {
            return .en
        }
        return nil
    }

    public func resolveTargetLanguage(
        for text: String,
        requestedTarget: TargetLanguage,
        defaultTarget: TargetLanguage = .zhHans,
        autoChineseToEnglish: Bool = true
    ) -> (detected: TargetLanguage?, effectiveTarget: TargetLanguage) {
        let detected = detect(text)

        if requestedTarget != .auto {
            return (detected, requestedTarget)
        }

        // Default rule: non-Chinese -> defaultTarget (Simplified Chinese)
        if let detected, (detected == .zhHans || detected == .zhHant) {
            if autoChineseToEnglish && (defaultTarget == .zhHans || defaultTarget == .zhHant) {
                return (detected, .en)
            }
        }
        return (detected, defaultTarget == .auto ? .zhHans : defaultTarget)
    }
}
