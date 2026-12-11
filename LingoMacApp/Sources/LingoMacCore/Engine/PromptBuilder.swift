import Foundation

public struct PromptBuilder: Sendable {
    public init() {}

    public func systemPrompt(
        targetLanguage: TargetLanguage,
        style: TranslationStyle,
        customPrompt: String
    ) -> String {
        if style == .custom {
            let trimmed = customPrompt.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty {
                return trimmed.replacingOccurrences(of: "{{target_language}}", with: targetLanguage.promptName)
            }
        }

        return """
        You are a professional translator.
        Target language: \(targetLanguage.promptName).
        Style guidance: \(style.guidance)
        Rules:
        1. Output ONLY the translated text without explanations, notes, or surrounding quotes.
        2. Preserve original paragraph breaks, markdown formatting, code blocks, and URLs.
        3. Keep proper nouns, product names, and code identifiers unchanged when appropriate.
        """
    }

    public func userPrompt(text: String, targetLanguage: TargetLanguage) -> String {
        """
        Translate the following text into \(targetLanguage.promptName):

        \(text)
        """
    }

    public func visionSystemPrompt(
        targetLanguage: TargetLanguage,
        style: TranslationStyle,
        customPrompt: String
    ) -> String {
        let base = systemPrompt(targetLanguage: targetLanguage, style: style, customPrompt: customPrompt)
        return """
        \(base)
        You are translating text captured in a screenshot.
        Extract all readable text in logical reading order and translate it directly into \(targetLanguage.promptName).
        If there is no readable text in the image, reply concisely stating that no readable text was found.
        """
    }

    public func visionUserPrompt(targetLanguage: TargetLanguage) -> String {
        "Read the text in this screenshot and translate it into \(targetLanguage.promptName). Output only the clean translation preserving paragraph structure."
    }

    public func batchSystemPrompt(targetLanguage: TargetLanguage, style: TranslationStyle) -> String {
        """
        You are a professional webpage translator.
        Target language: \(targetLanguage.promptName).
        Style guidance: \(style.guidance)
        You will receive a JSON array of items, each with "id" and "text".
        Return ONLY a valid JSON object in the exact schema:
        {"translations": [{"id": "<same id>", "translation": "<translated text>"}]}
        Rules:
        1. Preserve every item's exact "id" and order.
        2. Do not wrap the JSON in markdown fences or add any commentary.
        3. Keep inline code, numbers, and proper nouns accurate.
        """
    }

    public func batchUserPrompt(items: [BatchTranslationItem]) -> String {
        guard let data = try? JSONEncoder().encode(items),
              let json = String(data: data, encoding: .utf8) else {
            return "[]"
        }
        return json
    }

    public static func parseBatchResponse(
        raw: String,
        expectedItems: [BatchTranslationItem]
    ) -> [String: String]? {
        let cleaned = stripCodeFences(raw)
        guard let data = cleaned.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) else {
            return nil
        }

        var result: [String: String] = [:]

        if let dict = obj as? [String: Any] {
            if let list = dict["translations"] as? [[String: Any]] {
                for entry in list {
                    if let id = entry["id"] as? String, let translation = entry["translation"] as? String {
                        result[id] = translation.trimmingCharacters(in: .whitespacesAndNewlines)
                    }
                }
            } else {
                // Fallback: flat {"id": "translated"} dictionary
                for item in expectedItems {
                    if let val = dict[item.id] as? String {
                        result[item.id] = val.trimmingCharacters(in: .whitespacesAndNewlines)
                    }
                }
            }
        } else if let list = obj as? [[String: Any]] {
            for entry in list {
                if let id = entry["id"] as? String, let translation = entry["translation"] as? String {
                    result[id] = translation.trimmingCharacters(in: .whitespacesAndNewlines)
                }
            }
        }

        guard !result.isEmpty else { return nil }
        return result
    }

    private static func stripCodeFences(_ raw: String) -> String {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.hasPrefix("```") {
            if let firstNewline = text.firstIndex(of: "\n") {
                text = String(text[text.index(after: firstNewline)...])
            }
            if text.hasSuffix("```") {
                text = String(text.dropLast(3))
            }
            text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        // Extract outermost JSON object/array if model added prefix/suffix text
        if let firstBrace = text.firstIndex(of: "{"), let lastBrace = text.lastIndex(of: "}") {
            if firstBrace < lastBrace {
                return String(text[firstBrace...lastBrace])
            }
        }
        if let firstBracket = text.firstIndex(of: "["), let lastBracket = text.lastIndex(of: "]") {
            if firstBracket < lastBracket {
                return String(text[firstBracket...lastBracket])
            }
        }
        return text
    }
}
