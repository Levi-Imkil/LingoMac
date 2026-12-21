package com.lingomac.android.state

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lingomac.android.live.AudioRouteMonitor
import com.lingomac.android.live.AudioRouteState
import com.lingomac.android.live.LiveTranslationController
import com.lingomac.android.live.LiveTranslationService
import com.lingomac.android.ocr.ImageDecodeHelper
import com.lingomac.android.ocr.ImageTranslationOverlayResult
import com.lingomac.android.ocr.InImageTranslator
import com.lingomac.android.ocr.LeaderLineMode
import com.lingomac.android.ocr.OfflineOcrService
import com.lingomac.android.storage.KeystoreSecretStore
import com.lingomac.android.system.FloatingOverlayService
import com.lingomac.android.update.ApkUpdateInstaller
import com.lingomac.core.engine.TranslationEngine
import com.lingomac.core.live.LiveInterpretMode
import com.lingomac.core.live.LiveSessionConfig
import com.lingomac.core.live.LiveSessionState
import com.lingomac.core.live.LiveTranscriptSnapshot
import com.lingomac.core.models.AppSettings
import com.lingomac.core.models.LiveProviderPreset
import com.lingomac.core.models.LiveProviderProfile
import com.lingomac.core.models.ProviderPreset
import com.lingomac.core.models.ProviderProfile
import com.lingomac.core.models.ScreenshotMode
import com.lingomac.core.models.TargetLanguage
import com.lingomac.core.models.TranslationEntryKind
import com.lingomac.core.models.TranslationHistoryItem
import com.lingomac.core.models.UpdateCheckOutcome
import com.lingomac.core.models.UpdateReleaseInfo
import com.lingomac.core.storage.SettingsStore
import com.lingomac.core.update.GitHubUpdateService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class TranslateUiState(
    val sourceText: String = "",
    val translatedText: String = "",
    val requestedTarget: TargetLanguage = TargetLanguage.AUTO,
    val detectedLangLabel: String = "",
    val effectiveTargetLabel: String = "简体中文",
    val activeModelLabel: String = "",
    val fromCache: Boolean = false,
    val isTranslating: Boolean = false,
    val errorMessage: String? = null,
    val imagePreviewBytes: ByteArray? = null,
    val imageOverlayResult: ImageTranslationOverlayResult? = null,
    val leaderLineMode: LeaderLineMode = LeaderLineMode.SELECTED_ONLY
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TranslateUiState) return false
        return sourceText == other.sourceText &&
            translatedText == other.translatedText &&
            requestedTarget == other.requestedTarget &&
            detectedLangLabel == other.detectedLangLabel &&
            effectiveTargetLabel == other.effectiveTargetLabel &&
            activeModelLabel == other.activeModelLabel &&
            fromCache == other.fromCache &&
            isTranslating == other.isTranslating &&
            errorMessage == other.errorMessage &&
            ((imagePreviewBytes == null && other.imagePreviewBytes == null) ||
                (imagePreviewBytes != null && other.imagePreviewBytes != null && imagePreviewBytes.contentEquals(other.imagePreviewBytes))) &&
            imageOverlayResult == other.imageOverlayResult &&
            leaderLineMode == other.leaderLineMode
    }

    override fun hashCode(): Int = sourceText.hashCode() * 31 + translatedText.hashCode()
}

sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data class UpToDate(val latest: String?) : UpdateUiState()
    data class Available(val release: UpdateReleaseInfo) : UpdateUiState()
    data class Downloading(val release: UpdateReleaseInfo, val progress: Double) : UpdateUiState()
    data class Downloaded(val release: UpdateReleaseInfo, val apkFile: File) : UpdateUiState()
    data class Failed(val message: String) : UpdateUiState()
}

