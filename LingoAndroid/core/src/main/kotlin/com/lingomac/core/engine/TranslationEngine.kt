package com.lingomac.core.engine

import com.lingomac.core.llm.LLMException
import com.lingomac.core.llm.LLMProvider
import com.lingomac.core.llm.LLMProviderFactory
import com.lingomac.core.llm.LLMTextRequest
import com.lingomac.core.llm.LLMVisionRequest
import com.lingomac.core.models.AppSettings
import com.lingomac.core.models.BatchTranslationItem
import com.lingomac.core.models.BatchTranslationOutput
import com.lingomac.core.models.BatchTranslationResult
import com.lingomac.core.models.ProviderProfile
import com.lingomac.core.models.ProviderType
import com.lingomac.core.models.StreamTranslationChunk
import com.lingomac.core.models.TargetLanguage
import com.lingomac.core.models.TranslationEntryKind
import com.lingomac.core.models.TranslationHistoryItem
import com.lingomac.core.models.TranslationOutput
import com.lingomac.core.models.VisionBlockHint
import com.lingomac.core.models.VisionImageRefineResult
import com.lingomac.core.models.VisionRefinedBlock
import com.lingomac.core.storage.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class TranslationEngine(
    private val settingsStore: SettingsStore,
    private val detector: LanguageDetector = LanguageDetector(),
    private val promptBuilder: PromptBuilder = PromptBuilder(),
    private val cache: TranslationCache = TranslationCache(),
    private val providerResolver: (ProviderType) -> LLMProvider = { LLMProviderFactory.makeProvider(it) }
) {
    fun currentSettings(): AppSettings = settingsStore.settings

    suspend fun clearCache() {
        cache.clear()
    }

    suspend fun translateText(
        text: String,
        requestedTarget: TargetLanguage = TargetLanguage.AUTO,
        profileOverride: ProviderProfile? = null,
        recordKind: TranslationEntryKind? = TranslationEntryKind.TEXT,
        sourceLanguageHint: TargetLanguage = TargetLanguage.AUTO
    ): TranslationOutput {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw LLMException.EmptyResponse()

        val settings = settingsStore.settings
        val profile = profileOverride ?: settings.activeProfile ?: throw LLMException.MissingProfile()
        val (detected, effectiveTarget) = detector.resolveTargetLanguage(
            text = trimmed,
            requestedTarget = requestedTarget,
            defaultTarget = settings.defaultTargetLanguage,
            autoChineseToEnglish = settings.autoChineseToEnglish,
            chineseTargetLanguage = settings.chineseTargetLanguage,
            sourceLanguageHint = sourceLanguageHint
        )

        val styleKey = "${settings.translationStyle.name}:src:${sourceLanguageHint.code}:${settings.customSystemPrompt.hashCode()}"
        val cacheKey = TranslationCache.makeKey(
            text = trimmed,
            targetLang = effectiveTarget,
            model = "${profile.providerType.serialValue}/${profile.model}/think:${profile.enableThinking}",
            styleKey = styleKey
        )

        cache.get(cacheKey)?.let { cached ->
            return TranslationOutput(
                translatedText = cached,
                detectedSourceLang = detected,
                effectiveTargetLang = effectiveTarget,
                modelName = profile.model,
                fromCache = true
            )
        }

        val apiKey = settingsStore.apiKey(profile.id)
        val provider = providerResolver(profile.providerType)
        val explicitSource = sourceLanguageHint.takeIf { it != TargetLanguage.AUTO }
        val sysPrompt = promptBuilder.systemPrompt(effectiveTarget, settings.translationStyle, settings.customSystemPrompt, explicitSource)
        val usrPrompt = promptBuilder.userPrompt(trimmed, effectiveTarget)

        val translated = provider.translateText(
            LLMTextRequest(sysPrompt, usrPrompt, profile.temperature),
            profile,
            apiKey
        ).trim()

        cache.set(translated, cacheKey)

        if (recordKind != null) {
            settingsStore.appendHistory(
                TranslationHistoryItem(
                    kind = recordKind,
                    sourceText = trimmed,
                    translatedText = translated,
                    detectedSourceLang = detected?.displayName,
                    targetLang = effectiveTarget,
                    modelName = profile.model
                )
            )
        }

        return TranslationOutput(
            translatedText = translated,
            detectedSourceLang = detected,
            effectiveTargetLang = effectiveTarget,
            modelName = profile.model,
            fromCache = false
        )
    }

    fun streamTranslateText(
        text: String,
        requestedTarget: TargetLanguage = TargetLanguage.AUTO,
        profileOverride: ProviderProfile? = null,
        recordKind: TranslationEntryKind? = TranslationEntryKind.TEXT,
        sourceLanguageHint: TargetLanguage = TargetLanguage.AUTO
    ): Flow<StreamTranslationChunk> = flow {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw LLMException.EmptyResponse()

        val settings = settingsStore.settings
        val profile = profileOverride ?: settings.activeProfile ?: throw LLMException.MissingProfile()
        val (detected, effectiveTarget) = detector.resolveTargetLanguage(
            text = trimmed,
            requestedTarget = requestedTarget,
            defaultTarget = settings.defaultTargetLanguage,
            autoChineseToEnglish = settings.autoChineseToEnglish,
            chineseTargetLanguage = settings.chineseTargetLanguage,
            sourceLanguageHint = sourceLanguageHint
        )

        val styleKey = "${settings.translationStyle.name}:src:${sourceLanguageHint.code}:${settings.customSystemPrompt.hashCode()}"
        val cacheKey = TranslationCache.makeKey(
            text = trimmed,
            targetLang = effectiveTarget,
            model = "${profile.providerType.serialValue}/${profile.model}/think:${profile.enableThinking}",
            styleKey = styleKey
        )

        cache.get(cacheKey)?.let { cached ->
            emit(
                StreamTranslationChunk(
                    delta = cached,
                    accumulated = cached,
                    detectedSourceLang = detected,
                    effectiveTargetLang = effectiveTarget,
                    modelName = profile.model,
                    fromCache = true
                )
            )
            return@flow
        }

        val apiKey = settingsStore.apiKey(profile.id)
        val provider = providerResolver(profile.providerType)
        val explicitSource = sourceLanguageHint.takeIf { it != TargetLanguage.AUTO }
        val sysPrompt = promptBuilder.systemPrompt(effectiveTarget, settings.translationStyle, settings.customSystemPrompt, explicitSource)
        val usrPrompt = promptBuilder.userPrompt(trimmed, effectiveTarget)

        val accumulated = StringBuilder()
        provider.streamTranslateText(
            LLMTextRequest(sysPrompt, usrPrompt, profile.temperature),
            profile,
            apiKey
        ).collect { delta ->
            accumulated.append(delta)
            emit(
                StreamTranslationChunk(
                    delta = delta,
                    accumulated = accumulated.toString(),
                    detectedSourceLang = detected,
                    effectiveTargetLang = effectiveTarget,
                    modelName = profile.model,
                    fromCache = false
                )
            )
        }

        val finalText = accumulated.toString().trim()
        if (finalText.isEmpty()) throw LLMException.EmptyResponse()
        cache.set(finalText, cacheKey)

        if (recordKind != null) {
            settingsStore.appendHistory(
                TranslationHistoryItem(
                    kind = recordKind,
                    sourceText = trimmed,
                    translatedText = finalText,
                    detectedSourceLang = detected?.displayName,
                    targetLang = effectiveTarget,
                    modelName = profile.model
                )
            )
        }
    }

    fun streamTranslateImage(
        imageBytes: ByteArray,
        mimeType: String = "image/jpeg",
        requestedTarget: TargetLanguage = TargetLanguage.AUTO,
        profileOverride: ProviderProfile? = null,
        recordKind: TranslationEntryKind? = TranslationEntryKind.SCREENSHOT_VISION,
        sourceLanguageHint: TargetLanguage = TargetLanguage.AUTO
    ): Flow<StreamTranslationChunk> = flow {
        val settings = settingsStore.settings
        val profile = profileOverride ?: settings.effectiveVisionProfile ?: throw LLMException.MissingProfile()
        val explicitSource = sourceLanguageHint.takeIf { it != TargetLanguage.AUTO }
        val effectiveTarget = when {
            requestedTarget != TargetLanguage.AUTO -> requestedTarget
            explicitSource != null -> if (settings.defaultTargetLanguage == TargetLanguage.ZH_HANT) TargetLanguage.ZH_HANT else TargetLanguage.ZH_HANS
            settings.defaultTargetLanguage == TargetLanguage.AUTO -> TargetLanguage.ZH_HANS
            else -> settings.defaultTargetLanguage
        }

        val apiKey = settingsStore.apiKey(profile.id)
        val provider = providerResolver(profile.providerType)
        val sysPrompt = promptBuilder.visionSystemPrompt(effectiveTarget, settings.translationStyle, settings.customSystemPrompt, explicitSource)
        val usrPrompt = promptBuilder.visionUserPrompt(effectiveTarget, explicitSource)

        val accumulated = StringBuilder()
        provider.streamTranslateImage(
            LLMVisionRequest(sysPrompt, usrPrompt, imageBytes, mimeType, profile.temperature),
            profile,
            apiKey
        ).collect { delta ->
            accumulated.append(delta)
            emit(
                StreamTranslationChunk(
                    delta = delta,
                    accumulated = accumulated.toString(),
                    detectedSourceLang = explicitSource,
                    effectiveTargetLang = effectiveTarget,
                    modelName = profile.model,
                    fromCache = false
                )
            )
        }

        val finalText = accumulated.toString().trim()
        if (finalText.isEmpty()) throw LLMException.EmptyResponse()

        if (recordKind != null) {
            settingsStore.appendHistory(
                TranslationHistoryItem(
                    kind = recordKind,
                    sourceText = "[图片截图翻译]",
                    translatedText = finalText,
                    detectedSourceLang = explicitSource?.displayName,
                    targetLang = effectiveTarget,
                    modelName = profile.model
                )
            )
        }
    }

    suspend fun translateBatch(
        items: List<BatchTranslationItem>,
        requestedTarget: TargetLanguage = TargetLanguage.AUTO,
        profileOverride: ProviderProfile? = null
    ): List<BatchTranslationResult> =
        translateBatchWithMeta(
            items = items,
            requestedTarget = requestedTarget,
            profileOverride = profileOverride,
            recordKind = null
        ).results

    suspend fun translateBatchWithMeta(
        items: List<BatchTranslationItem>,
        requestedTarget: TargetLanguage = TargetLanguage.AUTO,
        profileOverride: ProviderProfile? = null,
        recordKind: TranslationEntryKind? = null,
        isImageOcr: Boolean = false,
        sourceLanguageHint: TargetLanguage = TargetLanguage.AUTO
    ): BatchTranslationOutput {
        val settings = settingsStore.settings
        if (items.isEmpty()) {
            return BatchTranslationOutput(
                results = emptyList(),
                detectedSourceLang = null,
                effectiveTargetLang = TargetLanguage.ZH_HANS,
                modelName = (profileOverride ?: settings.activeProfile)?.model.orEmpty()
            )
        }

        val profile = profileOverride ?: settings.activeProfile ?: throw LLMException.MissingProfile()
        val (detected, effectiveTarget) = if (isImageOcr) {
            detector.resolveImageTargetLanguage(
                blocks = items.map { it.text.trim() },
                requestedTarget = requestedTarget,
                defaultTarget = settings.defaultTargetLanguage,
                autoChineseToEnglish = settings.autoChineseToEnglish,
                chineseTargetLanguage = settings.chineseTargetLanguage,
                sourceLanguageHint = sourceLanguageHint
            )
        } else {
            val combinedSource = items.joinToString("\n") { it.text.trim() }.trim()
            detector.resolveTargetLanguage(
                text = combinedSource,
                requestedTarget = requestedTarget,
                defaultTarget = settings.defaultTargetLanguage,
                autoChineseToEnglish = settings.autoChineseToEnglish,
                chineseTargetLanguage = settings.chineseTargetLanguage,
                sourceLanguageHint = sourceLanguageHint
            )
        }

        val apiKey = settingsStore.apiKey(profile.id)
        val provider = providerResolver(profile.providerType)
        val explicitSource = sourceLanguageHint.takeIf { it != TargetLanguage.AUTO }
        val sysPrompt = if (isImageOcr) {
            promptBuilder.ocrBatchSystemPrompt(effectiveTarget, settings.translationStyle, explicitSource)
        } else {
            promptBuilder.batchSystemPrompt(effectiveTarget, settings.translationStyle)
        }
        val chunkSize = if (isImageOcr) 12 else 20
        val allResults = mutableListOf<BatchTranslationResult>()

        for (chunk in items.chunked(chunkSize)) {
            val usrPrompt = promptBuilder.batchUserPrompt(chunk)
            val parsed = runCatching {
                val raw = provider.translateText(
                    LLMTextRequest(sysPrompt, usrPrompt, profile.temperature),
                    profile,
                    apiKey
                )
                PromptBuilder.parseBatchResponse(raw, chunk)
            }.getOrNull()

            if (parsed != null) {
                val merged = parsed.filterValues { it.isNotBlank() }.toMutableMap()
                val missing = chunk.filter { merged[it.id].isNullOrBlank() }
                if (missing.isNotEmpty()) {
                    if (missing.size >= 2) {
                        val retryParsed = runCatching {
                            val retryRaw = provider.translateText(
                                LLMTextRequest(sysPrompt, promptBuilder.batchUserPrompt(missing), profile.temperature),
                                profile,
                                apiKey
                            )
                            PromptBuilder.parseBatchResponse(retryRaw, missing)
                        }.getOrNull()
                        retryParsed?.forEach { (id, value) ->
                            if (value.isNotBlank()) merged[id] = value
                        }
                    }
                    for (item in missing) {
                        if (merged[item.id].isNullOrBlank()) {
                            val singleText = runCatching {
                                translateText(
                                    text = item.text,
                                    requestedTarget = effectiveTarget,
                                    profileOverride = profile,
                                    recordKind = null,
                                    sourceLanguageHint = sourceLanguageHint
                                ).translatedText
                            }.getOrNull()
                            if (!singleText.isNullOrBlank()) {
                                merged[item.id] = singleText
                            }
                        }
                    }
                }
                for (item in chunk) {
                    allResults.add(
                        BatchTranslationResult(
                            id = item.id,
                            translation = merged[item.id]?.takeIf { it.isNotBlank() } ?: item.text
                        )
                    )
                }
            } else {
                // Graceful fallback: translate items individually if batch JSON wasn't followed
                for (item in chunk) {
                    val single = translateText(
                        text = item.text,
                        requestedTarget = effectiveTarget,
                        profileOverride = profile,
                        recordKind = null,
                        sourceLanguageHint = sourceLanguageHint
                    )
                    allResults.add(BatchTranslationResult(id = item.id, translation = single.translatedText))
                }
            }
        }

        val combinedTranslated = allResults.joinToString("\n\n") { it.translation.trim() }.trim()
        if (recordKind != null && combinedTranslated.isNotEmpty()) {
            settingsStore.appendHistory(
                TranslationHistoryItem(
                    kind = recordKind,
                    sourceText = items.joinToString("\n\n") { it.text.trim() }.trim(),
                    translatedText = combinedTranslated,
                    detectedSourceLang = detected?.displayName,
                    targetLang = effectiveTarget,
                    modelName = profile.model
                )
            )
        }

        return BatchTranslationOutput(
            results = allResults,
            detectedSourceLang = detected,
            effectiveTargetLang = effectiveTarget,
            modelName = profile.model
        )
    }

    suspend fun refineImageBlocksWithVision(
        imageBytes: ByteArray,
        mimeType: String = "image/jpeg",
        hints: List<VisionBlockHint>,
        requestedTarget: TargetLanguage = TargetLanguage.AUTO,
        profileOverride: ProviderProfile? = null,
        recordKind: TranslationEntryKind? = TranslationEntryKind.SCREENSHOT_VISION,
        sourceLanguageHint: TargetLanguage = TargetLanguage.AUTO
    ): VisionImageRefineResult? {
        val settings = settingsStore.settings
        val profile = profileOverride ?: settings.effectiveVisionProfile ?: throw LLMException.MissingProfile()
        if (!profile.supportsVision) return null

        val explicitSource = sourceLanguageHint.takeIf { it != TargetLanguage.AUTO }
        val (detected, effectiveTarget) = if (hints.isNotEmpty()) {
            detector.resolveImageTargetLanguage(
                blocks = hints.map { it.ocr },
                requestedTarget = requestedTarget,
                defaultTarget = settings.defaultTargetLanguage,
                autoChineseToEnglish = settings.autoChineseToEnglish,
                chineseTargetLanguage = settings.chineseTargetLanguage,
                sourceLanguageHint = sourceLanguageHint
            )
        } else {
            val fallbackTarget = when {
                requestedTarget != TargetLanguage.AUTO -> requestedTarget
                explicitSource != null -> if (settings.defaultTargetLanguage == TargetLanguage.ZH_HANT) TargetLanguage.ZH_HANT else TargetLanguage.ZH_HANS
                settings.defaultTargetLanguage == TargetLanguage.AUTO -> TargetLanguage.ZH_HANS
                else -> settings.defaultTargetLanguage
            }
            explicitSource to fallbackTarget
        }

        val apiKey = settingsStore.apiKey(profile.id)
        val provider = providerResolver(profile.providerType)
        val sysPrompt = promptBuilder.visionRefineSystemPrompt(effectiveTarget, settings.translationStyle, explicitSource)
        val usrPrompt = promptBuilder.visionRefineUserPrompt(hints, effectiveTarget)

        val accumulated = StringBuilder()
        provider.streamTranslateImage(
            LLMVisionRequest(sysPrompt, usrPrompt, imageBytes, mimeType, profile.temperature),
            profile,
            apiKey
        ).collect { delta ->
            accumulated.append(delta)
        }

        val parsed = PromptBuilder.parseVisionRefineResponse(accumulated.toString()) ?: return null
        val mergedRefined = parsed.first.toMutableMap()
        val extras = parsed.second

        if (hints.isNotEmpty()) {
            val missingHints = hints.filter { hint ->
                mergedRefined[hint.id]?.translation.isNullOrBlank()
            }
            if (missingHints.isNotEmpty()) {
                val fallbackProfile = settings.activeProfile ?: profile
                val fallbackBatch = runCatching {
                    translateBatchWithMeta(
                        items = missingHints.map { BatchTranslationItem(id = it.id, text = it.ocr) },
                        requestedTarget = effectiveTarget,
                        profileOverride = fallbackProfile,
                        recordKind = null,
                        isImageOcr = true,
                        sourceLanguageHint = sourceLanguageHint
                    )
                }.getOrNull()
                fallbackBatch?.results?.forEach { res ->
                    if (res.translation.isNotBlank()) {
                        val orig = missingHints.firstOrNull { it.id == res.id }?.ocr.orEmpty()
                        mergedRefined[res.id] = VisionRefinedBlock(
                            id = res.id,
                            source = orig,
                            translation = res.translation
                        )
                    }
                }
            }
        }

        val allSources = buildList {
            for (hint in hints) {
                add(mergedRefined[hint.id]?.source?.ifBlank { hint.ocr } ?: hint.ocr)
            }
            for (ex in extras) add(ex.source)
        }.joinToString("\n\n").trim()

        val allTranslations = buildList {
            for (hint in hints) {
                mergedRefined[hint.id]?.translation?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            for (ex in extras) add(ex.translation)
        }.joinToString("\n\n").trim()

        if (recordKind != null && allTranslations.isNotEmpty()) {
            settingsStore.appendHistory(
                TranslationHistoryItem(
                    kind = recordKind,
                    sourceText = allSources.ifEmpty { "[图片识图翻译]" },
                    translatedText = allTranslations,
                    detectedSourceLang = detected?.displayName,
                    targetLang = effectiveTarget,
                    modelName = profile.model
                )
            )
        }

        return VisionImageRefineResult(
            refined = mergedRefined,
            extras = extras,
            detectedSourceLang = detected,
            effectiveTargetLang = effectiveTarget,
            modelName = profile.model
        )
    }

    suspend fun testConnection(profile: ProviderProfile, apiKey: String): String {
        val provider = providerResolver(profile.providerType)
        return provider.testConnection(profile, apiKey)
    }
}
