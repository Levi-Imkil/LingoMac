package com.lingomac.core.live

import com.lingomac.core.models.LiveConfigException
import com.lingomac.core.models.sanitizeApiKey
import com.lingomac.core.models.validateAsciiHeaderKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.Base64

class OpenAIRealtimeCodec : LiveProtocolCodec {

    override fun buildConnectRequest(config: LiveSessionConfig): Request {
        val cleanKey = sanitizeApiKey(config.apiKey)
        if (config.profile.requiresAPIKey && cleanKey.isEmpty()) {
            throw LiveConfigException.MissingApiKey(config.profile.name)
        }
        if (cleanKey.isNotEmpty()) {
            validateAsciiHeaderKey(cleanKey)
        }

        val resolvedWs = config.profile.resolveWebSocketURL()
        val httpCandidate = when {
            resolvedWs.startsWith("wss://", ignoreCase = true) -> "https://${resolvedWs.substring(6)}"
            resolvedWs.startsWith("ws://", ignoreCase = true) -> "http://${resolvedWs.substring(5)}"
            else -> resolvedWs
        }
        val httpUrl = httpCandidate.toHttpUrlOrNull()
            ?: throw LiveConfigException.InvalidWebSocketUrl(resolvedWs)

        val urlBuilder = httpUrl.newBuilder()
        if (config.profile.model.isNotBlank() && httpUrl.queryParameter("model").isNullOrBlank()) {
            urlBuilder.setQueryParameter("model", config.profile.model.trim())
        }

        val builder = Request.Builder()
            .url(urlBuilder.build())
            .header("OpenAI-Beta", "realtime=v1")
        if (cleanKey.isNotEmpty()) {
            builder.header("Authorization", "Bearer $cleanKey")
        }
        return builder.build()
    }

    override fun buildSetupMessage(config: LiveSessionConfig, systemPrompt: String): String {
        val payload = buildJsonObject {
            put("type", "session.update")
            putJsonObject("session") {
                putJsonArray("modalities") {
                    add(kotlinx.serialization.json.JsonPrimitive("text"))
                    if (config.enableAudioOutput) {
                        add(kotlinx.serialization.json.JsonPrimitive("audio"))
                    }
                }
                put("instructions", systemPrompt)
                if (config.profile.voiceName.isNotBlank()) {
                    put("voice", config.profile.voiceName)
                }
                put("input_audio_format", "pcm16")
                put("output_audio_format", "pcm16")
                putJsonObject("input_audio_transcription") {
                    put("model", "whisper-1")
                }
                putJsonObject("turn_detection") {
                    put("type", "server_vad")
                    put("threshold", 0.5)
                    put("prefix_padding_ms", 300)
                    put("silence_duration_ms", 500)
                }
            }
        }
        return payload.toString()
    }

    override fun buildAudioChunkMessage(pcm16Bytes: ByteArray, sampleRateHz: Int): String {
        val base64 = Base64.getEncoder().encodeToString(pcm16Bytes)
        return buildJsonObject {
            put("type", "input_audio_buffer.append")
            put("audio", base64)
        }.toString()
    }

    override fun buildVideoFrameMessage(jpegBytes: ByteArray): String? = null

    override fun buildTextTurnMessages(text: String): List<String> {
        val itemCreate = buildJsonObject {
            put("type", "conversation.item.create")
            putJsonObject("item") {
                put("type", "message")
                put("role", "user")
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "input_text")
                        put("text", text)
                    })
                })
            }
        }.toString()
        val responseCreate = buildJsonObject {
            put("type", "response.create")
        }.toString()
        return listOf(itemCreate, responseCreate)
    }

    override fun buildAudioCommitMessage(): String =
        buildJsonObject { put("type", "input_audio_buffer.commit") }.toString()

    override fun parseServerMessage(rawJson: String): List<LiveServerEvent> {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return emptyList()
        val type = root["type"]?.jsonPrimitive?.contentOrNull ?: return emptyList()

        return when (type) {
            "session.created", "session.updated" -> listOf(LiveServerEvent.SessionReady)
            "input_audio_buffer.speech_started" -> listOf(LiveServerEvent.Interrupted)
            "conversation.item.input_audio_transcription.delta" -> {
                val delta = root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (delta.isNotEmpty()) listOf(LiveServerEvent.InputTranscriptDelta(delta, isFinal = false)) else emptyList()
            }
            "conversation.item.input_audio_transcription.completed" -> {
                val transcript = root["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (transcript.isNotEmpty()) listOf(LiveServerEvent.InputTranscriptDelta(transcript, isFinal = true)) else emptyList()
            }
            "response.text.delta", "response.audio_transcript.delta" -> {
                val delta = root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (delta.isNotEmpty()) listOf(LiveServerEvent.OutputTextDelta(delta, isFinal = false)) else emptyList()
            }
            "response.audio.delta" -> {
                val b64 = root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val decoded = if (b64.isNotEmpty()) runCatching { Base64.getDecoder().decode(b64) }.getOrNull() else null
                if (decoded != null && decoded.isNotEmpty()) {
                    listOf(LiveServerEvent.OutputAudioChunk(decoded, 24_000))
                } else {
                    emptyList()
                }
            }
            "response.done" -> listOf(LiveServerEvent.TurnComplete)
            "error" -> {
                val msg = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: root["message"]?.jsonPrimitive?.contentOrNull
                    ?: "OpenAI Realtime 协议错误"
                listOf(LiveServerEvent.Error(msg))
            }
            else -> emptyList()
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
    }
}
