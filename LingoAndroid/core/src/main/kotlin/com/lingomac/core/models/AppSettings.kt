package com.lingomac.core.models

import kotlinx.serialization.Serializable

@Serializable
data class AppSettings(
    val profiles: List<ProviderProfile> = defaultProfiles(),
    val activeProfileID: String? = null,
    val visionProfileID: String? = null,
    val webProfileID: String? = null,

    val liveProfiles: List<LiveProviderProfile> = defaultLiveProfiles(),
    val activeLiveProfileID: String? = null,

    val defaultTargetLanguage: TargetLanguage = TargetLanguage.ZH_HANS,
    val autoChineseToEnglish: Boolean = true,
    val foreignSourceLanguage: TargetLanguage = TargetLanguage.AUTO,
    val chineseTargetLanguage: TargetLanguage = TargetLanguage.EN,
    val translationStyle: TranslationStyle = TranslationStyle.NATURAL,
    val customSystemPrompt: String = "",

    val screenshotMode: ScreenshotMode = ScreenshotMode.VISION_DIRECT,
    val screenshotMaxDimension: Int = 1600,
    val ocrLanguagePreset: OCRLanguagePreset = OCRLanguagePreset.ENGLISH_AND_CHINESE,
    val ocrUseLanguageCorrection: Boolean = false,

    val webBatchConcurrency: Int = 3,
    val webBatchMaxItems: Int = 4,
    val webBatchMaxChars: Int = 900,

    val floatingOverlayEnabled: Boolean = false,
    val launchAtBoot: Boolean = false,
    val maxHistoryCount: Int = 100,

    val autoCheckUpdates: Boolean = true,
    val updateCheckInterval: UpdateCheckInterval = UpdateCheckInterval.DAILY,
    val updateRepository: String = "Levi-Imkil/LingoMac",
    val ignoredUpdateVersion: String? = null,
    val lastUpdateCheckAtEpochMs: Long? = null
) {
    val activeProfile: ProviderProfile?
        get() = profiles.firstOrNull { it.id == activeProfileID } ?: profiles.firstOrNull()

    val effectiveVisionProfile: ProviderProfile?
        get() {
            visionProfileID?.let { id ->
                profiles.firstOrNull { it.id == id }?.let { return it }
            }
            activeProfile?.takeIf { it.supportsVision }?.let { return it }
            return profiles.firstOrNull { it.supportsVision } ?: activeProfile
        }

    val effectiveWebProfile: ProviderProfile?
        get() = webProfileID?.let { id -> profiles.firstOrNull { it.id == id } } ?: activeProfile

    val activeLiveProfile: LiveProviderProfile?
        get() = liveProfiles.firstOrNull { it.id == activeLiveProfileID } ?: liveProfiles.firstOrNull()

    fun normalized(): AppSettings {
        val migratedLiveProfiles = liveProfiles.map { profile ->
            if (profile.protocolType == LiveProtocolType.GEMINI_LIVE &&
                profile.model.trim() in LiveProviderProfile.RETIRED_GEMINI_LIVE_MODELS
            ) {
                profile.copy(model = LiveProviderProfile.GEMINI_LIVE_DEFAULT_MODEL)
            } else {
                profile
            }
        }
        return copy(
            liveProfiles = migratedLiveProfiles,
            activeProfileID = activeProfileID ?: profiles.firstOrNull()?.id,
            activeLiveProfileID = activeLiveProfileID ?: migratedLiveProfiles.firstOrNull()?.id,
            webBatchConcurrency = webBatchConcurrency.coerceIn(1, 8),
            webBatchMaxItems = webBatchMaxItems.coerceIn(1, 12),
            webBatchMaxChars = webBatchMaxChars.coerceIn(300, 3000),
            maxHistoryCount = maxHistoryCount.coerceAtLeast(10)
        )
    }

    companion object {
        fun defaultProfiles(): List<ProviderProfile> = listOf(
            ProviderPreset.OPENAI.makeProfile(),
            ProviderPreset.DEEPSEEK.makeProfile(),
            ProviderPreset.GEMINI.makeProfile()
        )

        fun defaultLiveProfiles(): List<LiveProviderProfile> = listOf(
            LiveProviderPreset.GEMINI_LIVE_FLASH.makeProfile(),
            LiveProviderPreset.OPENAI_REALTIME.makeProfile()
        )
    }
}