class LingoAppState(application: Application) : AndroidViewModel(application) {
    val settingsStore = SettingsStore(
        directory = File(application.filesDir, "lingo_data"),
        secrets = KeystoreSecretStore(application)
    )
    val engine = TranslationEngine(settingsStore = settingsStore)
    val offlineOcrService = OfflineOcrService()
    val inImageTranslator = InImageTranslator(offlineOcrService, engine)
    val updateService = GitHubUpdateService()
    val liveController = LiveTranslationController(
        settingsStore = settingsStore,
        scope = viewModelScope
    )
    private val audioRouteMonitor = AudioRouteMonitor(application)
    val audioRoute: StateFlow<AudioRouteState> = audioRouteMonitor.routeState

    private val _settings = MutableStateFlow(settingsStore.settings)
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _history = MutableStateFlow(settingsStore.history)
    val history: StateFlow<List<TranslationHistoryItem>> = _history.asStateFlow()

    private val _translateUi = MutableStateFlow(
        TranslateUiState(
            activeModelLabel = settingsStore.settings.activeProfile?.model.orEmpty(),
            effectiveTargetLabel = settingsStore.settings.defaultTargetLanguage.displayName
        )
    )
    val translateUi: StateFlow<TranslateUiState> = _translateUi.asStateFlow()

    val liveSessionState: StateFlow<LiveSessionState> = liveController.sessionState
    val liveTranscript: StateFlow<LiveTranscriptSnapshot> = liveController.transcript
    val liveInputLevel: StateFlow<Float> = liveController.inputLevel
    val isMicMuted: StateFlow<Boolean> = liveController.isMicMuted
    val isSpeakerMuted: StateFlow<Boolean> = liveController.isSpeakerMuted
    val liveError: StateFlow<String?> = liveController.lastError

    private val _liveInterpretMode = MutableStateFlow(LiveInterpretMode.LISTEN_FOREIGN_TO_CHINESE)
    val liveInterpretMode: StateFlow<LiveInterpretMode> = _liveInterpretMode.asStateFlow()

    private val _liveForeignLanguage = MutableStateFlow(settingsStore.settings.chineseTargetLanguage)
    val liveForeignLanguage: StateFlow<TargetLanguage> = _liveForeignLanguage.asStateFlow()

    private val _liveAudioOutputEnabled = MutableStateFlow(true)
    val liveAudioOutputEnabled: StateFlow<Boolean> = _liveAudioOutputEnabled.asStateFlow()

    private val _isLiveVisionEnabled = MutableStateFlow(false)
    val isLiveVisionEnabled: StateFlow<Boolean> = _isLiveVisionEnabled.asStateFlow()

    private val _updateUi = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateUi: StateFlow<UpdateUiState> = _updateUi.asStateFlow()

    private val _navigateToTranslateEvent = MutableStateFlow(0L)
    val navigateToTranslateEvent: StateFlow<Long> = _navigateToTranslateEvent.asStateFlow()

    private var translateJob: Job? = null
    private var lastImageFilterSystemBars: Boolean = false

    init {
        audioRouteMonitor.start()
        LiveTranslationService.onStopRequested = {
            viewModelScope.launch {
                stopLiveSession()
            }
        }
        FloatingOverlayService.onOverlayEnabledChanged = { enabled ->
            viewModelScope.launch {
                persistSettings(_settings.value.copy(floatingOverlayEnabled = enabled))
            }
        }
        syncFloatingOverlayState()
    }

    fun syncFloatingOverlayState() {
        val ctx = getApplication<Application>()
        val current = settingsStore.settings
        _settings.value = current
        if (current.floatingOverlayEnabled) {
            if (Settings.canDrawOverlays(ctx)) {
                if (FloatingOverlayService.activeInstance == null) {
                    FloatingOverlayService.start(ctx)
                }
            } else {
                persistSettings(current.copy(floatingOverlayEnabled = false))
                FloatingOverlayService.stop(ctx)
            }
        } else if (FloatingOverlayService.activeInstance != null) {
            FloatingOverlayService.stop(ctx)
        }
    }

