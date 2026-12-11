import Foundation

public struct StreamTranslationChunk: Sendable {
    public var delta: String
    public var accumulated: String
    public var detectedSourceLang: TargetLanguage?
    public var effectiveTargetLang: TargetLanguage
    public var modelName: String
    public var fromCache: Bool

    public init(
        delta: String,
        accumulated: String,
        detectedSourceLang: TargetLanguage?,
        effectiveTargetLang: TargetLanguage,
        modelName: String,
        fromCache: Bool
    ) {
        self.delta = delta
        self.accumulated = accumulated
        self.detectedSourceLang = detectedSourceLang
        self.effectiveTargetLang = effectiveTargetLang
        self.modelName = modelName
        self.fromCache = fromCache
    }
}

public final class TranslationEngine: @unchecked Sendable {
    private let settingsStore: SettingsStore
    private let detector: LanguageDetector
    private let promptBuilder: PromptBuilder
    private let cache: TranslationCache
    private let providerResolver: @Sendable (ProviderType) -> any LLMProvider

    public init(
        settingsStore: SettingsStore,
        detector: LanguageDetector = LanguageDetector(),
        promptBuilder: PromptBuilder = PromptBuilder(),
        cache: TranslationCache = TranslationCache(),
        providerResolver: @escaping @Sendable (ProviderType) -> any LLMProvider = {
            LLMProviderFactory.makeProvider(for: $0)
        }
    ) {
        self.settingsStore = settingsStore
        self.detector = detector
        self.promptBuilder = promptBuilder
        self.cache = cache
        self.providerResolver = providerResolver
    }

    public func currentSettings() -> AppSettings {
        settingsStore.settings
    }

    public func clearCache() async {
        await cache.clear()
    }

    public func translateText(
        _ text: String,
        requestedTarget: TargetLanguage = .auto,
        profileOverride: ProviderProfile? = nil,
        recordKind: TranslationEntryKind? = .text
    ) async throws -> TranslationOutput {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            throw LLMError.emptyResponse
        }

        let settings = settingsStore.settings
        guard let profile = profileOverride ?? settings.activeProfile else {
            throw LLMError.missingProfile
        }

        let resolved = detector.resolveTargetLanguage(
            for: trimmed,
            requestedTarget: requestedTarget,
            defaultTarget: settings.defaultTargetLanguage,
            autoChineseToEnglish: settings.autoChineseToEnglish
        )

        let styleKey = "\(settings.translationStyle.rawValue):\(settings.customSystemPrompt.hashValue)"
        let cacheKey = TranslationCache.makeKey(
            text: trimmed,
            targetLang: resolved.effectiveTarget,
            model: "\(profile.providerType.rawValue)/\(profile.model)/think:\(profile.enableThinking)",
            styleKey: styleKey
        )

        if let cached = await cache.get(cacheKey) {
            return TranslationOutput(
                translatedText: cached,
                detectedSourceLang: resolved.detected,
                effectiveTargetLang: resolved.effectiveTarget,
                modelName: profile.model,
                fromCache: true
            )
        }

        let apiKey = settingsStore.apiKey(for: profile.id)
        let provider = providerResolver(profile.providerType)
        let sysPrompt = promptBuilder.systemPrompt(
            targetLanguage: resolved.effectiveTarget,
            style: settings.translationStyle,
            customPrompt: settings.customSystemPrompt
        )
        let usrPrompt = promptBuilder.userPrompt(text: trimmed, targetLanguage: resolved.effectiveTarget)

        let translated = try await provider.translateText(
            LLMTextRequest(systemPrompt: sysPrompt, userPrompt: usrPrompt, temperature: profile.temperature),
            profile: profile,
            apiKey: apiKey
        )

        await cache.set(translated, forKey: cacheKey)

        if let kind = recordKind {
            settingsStore.appendHistory(
                TranslationHistoryItem(
                    kind: kind,
                    sourceText: trimmed,
                    translatedText: translated,
                    detectedSourceLang: resolved.detected?.displayName,
                    targetLang: resolved.effectiveTarget,
                    modelName: profile.model
                )
            )
        }

