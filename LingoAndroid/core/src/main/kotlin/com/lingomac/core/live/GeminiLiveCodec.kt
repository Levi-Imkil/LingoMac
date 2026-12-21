package com.lingomac.core.live

import com.lingomac.core.models.LiveConfigException
import com.lingomac.core.models.LiveProviderProfile
import com.lingomac.core.models.sanitizeApiKey
import com.lingomac.core.models.validateAsciiHeaderKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.Base64

class GeminiLiveCodec : LiveProtocolCodec {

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
        val hasAccessToken = httpUrl.queryParameter("access_token")?.isNotBlank() == true
        val existingKey = httpUrl.queryParameter("key")
        if (!hasAccessToken && cleanKey.isNotEmpty() && (existingKey == null || isPlaceholderKey(existingKey))) {
            urlBuilder.setQueryParameter("key", cleanKey)
        }

        val builder = Request.Builder().url(urlBuilder.build())
        if (!hasAccessToken && cleanKey.isNotEmpty()) {
            builder.header("x-goog-api-key", cleanKey)
        }
        return builder.build()
    }

    private fun isPlaceholderKey(value: String?): Boolean {
        if (value.isNullOrBlank()) return true
        return value.equals("YOUR_API_KEY", ignoreCase = true) ||
            value.equals("GEMINI_API_KEY", ignoreCase = true) ||
            value.equals("API_KEY", ignoreCase = true) ||
            value.startsWith("<") ||
            value.startsWith("{") ||
            value.startsWith("[") ||
            value.contains("YOUR_", ignoreCase = true)
    }

    override fun buildSetupMessage(config: LiveSessionConfig, systemPrompt: String): String {
        val trimmedModel = config.profile.model.trim().ifEmpty { LiveProviderProfile.GEMINI_LIVE_DEFAULT_MODEL }
        val modelPath = if (trimmedModel.startsWith("models/")) trimmedModel else "models/$trimmedModel"
        val lower = modelPath.lowercase()
        val isNativeAudioModel = lower.contains("native-audio") ||
            lower.contains("gemini-live") ||
            lower.contains("gemini-4-live") ||
            lower.contains("flash-live")
        // Native audio Gemini Live models reject TEXT modality with WebSocket close code 1007; keep AUDIO and mute locally when needed
        val modality = if (config.enableAudioOutput || isNativeAudioModel) "AUDIO" else "TEXT"

        val payload = buildJsonObject {
            putJsonObject("setup") {
                put("model", modelPath)
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") {
                        add(kotlinx.serialization.json.JsonPrimitive(modality))
                    }
                    if (modality == "AUDIO" && config.profile.voiceName.isNotBlank()) {
                        putJsonObject("speechConfig") {
                            putJsonObject("voiceConfig") {
                                putJsonObject("prebuiltVoiceConfig") {
                                    put("voiceName", config.profile.voiceName)
                                }
                            }
                        }
                    }
                }
                putJsonObject("systemInstruction") {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", systemPrompt) })
                    })
                }
                putJsonObject("inputAudioTranscription") {}
                putJsonObject("outputAudioTranscription") {}
            }
        }
        return payload.toString()
    }

    override fun buildAudioChunkMessage(pcm16Bytes: ByteArray, sampleRateHz: Int): String {
        val base64 = Base64.getEncoder().encodeToString(pcm16Bytes)
        return buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("audio") {
                    put("mimeType", "audio/pcm;rate=$sampleRateHz")
                    put("data", base64)
                }
            }
        }.toString()
    }

    override fun buildVideoFrameMessage(jpegBytes: ByteArray): String {
        val base64 = Base64.getEncoder().encodeToString(jpegBytes)
        return buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("video") {
                    put("mimeType", "image/jpeg")
                    put("data", base64)
                }
            }
        }.toString()
    }

    override fun buildTextTurnMessages(text: String): List<String> {
        val frame = buildJsonObject {
            putJsonObject("clientContent") {
                put("turns", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", text) })
                        })
                    })
                })
                put("turnComplete", true)
            }
        }.toString()
        return listOf(frame)
    }

    override fun buildAudioCommitMessage(): String? = null

    override fun parseServerMessage(rawJson: String): List<LiveServerEvent> {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return emptyList()
        val events = mutableListOf<LiveServerEvent>()

        root["error"]?.jsonObject?.let { errObj ->
            val message = errObj["message"]?.jsonPrimitive?.contentOrNull ?: "Gemini Live 协议错误"
            events.add(LiveServerEvent.Error(message))
            return events
        }

        if (root.containsKey("setupComplete")) {
            events.add(LiveServerEvent.SessionReady)
        }

        val serverContent = root["serverContent"]?.jsonObject ?: return events

        if (serverContent["interrupted"]?.jsonPrimitive?.booleanOrNull == true) {
            events.add(LiveServerEvent.Interrupted)
        }

        serverContent["inputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotEmpty() }
            ?.let { events.add(LiveServerEvent.InputTranscriptDelta(it, isFinal = false)) }

        serverContent["outputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotEmpty() }
            ?.let { events.add(LiveServerEvent.OutputTextDelta(it, isFinal = false)) }

        serverContent["modelTurn"]?.jsonObject?.get("parts")?.jsonArray?.forEach { partEl ->
            val part = partEl as? JsonObject ?: return@forEach
            if (part["thought"]?.jsonPrimitive?.booleanOrNull == true) return@forEach

            part["text"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotEmpty() }
                ?.let { events.add(LiveServerEvent.OutputTextDelta(it, isFinal = false)) }

            part["inlineData"]?.jsonObject?.let { inline ->
                val mime = inline["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val dataB64 = inline["data"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (mime.startsWith("audio/pcm", ignoreCase = true) && dataB64.isNotEmpty()) {
                    val decoded = runCatching { Base64.getDecoder().decode(dataB64) }.getOrNull()
                    if (decoded != null && decoded.isNotEmpty()) {
                        val rate = parseSampleRate(mime) ?: 24_000
                        events.add(LiveServerEvent.OutputAudioChunk(decoded, rate))
                    }
                }
            }
        }

        if (serverContent["turnComplete"]?.jsonPrimitive?.booleanOrNull == true) {
            events.add(LiveServerEvent.TurnComplete)
        }

        return events
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val rateRegex = Regex("rate=(\\d+)", RegexOption.IGNORE_CASE)

        internal fun parseSampleRate(mimeType: String): Int? =
            rateRegex.find(mimeType)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }
}
