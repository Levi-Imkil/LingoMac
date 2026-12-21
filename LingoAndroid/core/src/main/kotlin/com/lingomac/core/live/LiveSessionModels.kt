package com.lingomac.core.live

import com.lingomac.core.models.LiveProviderProfile
import com.lingomac.core.models.TargetLanguage
import okhttp3.Request
import java.util.UUID

enum class LiveSessionState {
    DISCONNECTED,
    CONNECTING,
    READY,
    ACTIVE,
    ERROR
}

enum class LiveInterpretMode(val shortLabel: String, val displayName: String, val subtitle: String) {
    LISTEN_FOREIGN_TO_CHINESE("听对方·耳机", "听对方 → 耳机", "外语实时翻译为中文语音推入耳机"),
    SPEAK_CHINESE_TO_FOREIGN("我说·显大字", "我说 → 屏幕大字", "中文实时翻译为所选外文大字显屏"),
    AUTO_BIDIRECTIONAL("双向同传", "双向自动同传", "外语译中文推耳机 · 中文译外文显屏")
}

data class LiveSessionConfig(
    val profile: LiveProviderProfile,
    val apiKey: String,
    val targetLanguage: TargetLanguage = TargetLanguage.ZH_HANS,
    val secondaryLanguage: TargetLanguage = TargetLanguage.EN,
    val foreignLanguage: TargetLanguage = TargetLanguage.EN,
    val interpretMode: LiveInterpretMode = LiveInterpretMode.LISTEN_FOREIGN_TO_CHINESE,
    val autoBidirectional: Boolean = true,
    val enableAudioOutput: Boolean = profile.responseAudioEnabled,
    val enableVision: Boolean = false,
    val inputSampleRateHz: Int = 16_000,
    val outputSampleRateHz: Int = 24_000
)

data class LiveTranscriptSegment(
    val id: String = UUID.randomUUID().toString(),
    val timestampEpochMs: Long = System.currentTimeMillis(),
    val sourceText: String,
    val translatedText: String,
    val isFinal: Boolean = true
)

data class LiveTranscriptSnapshot(
    val segments: List<LiveTranscriptSegment> = emptyList(),
    val activeSourceText: String = "",
    val activeTranslatedText: String = ""
)

sealed class LiveServerEvent {
    data object SessionReady : LiveServerEvent()
    data class InputTranscriptDelta(val text: String, val isFinal: Boolean) : LiveServerEvent()
    data class OutputTextDelta(val text: String, val isFinal: Boolean) : LiveServerEvent()
    data class OutputAudioChunk(val pcm16Bytes: ByteArray, val sampleRateHz: Int) : LiveServerEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is OutputAudioChunk) return false
            return pcm16Bytes.contentEquals(other.pcm16Bytes) && sampleRateHz == other.sampleRateHz
        }

        override fun hashCode(): Int {
            return 31 * pcm16Bytes.contentHashCode() + sampleRateHz
        }
    }
    data object TurnComplete : LiveServerEvent()
    data object Interrupted : LiveServerEvent()
    data class Error(val message: String) : LiveServerEvent()
    data class Closed(val code: Int, val reason: String) : LiveServerEvent()
}

interface LiveProtocolCodec {
    fun buildConnectRequest(config: LiveSessionConfig): Request
    fun buildSetupMessage(config: LiveSessionConfig, systemPrompt: String): String
    fun buildAudioChunkMessage(pcm16Bytes: ByteArray, sampleRateHz: Int): String
    fun buildVideoFrameMessage(jpegBytes: ByteArray): String?
    fun buildTextTurnMessages(text: String): List<String>
    fun buildAudioCommitMessage(): String?
    fun parseServerMessage(rawJson: String): List<LiveServerEvent>
}