    fun updateSourceText(text: String) {
        _translateUi.update { it.copy(sourceText = text) }
    }

    fun setRequestedTarget(target: TargetLanguage) {
        _translateUi.update { it.copy(requestedTarget = target) }
    }

    fun setLeaderLineMode(mode: LeaderLineMode) {
        _translateUi.update { it.copy(leaderLineMode = mode) }
    }

    fun setForeignSourceLanguage(lang: TargetLanguage) {
        if (lang == TargetLanguage.ZH_HANS || lang == TargetLanguage.ZH_HANT) return
        persistSettings(_settings.value.copy(foreignSourceLanguage = lang))
        _translateUi.update { it.copy(requestedTarget = TargetLanguage.AUTO) }
    }

    fun openAndTranslateScreenshotFile(file: File, filterSystemBars: Boolean = true) {
        _navigateToTranslateEvent.update { it + 1L }
        viewModelScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                try {
                    if (file.exists() && file.length() > 0L) file.readBytes() else null
                } catch (_: Exception) {
                    null
                } finally {
                    runCatching { file.delete() }
                }
            }
            if (bytes != null) {
                translateImageBytes(
                    bytes = bytes,
                    mimeType = ImageDecodeHelper.preferredMimeTypeForBytes(bytes),
                    filterSystemBars = filterSystemBars
                )
            } else {
                _translateUi.update { it.copy(errorMessage = "未读取到截屏文件，请重试") }
            }
        }
    }

    fun clearTranslation() {
        cancelTranslation()
        _translateUi.update {
            it.copy(
                sourceText = "",
                translatedText = "",
                detectedLangLabel = "",
                fromCache = false,
                errorMessage = null,
                imagePreviewBytes = null,
                imageOverlayResult = null
            )
        }
    }

    fun cancelTranslation() {
        translateJob?.cancel()
        translateJob = null
        _translateUi.update { it.copy(isTranslating = false) }
    }

    fun translateCurrentText() {
        val input = _translateUi.value.sourceText.trim()
        if (input.isEmpty()) return

        cancelTranslation()
        val requested = _translateUi.value.requestedTarget
        val sourceHint = _settings.value.foreignSourceLanguage
        _translateUi.update {
            it.copy(
                translatedText = "",
                fromCache = false,
                errorMessage = null,
                imagePreviewBytes = null,
                imageOverlayResult = null,
                isTranslating = true
            )
        }

        translateJob = viewModelScope.launch {
            try {
                engine.streamTranslateText(
                    text = input,
                    requestedTarget = requested,
                    recordKind = TranslationEntryKind.TEXT,
                    sourceLanguageHint = sourceHint
                ).collect { chunk ->
                    _translateUi.update {
                        it.copy(
                            translatedText = chunk.accumulated,
                            detectedLangLabel = chunk.detectedSourceLang?.displayName.orEmpty(),
                            effectiveTargetLabel = chunk.effectiveTargetLang.displayName,
                            activeModelLabel = chunk.modelName,
                            fromCache = chunk.fromCache
                        )
                    }
                }
                _history.value = settingsStore.history
            } catch (_: CancellationException) {
                // User cancelled
            } catch (e: Exception) {
                _translateUi.update { it.copy(errorMessage = e.message ?: "翻译失败") }
            } finally {
                _translateUi.update { it.copy(isTranslating = false) }
            }
        }
    }

    fun translateImageUri(uri: Uri) {
        cancelTranslation()
        val requested = _translateUi.value.requestedTarget
        val currentSettings = _settings.value
        _translateUi.update {
            it.copy(
                sourceText = "",
                translatedText = "",
                fromCache = false,
                errorMessage = null,
                imagePreviewBytes = null,
                imageOverlayResult = null,
                isTranslating = true
            )
        }

        translateJob = viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    ImageDecodeHelper.decodeUriForTranslation(getApplication(), uri)
                }
                if (bytes == null || bytes.isEmpty()) {
                    _translateUi.update {
                        it.copy(
                            errorMessage = "无法读取所选图片，请重试",
                            isTranslating = false
                        )
                    }
                    return@launch
                }
                val mimeType = ImageDecodeHelper.preferredMimeTypeForBytes(bytes)
                _translateUi.update { it.copy(imagePreviewBytes = bytes) }
                runImageBytesTranslation(
                    bytes = bytes,
                    mimeType = mimeType,
                    requested = requested,
                    currentSettings = currentSettings,
                    filterSystemBars = false
                )
            } catch (_: CancellationException) {
                // cancelled
            } catch (e: Exception) {
                _translateUi.update { it.copy(errorMessage = e.message ?: "识图翻译失败") }
            } finally {
                _translateUi.update { it.copy(isTranslating = false) }
            }
        }
    }

    fun translateImageBytes(
        bytes: ByteArray,
        mimeType: String = "image/jpeg",
        filterSystemBars: Boolean = false
    ) {
        if (bytes.isEmpty()) return
        cancelTranslation()
        val requested = _translateUi.value.requestedTarget
        val currentSettings = _settings.value
        _translateUi.update {
            it.copy(
                sourceText = "",
                translatedText = "",
                fromCache = false,
                errorMessage = null,
                imagePreviewBytes = bytes,
                imageOverlayResult = null,
                isTranslating = true
            )
        }

        translateJob = viewModelScope.launch {
            try {
                runImageBytesTranslation(
                    bytes = bytes,
                    mimeType = mimeType,
                    requested = requested,
                    currentSettings = currentSettings,
                    filterSystemBars = filterSystemBars
                )
            } catch (_: CancellationException) {
                // cancelled
            } catch (e: Exception) {
                _translateUi.update { it.copy(errorMessage = e.message ?: "识图翻译失败") }
            } finally {
                _translateUi.update { it.copy(isTranslating = false) }
            }
        }
    }

    private suspend fun runImageBytesTranslation(
        bytes: ByteArray,
        mimeType: String,
        requested: TargetLanguage,
        currentSettings: AppSettings,
        filterSystemBars: Boolean
    ) {
        lastImageFilterSystemBars = filterSystemBars
        val prefersWholeImageVision = currentSettings.screenshotMode == ScreenshotMode.VISION_DIRECT &&
            currentSettings.effectiveVisionProfile?.supportsVision == true

        if (prefersWholeImageVision) {
            val visionBytes = withContext(Dispatchers.Default) {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext bytes
                try {
                    ImageDecodeHelper.encodeBitmapForVisionApi(
                        bitmap = bmp,
                        maxDim = currentSettings.screenshotMaxDimension.coerceAtLeast(1600)
                    )
                } finally {
                    bmp.recycle()
                }
            }
            engine.streamTranslateImage(
                imageBytes = visionBytes,
                mimeType = "image/jpeg",
                requestedTarget = requested,
                recordKind = TranslationEntryKind.SCREENSHOT_VISION,
                sourceLanguageHint = currentSettings.foreignSourceLanguage
            ).collect { chunk ->
                _translateUi.update {
                    it.copy(
                        translatedText = chunk.accumulated,
                        detectedLangLabel = chunk.detectedSourceLang?.displayName ?: "整图",
                        effectiveTargetLabel = chunk.effectiveTargetLang.displayName,
                        activeModelLabel = chunk.modelName,
                        imageOverlayResult = null,
                        fromCache = false
                    )
                }
            }
            _history.value = settingsStore.history
            return
        }

        val bitmap = withContext(Dispatchers.Default) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } ?: throw IllegalStateException("无法解码图片")
        val (overlay, visionJpegBytes) = try {
            val res = inImageTranslator.translateBitmap(
                bitmap = bitmap,
                preset = currentSettings.ocrLanguagePreset,
                requestedTarget = requested,
                recordKind = TranslationEntryKind.SCREENSHOT_OCR,
                filterSystemBars = filterSystemBars,
                allowVisionRefine = false,
                sourceLanguageHint = currentSettings.foreignSourceLanguage
            )
            val fallbackBytes = if (res == null && currentSettings.effectiveVisionProfile?.supportsVision == true) {
                withContext(Dispatchers.Default) {
                    ImageDecodeHelper.encodeBitmapForVisionApi(
                        bitmap = bitmap,
                        maxDim = currentSettings.screenshotMaxDimension.coerceAtLeast(1600)
                    )
                }
            } else null
            res to fallbackBytes
        } finally {
            bitmap.recycle()
        }

        if (overlay != null && overlay.blocks.isNotEmpty()) {
            _translateUi.update {
                it.copy(
                    sourceText = overlay.blocks.joinToString("\n\n") { b -> b.sourceText },
                    translatedText = overlay.blocks.joinToString("\n\n") { b -> b.translatedText },
                    imageOverlayResult = overlay,
                    detectedLangLabel = overlay.detectedLangLabel,
                    effectiveTargetLabel = overlay.effectiveTargetLabel,
                    activeModelLabel = overlay.modelName,
                    fromCache = false
                )
            }
            _history.value = settingsStore.history
        } else if (visionJpegBytes != null) {
            engine.streamTranslateImage(
                imageBytes = visionJpegBytes,
                mimeType = "image/jpeg",
                requestedTarget = requested,
                recordKind = TranslationEntryKind.SCREENSHOT_VISION,
                sourceLanguageHint = currentSettings.foreignSourceLanguage
            ).collect { chunk ->
                _translateUi.update {
                    it.copy(
                        translatedText = chunk.accumulated,
                        detectedLangLabel = chunk.detectedSourceLang?.displayName ?: "整图",
                        effectiveTargetLabel = chunk.effectiveTargetLang.displayName,
                        activeModelLabel = chunk.modelName,
                        imageOverlayResult = null,
                        fromCache = false
                    )
                }
            }
            _history.value = settingsStore.history
        } else {
            _translateUi.update { it.copy(errorMessage = "未在图片中识别到文字") }
        }
    }

    fun translateCurrentImageWithOcrLines() {
        val bytes = _translateUi.value.imagePreviewBytes ?: return
        val currentSettings = _settings.value
        val requested = _translateUi.value.requestedTarget
        cancelTranslation()
        _translateUi.update {
            it.copy(
                sourceText = "",
                translatedText = "",
                fromCache = false,
                errorMessage = null,
                imageOverlayResult = null,
                isTranslating = true
            )
        }

        translateJob = viewModelScope.launch {
            try {
                val bitmap = withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } ?: throw IllegalStateException("无法解码图片")
                val overlay = try {
                    inImageTranslator.translateBitmap(
                        bitmap = bitmap,
                        preset = currentSettings.ocrLanguagePreset,
                        requestedTarget = requested,
                        recordKind = TranslationEntryKind.SCREENSHOT_OCR,
                        filterSystemBars = lastImageFilterSystemBars,
                        allowVisionRefine = currentSettings.screenshotMode == ScreenshotMode.VISION_DIRECT &&
                            currentSettings.effectiveVisionProfile?.supportsVision == true,
                        sourceLanguageHint = currentSettings.foreignSourceLanguage
                    )
                } finally {
                    bitmap.recycle()
                }
                if (overlay != null && overlay.blocks.isNotEmpty()) {
                    _translateUi.update {
                        it.copy(
                            sourceText = overlay.blocks.joinToString("\n\n") { b -> b.sourceText },
                            translatedText = overlay.blocks.joinToString("\n\n") { b -> b.translatedText },
                            imageOverlayResult = overlay,
                            detectedLangLabel = overlay.detectedLangLabel,
                            effectiveTargetLabel = overlay.effectiveTargetLabel,
                            activeModelLabel = overlay.modelName,
                            fromCache = false
                        )
                    }
                    _history.value = settingsStore.history
                } else {
                    _translateUi.update {
                        it.copy(errorMessage = "未检测到可分块连线的文字，可切换整图直译")
                    }
                }
            } catch (_: CancellationException) {
                // cancelled
            } catch (e: Exception) {
                _translateUi.update { it.copy(errorMessage = e.message ?: "分块连线翻译失败") }
            } finally {
                _translateUi.update { it.copy(isTranslating = false) }
            }
        }
    }

    fun translateImageWithVisionDirectOnly() {
        val bytes = _translateUi.value.imagePreviewBytes ?: return
        val currentSettings = _settings.value
        if (currentSettings.effectiveVisionProfile?.supportsVision != true) {
            _translateUi.update { it.copy(errorMessage = "当前未配置支持视觉的多模态模型") }
            return
        }
        cancelTranslation()
        val requested = _translateUi.value.requestedTarget
        _translateUi.update {
            it.copy(
                translatedText = "",
                fromCache = false,
                errorMessage = null,
                imageOverlayResult = null,
                isTranslating = true
            )
        }

        translateJob = viewModelScope.launch {
            try {
                val visionBytes = withContext(Dispatchers.Default) {
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext bytes
                    try {
                        ImageDecodeHelper.encodeBitmapForVisionApi(
                            bitmap = bmp,
                            maxDim = currentSettings.screenshotMaxDimension.coerceAtLeast(1600)
                        )
                    } finally {
                        bmp.recycle()
                    }
                }
                engine.streamTranslateImage(
                    imageBytes = visionBytes,
                    mimeType = "image/jpeg",
                    requestedTarget = requested,
                    recordKind = TranslationEntryKind.SCREENSHOT_VISION,
                    sourceLanguageHint = currentSettings.foreignSourceLanguage
                ).collect { chunk ->
                    _translateUi.update {
                        it.copy(
                            translatedText = chunk.accumulated,
                            detectedLangLabel = chunk.detectedSourceLang?.displayName ?: "整图",
                            effectiveTargetLabel = chunk.effectiveTargetLang.displayName,
                            activeModelLabel = chunk.modelName,
                            imageOverlayResult = null,
                            fromCache = false
                        )
                    }
                }
                _history.value = settingsStore.history
            } catch (_: CancellationException) {
                // cancelled
            } catch (e: Exception) {
                _translateUi.update { it.copy(errorMessage = e.message ?: "AI 整图直译失败") }
            } finally {
                _translateUi.update { it.copy(isTranslating = false) }
            }
        }
    }

    // MARK: - Live Simultaneous Interpretation

    fun setChineseTargetLanguage(lang: TargetLanguage) {
        if (lang == TargetLanguage.AUTO || lang == TargetLanguage.ZH_HANS || lang == TargetLanguage.ZH_HANT) return
        persistSettings(_settings.value.copy(chineseTargetLanguage = lang, autoChineseToEnglish = true))
        _liveForeignLanguage.value = lang
    }

    fun setLiveForeignLanguage(lang: TargetLanguage) {
        if (lang == TargetLanguage.AUTO || lang == TargetLanguage.ZH_HANS || lang == TargetLanguage.ZH_HANT) return
        _liveForeignLanguage.value = lang
        persistSettings(_settings.value.copy(chineseTargetLanguage = lang))
        if (isLiveRunning()) {
            startLiveSession(enableVision = _isLiveVisionEnabled.value)
        }
    }

    fun setLiveInterpretMode(mode: LiveInterpretMode) {
        _liveInterpretMode.value = mode
        // Listen & bidirectional default to headphone voice output; Speak mode defaults to silent big-text display
        _liveAudioOutputEnabled.value = mode != LiveInterpretMode.SPEAK_CHINESE_TO_FOREIGN
        if (isLiveRunning()) {
            startLiveSession(enableVision = _isLiveVisionEnabled.value)
        }
    }

    fun toggleLiveAudioOutput() {
        val next = !_liveAudioOutputEnabled.value
        _liveAudioOutputEnabled.value = next
        if (isLiveRunning()) {
            startLiveSession(enableVision = _isLiveVisionEnabled.value)
        }
    }

    private fun isLiveRunning(): Boolean {
        val st = liveSessionState.value
        return st == LiveSessionState.CONNECTING || st == LiveSessionState.READY || st == LiveSessionState.ACTIVE
    }

    fun setLiveVisionEnabled(enabled: Boolean) {
        _isLiveVisionEnabled.value = enabled
    }

    fun sendLiveVideoFrame(jpegBytes: ByteArray): Boolean = liveController.sendVideoFrame(jpegBytes)

    fun startLiveSession(enableVision: Boolean = _isLiveVisionEnabled.value) {
        val profile = _settings.value.activeLiveProfile ?: return
        val apiKey = apiKey(profile.id)
        val mode = _liveInterpretMode.value
        val config = LiveSessionConfig(
            profile = profile,
            apiKey = apiKey,
            targetLanguage = TargetLanguage.ZH_HANS,
            secondaryLanguage = _liveForeignLanguage.value,
            foreignLanguage = _liveForeignLanguage.value,
            interpretMode = mode,
            autoBidirectional = mode == LiveInterpretMode.AUTO_BIDIRECTIONAL,
            enableAudioOutput = _liveAudioOutputEnabled.value,
            enableVision = enableVision
        )
        runCatching { LiveTranslationService.start(getApplication()) }
        liveController.startSession(config)
    }

    fun stopLiveSession() {
        liveController.stopSession()
        runCatching { LiveTranslationService.stop(getApplication()) }
        _history.value = settingsStore.history
    }

    fun toggleMicMute() = liveController.toggleMicMute()
    fun toggleSpeakerMute() = liveController.toggleSpeakerMute()
    fun sendLiveText(text: String) = liveController.sendText(text)
    fun clearLiveTranscripts() = liveController.clearTranscripts()

    // MARK: - History

    fun loadHistoryIntoTranslator(item: TranslationHistoryItem) {
        _translateUi.update {
            it.copy(
                sourceText = item.sourceText,
                translatedText = item.translatedText,
                detectedLangLabel = item.detectedSourceLang.orEmpty(),
                effectiveTargetLabel = item.targetLang.displayName,
                activeModelLabel = item.modelName,
                errorMessage = null,
                fromCache = false,
                imagePreviewBytes = null,
                imageOverlayResult = null
            )
        }
    }

    fun clearHistory() {
        settingsStore.clearHistory()
        _history.value = emptyList()
    }

    // MARK: - Settings & Profiles

    fun persistSettings(updated: AppSettings) {
        val normalized = updated.normalized()
        settingsStore.saveSettings(normalized)
        _settings.value = settingsStore.settings
        _translateUi.update {
            it.copy(activeModelLabel = normalized.activeProfile?.model.orEmpty())
        }
    }

    fun selectActiveProfile(id: String) {
        persistSettings(_settings.value.copy(activeProfileID = id))
    }

    fun selectActiveLiveProfile(id: String) {
        persistSettings(_settings.value.copy(activeLiveProfileID = id))
    }

    fun addProviderPreset(preset: ProviderPreset): ProviderProfile {
        val created = preset.makeProfile()
        val updated = _settings.value.copy(
            profiles = _settings.value.profiles + created,
            activeProfileID = created.id
        )
        persistSettings(updated)
        return created
    }

    fun deleteProviderProfile(id: String) {
        val cur = _settings.value
        if (cur.profiles.size <= 1) return
        settingsStore.deleteAPIKey(id)
        val remaining = cur.profiles.filterNot { it.id == id }
        persistSettings(
            cur.copy(
                profiles = remaining,
                activeProfileID = if (cur.activeProfileID == id) remaining.firstOrNull()?.id else cur.activeProfileID,
                visionProfileID = if (cur.visionProfileID == id) null else cur.visionProfileID,
                webProfileID = if (cur.webProfileID == id) null else cur.webProfileID
            )
        )
    }

    fun addLivePreset(preset: LiveProviderPreset): LiveProviderProfile {
        val created = preset.makeProfile()
        val updated = _settings.value.copy(
            liveProfiles = _settings.value.liveProfiles + created,
            activeLiveProfileID = created.id
        )
        persistSettings(updated)
        return created
    }

    fun deleteLiveProfile(id: String) {
        val cur = _settings.value
        if (cur.liveProfiles.size <= 1) return
        settingsStore.deleteAPIKey(id)
        val remaining = cur.liveProfiles.filterNot { it.id == id }
        persistSettings(
            cur.copy(
                liveProfiles = remaining,
                activeLiveProfileID = if (cur.activeLiveProfileID == id) remaining.firstOrNull()?.id else cur.activeLiveProfileID
            )
        )
    }

    fun apiKey(profileID: String): String = settingsStore.apiKey(profileID)

    fun saveAPIKey(key: String, profileID: String) {
        runCatching {
            settingsStore.setAPIKey(key, profileID)
        }.onFailure {
            Toast.makeText(getApplication(), "无法通过系统密钥库安全保存 API Key", Toast.LENGTH_LONG).show()
        }
    }

    suspend fun testProviderConnection(profile: ProviderProfile, apiKey: String): Result<String> =
        runCatching { engine.testConnection(profile, apiKey) }

    suspend fun testLiveConnection(profile: LiveProviderProfile, apiKey: String): Result<String> =
        runCatching { liveController.testConnection(profile, apiKey) }

    fun checkForUpdates() {
        _updateUi.value = UpdateUiState.Checking
        viewModelScope.launch {
            try {
                val outcome = updateService.checkLatestVersion(_settings.value.updateRepository)
                settingsStore.updateSettings {
                    it.copy(lastUpdateCheckAtEpochMs = System.currentTimeMillis())
                }
                _settings.value = settingsStore.settings
                _updateUi.value = when (outcome) {
                    is UpdateCheckOutcome.UpToDate -> UpdateUiState.UpToDate(outcome.latestVersion?.toString())
                    is UpdateCheckOutcome.UpdateAvailable -> UpdateUiState.Available(outcome.info)
                }
            } catch (e: Exception) {
                _updateUi.value = UpdateUiState.Failed(e.message ?: "检查更新失败")
            }
        }
    }

    fun downloadAndInstallUpdate(release: UpdateReleaseInfo) {
        val asset = release.apkAsset ?: return
        val destDir = File(getApplication<Application>().cacheDir, "updates")
        _updateUi.value = UpdateUiState.Downloading(release, 0.0)
        viewModelScope.launch {
            try {
                val apkFile = updateService.downloadAPK(asset, destDir) { progress, _, _ ->
                    _updateUi.value = UpdateUiState.Downloading(release, progress)
                }
                _updateUi.value = UpdateUiState.Downloaded(release, apkFile)
                ApkUpdateInstaller.launchInstaller(getApplication(), apkFile)
            } catch (e: Exception) {
                _updateUi.value = UpdateUiState.Failed(e.message ?: "下载 APK 失败")
            }
        }
    }

    override fun onCleared() {
        audioRouteMonitor.stop()
        translateJob?.cancel()
        liveController.stopSession()
        if (LiveTranslationService.onStopRequested != null) {
            LiveTranslationService.onStopRequested = null
        }
        FloatingOverlayService.onOverlayEnabledChanged = null
        super.onCleared()
    }
}
