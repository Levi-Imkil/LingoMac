package com.lingomac.android.live

import com.lingomac.core.live.LiveServerEvent
import com.lingomac.core.live.LiveSessionConfig
import com.lingomac.core.live.LiveSessionEngine
import com.lingomac.core.live.LiveSessionState
import com.lingomac.core.live.LiveTranscriptSnapshot
import com.lingomac.core.models.TranslationEntryKind
import com.lingomac.core.models.TranslationHistoryItem
import com.lingomac.core.storage.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class LiveTranslationController(
    private val settingsStore: SettingsStore? = null,
    private val engine: LiveSessionEngine = LiveSessionEngine(),
    private val captureManager: AudioCaptureManager = AudioCaptureManager(),
    private val playbackManager: AudioPlaybackManager = AudioPlaybackManager(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val onSessionTerminated: ((errorMessage: String?) -> Unit)? = null
) {
    val sessionState: StateFlow<LiveSessionState> = engine.state
    val transcript: StateFlow<LiveTranscriptSnapshot> = engine.transcriptState
    val inputLevel: StateFlow<Float> = captureManager.inputLevel

    private val _isMicMuted = MutableStateFlow(false)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val _isSpeakerMuted = MutableStateFlow(false)
    val isSpeakerMuted: StateFlow<Boolean> = _isSpeakerMuted.asStateFlow()

    private val _isVisionEnabled = MutableStateFlow(false)
    val isVisionEnabled: StateFlow<Boolean> = _isVisionEnabled.asStateFlow()

    private val _localError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _localError.asStateFlow()

    private var eventsJob: Job? = null
    private var activeConfig: LiveSessionConfig? = null
    private var lastRecordedSegmentId: String? = null

    fun startSession(config: LiveSessionConfig, preserveMicMute: Boolean = false) {
        val targetMicMuted = if (preserveMicMute) _isMicMuted.value else false
        stopSession()
        activeConfig = config
        _localError.value = null
        _isVisionEnabled.value = config.enableVision
        _isMicMuted.value = targetMicMuted
        _isSpeakerMuted.value = !config.enableAudioOutput
        captureManager.setMuted(targetMicMuted)
        playbackManager.setMuted(!config.enableAudioOutput)

        eventsJob = scope.launch {
            engine.events.collect { event ->
                when (event) {
                    is LiveServerEvent.SessionReady -> {
                        if (config.enableAudioOutput) {
                            playbackManager.start(scope)
                        }
                        val preferPhoneMic = config.interpretMode == com.lingomac.core.live.LiveInterpretMode.LISTEN_FOREIGN_TO_CHINESE
                        captureManager.start(
                            scope = scope,
                            preferPhoneMic = preferPhoneMic,
                            onChunk = { pcm -> engine.sendAudioPcm16(pcm, config.inputSampleRateHz) },
                            onError = { err -> _localError.value = err }
                        )
                    }
                    is LiveServerEvent.OutputAudioChunk -> {
                        playbackManager.enqueuePcm16(event.pcm16Bytes)
                    }
                    is LiveServerEvent.Interrupted -> {
                        playbackManager.flush()
                    }
                    is LiveServerEvent.TurnComplete -> {
                        recordLatestTurnIfNeeded(config)
                    }
                    is LiveServerEvent.Error -> {
                        _localError.value = event.message
                        captureManager.stop()
                        playbackManager.stop()
                        engine.abortWithError(event.message)
                        activeConfig = null
                        onSessionTerminated?.invoke(event.message)
                    }
                    is LiveServerEvent.Closed -> {
                        captureManager.stop()
                        playbackManager.stop()
                        activeConfig = null
                        onSessionTerminated?.invoke(null)
                    }
                    else -> Unit
                }
            }
        }

        engine.connect(config)
    }

    fun stopSession() {
        eventsJob?.cancel()
        eventsJob = null
        captureManager.stop()
        playbackManager.stop()
        engine.disconnect()
        activeConfig = null
    }

    fun toggleMicMute() {
        val next = !_isMicMuted.value
        _isMicMuted.value = next
        captureManager.setMuted(next)
    }

    fun toggleSpeakerMute() {
        val next = !_isSpeakerMuted.value
        _isSpeakerMuted.value = next
        playbackManager.setMuted(next)
    }

    fun setVisionEnabled(enabled: Boolean) {
        _isVisionEnabled.value = enabled
    }

    fun sendVideoFrame(jpegBytes: ByteArray): Boolean {
        if (!_isVisionEnabled.value) return false
        return engine.sendVideoJpeg(jpegBytes)
    }

    fun sendText(text: String): Boolean = engine.sendText(text)

    suspend fun testConnection(
        profile: com.lingomac.core.models.LiveProviderProfile,
        apiKey: String
    ): String = engine.testConnection(profile, apiKey)

    fun clearTranscripts() {
        engine.clearTranscripts()
        lastRecordedSegmentId = null
    }

    private fun recordLatestTurnIfNeeded(config: LiveSessionConfig) {
        val store = settingsStore ?: return
        val latest = engine.transcriptState.value.segments.lastOrNull() ?: return
        if (latest.id == lastRecordedSegmentId) return
        lastRecordedSegmentId = latest.id
        if (latest.translatedText.isBlank()) return

        store.appendHistory(
            TranslationHistoryItem(
                kind = if (config.enableVision) TranslationEntryKind.LIVE_VISION else TranslationEntryKind.LIVE_VOICE,
                sourceText = latest.sourceText.ifBlank { "[实时语音]" },
                translatedText = latest.translatedText,
                detectedSourceLang = null,
                targetLang = config.targetLanguage,
                modelName = config.profile.model
            )
        )
    }
}