        return TranslationOutput(
            translatedText: translated,
            detectedSourceLang: resolved.detected,
            effectiveTargetLang: resolved.effectiveTarget,
            modelName: profile.model,
            fromCache: false
        )
    }

    public func streamTranslateText(
        _ text: String,
        requestedTarget: TargetLanguage = .auto,
        profileOverride: ProviderProfile? = nil,
        recordKind: TranslationEntryKind? = .text
    ) -> AsyncThrowingStream<StreamTranslationChunk, Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !trimmed.isEmpty else {
                        throw LLMError.emptyResponse
                    }

                    let settings = settingsStore.settings
                    guard let profile = profileOverride ?? settings.activeProfile else {
                        throw LLMError.missingProfile
                    }

                    let resolved = detector.resolveTargetLanguage(
                        for: trimmed,
                        requestedTarget: requestedTarget,
                        defaultTarget: settings.defaultTargetLanguage,
                        autoChineseToEnglish: settings.autoChineseToEnglish
                    )

                    let styleKey = "\(settings.translationStyle.rawValue):\(settings.customSystemPrompt.hashValue)"
                    let cacheKey = TranslationCache.makeKey(
                        text: trimmed,
                        targetLang: resolved.effectiveTarget,
                        model: "\(profile.providerType.rawValue)/\(profile.model)",
                        styleKey: styleKey
                    )

                    if let cached = await cache.get(cacheKey) {
                        continuation.yield(
                            StreamTranslationChunk(
                                delta: cached,
                                accumulated: cached,
                                detectedSourceLang: resolved.detected,
                                effectiveTargetLang: resolved.effectiveTarget,
                                modelName: profile.model,
                                fromCache: true
                            )
                        )
                        continuation.finish()
                        return
                    }

                    let apiKey = settingsStore.apiKey(for: profile.id)
                    let provider = providerResolver(profile.providerType)
                    let sysPrompt = promptBuilder.systemPrompt(
                        targetLanguage: resolved.effectiveTarget,
                        style: settings.translationStyle,
                        customPrompt: settings.customSystemPrompt
                    )
                    let usrPrompt = promptBuilder.userPrompt(text: trimmed, targetLanguage: resolved.effectiveTarget)

                    var accumulated = ""
                    let stream = provider.streamTranslateText(
                        LLMTextRequest(systemPrompt: sysPrompt, userPrompt: usrPrompt, temperature: profile.temperature),
                        profile: profile,
                        apiKey: apiKey
                    )

                    for try await delta in stream {
                        try Task.checkCancellation()
                        accumulated += delta
                        continuation.yield(
                            StreamTranslationChunk(
                                delta: delta,
                                accumulated: accumulated,
                                detectedSourceLang: resolved.detected,
                                effectiveTargetLang: resolved.effectiveTarget,
                                modelName: profile.model,
                                fromCache: false
                            )
                        )
                    }

                    let finalText = accumulated.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !finalText.isEmpty {
                        await cache.set(finalText, forKey: cacheKey)
                        if let kind = recordKind {
                            settingsStore.appendHistory(
                                TranslationHistoryItem(
                                    kind: kind,
                                    sourceText: trimmed,
                                    translatedText: finalText,
                                    detectedSourceLang: resolved.detected?.displayName,
                                    targetLang: resolved.effectiveTarget,
                                    modelName: profile.model
                                )
                            )
                        }
                    }

                    continuation.finish()
                } catch is CancellationError {
                    continuation.finish(throwing: LLMError.cancelled)
                } catch {
                    continuation.finish(throwing: error)
                }
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    public func streamTranslateImage(
        imageData: Data,
        mimeType: String = "image/jpeg",
        requestedTarget: TargetLanguage = .auto,
        profileOverride: ProviderProfile? = nil
    ) -> AsyncThrowingStream<StreamTranslationChunk, Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    let settings = settingsStore.settings
                    guard let profile = profileOverride ?? settings.effectiveVisionProfile else {
                        throw LLMError.missingProfile
                    }
                    let target = requestedTarget == .auto ? settings.defaultTargetLanguage : requestedTarget
                    let effectiveTarget = target == .auto ? .zhHans : target

                    let apiKey = settingsStore.apiKey(for: profile.id)
                    let provider = providerResolver(profile.providerType)
                    let sysPrompt = promptBuilder.visionSystemPrompt(
                        targetLanguage: effectiveTarget,
                        style: settings.translationStyle,
                        customPrompt: settings.customSystemPrompt
                    )
                    let usrPrompt = promptBuilder.visionUserPrompt(targetLanguage: effectiveTarget)

                    var accumulated = ""
                    let stream = provider.streamTranslateImage(
                        LLMVisionRequest(
                            systemPrompt: sysPrompt,
                            userPrompt: usrPrompt,
                            imageData: imageData,
                            mimeType: mimeType,
                            temperature: profile.temperature
                        ),
                        profile: profile,
                        apiKey: apiKey
                    )

                    for try await delta in stream {
                        try Task.checkCancellation()
                        accumulated += delta
                        continuation.yield(
                            StreamTranslationChunk(
                                delta: delta,
                                accumulated: accumulated,
                                detectedSourceLang: nil,
                                effectiveTargetLang: effectiveTarget,
                                modelName: profile.model,
                                fromCache: false
                            )
                        )
                    }

                    let finalText = accumulated.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !finalText.isEmpty {
                        settingsStore.appendHistory(
                            TranslationHistoryItem(
                                kind: .screenshotVision,
                                sourceText: "[截图多模态直译]",
                                translatedText: finalText,
                                detectedSourceLang: nil,
                                targetLang: effectiveTarget,
                                modelName: profile.model
                            )
                        )
                    }

                    continuation.finish()
                } catch is CancellationError {
                    continuation.finish(throwing: LLMError.cancelled)
                } catch {
                    continuation.finish(throwing: error)
                }
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    public func translateBatch(
        items: [BatchTranslationItem],
        requestedTarget: TargetLanguage = .auto
    ) async throws -> [BatchTranslationResult] {
        guard !items.isEmpty else { return [] }

        let settings = settingsStore.settings
        guard let profile = settings.effectiveWebProfile else {
            throw LLMError.missingProfile
        }

        let target = requestedTarget == .auto ? settings.defaultTargetLanguage : requestedTarget
        let effectiveTarget = target == .auto ? .zhHans : target
        let styleKey = "batch:\(settings.translationStyle.rawValue)"

        var resultsByID: [String: String] = [:]
        var uncached: [BatchTranslationItem] = []

        for item in items {
            let trimmed = item.text.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty {
                resultsByID[item.id] = ""
                continue
            }
            let key = TranslationCache.makeKey(
                text: trimmed,
                targetLang: effectiveTarget,
                model: "\(profile.providerType.rawValue)/\(profile.model)",
                styleKey: styleKey
            )
            if let cached = await cache.get(key) {
                resultsByID[item.id] = cached
            } else {
                uncached.append(BatchTranslationItem(id: item.id, text: trimmed))
            }
        }

        if !uncached.isEmpty {
            let apiKey = settingsStore.apiKey(for: profile.id)
            let provider = providerResolver(profile.providerType)

            if uncached.count == 1 {
                let single = uncached[0]
                let output = try await translateText(
                    single.text,
                    requestedTarget: effectiveTarget,
                    profileOverride: profile,
                    recordKind: nil
                )
                resultsByID[single.id] = output.translatedText
            } else {
                let sysPrompt = promptBuilder.batchSystemPrompt(
                    targetLanguage: effectiveTarget,
                    style: settings.translationStyle
                )
                let usrPrompt = promptBuilder.batchUserPrompt(items: uncached)

                let raw = try await provider.translateText(
                    LLMTextRequest(systemPrompt: sysPrompt, userPrompt: usrPrompt, temperature: profile.temperature),
                    profile: profile,
                    apiKey: apiKey
                )

                if let parsed = PromptBuilder.parseBatchResponse(raw: raw, expectedItems: uncached) {
                    for item in uncached {
                        if let translated = parsed[item.id] {
                            resultsByID[item.id] = translated
                            let key = TranslationCache.makeKey(
                                text: item.text,
                                targetLang: effectiveTarget,
                                model: "\(profile.providerType.rawValue)/\(profile.model)",
                                styleKey: styleKey
                            )
                            await cache.set(translated, forKey: key)
                        }
                    }
                }

                // Fallback for any item missing from batch JSON
                for item in uncached where resultsByID[item.id] == nil {
                    let singleOut = try await translateText(
                        item.text,
                        requestedTarget: effectiveTarget,
                        profileOverride: profile,
                        recordKind: nil
                    )
                    resultsByID[item.id] = singleOut.translatedText
                }
            }
        }

        return items.map { BatchTranslationResult(id: $0.id, translation: resultsByID[$0.id] ?? "") }
    }

    public func testConnection(profile: ProviderProfile, apiKey: String) async throws -> String {
        let provider = providerResolver(profile.providerType)
        return try await provider.testConnection(profile: profile, apiKey: apiKey)
    }
}
