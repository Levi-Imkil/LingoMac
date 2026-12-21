package com.lingomac.core.models

import com.lingomac.core.llm.NetworkRoutingHelper
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID

sealed class LiveConfigException(message: String) : Exception(message) {
    class MissingApiKey(profileName: String) :
        LiveConfigException("Live 模型「$profileName」尚未填写 API Key，请在设置中配置。")
    class InvalidApiKey(detail: String = "API Key 包含无效字符或换行，请重新粘贴纯英文/数字密钥。") :
        LiveConfigException(detail)
    class InvalidWebSocketUrl(detail: String) :
        LiveConfigException("无效的 WebSocket 地址：$detail")
}

private val invisibleChars = charArrayOf('\r', '\n', '\t', '\u200B', '\u200C', '\u200D', '\uFEFF', '\u00A0')

fun sanitizeApiKey(raw: String): String =
    buildString(raw.length) {
        for (ch in raw) {
            if (ch !in invisibleChars) append(ch)
        }
    }.trim()

fun validateAsciiHeaderKey(cleanKey: String) {
    if (cleanKey.any { it.code !in 0x21..0x7E }) {
        throw LiveConfigException.InvalidApiKey()
    }
}

@Serializable
enum class LiveProtocolType(val displayName: String) {
    @SerialName("gemini_live")
    GEMINI_LIVE("Google Gemini Live (WebSocket)"),

    @SerialName("openai_realtime")
    OPENAI_REALTIME("OpenAI Realtime 兼容 (WebSocket)")
}

enum class LiveProviderPreset(val displayName: String) {
    GEMINI_LIVE_FLASH("Gemini Live"),
    OPENAI_REALTIME("OpenAI Realtime"),
    QWEN_OMNI_REALTIME("通义 Qwen-Omni Realtime"),
    CUSTOM_LIVE("自定义 WebSocket Live");

    fun makeProfile(): LiveProviderProfile = when (this) {
        GEMINI_LIVE_FLASH -> LiveProviderProfile(
            name = "Gemini Live",
            protocolType = LiveProtocolType.GEMINI_LIVE,
            websocketURL = LiveProviderProfile.GEMINI_LIVE_DEFAULT_WS_URL,
            model = LiveProviderProfile.GEMINI_LIVE_DEFAULT_MODEL,
            voiceName = "Aoede",
            responseAudioEnabled = true,
            requiresAPIKey = true
        )
        OPENAI_REALTIME -> LiveProviderProfile(
            name = "OpenAI Realtime",
            protocolType = LiveProtocolType.OPENAI_REALTIME,
            websocketURL = LiveProviderProfile.OPENAI_REALTIME_DEFAULT_WS_URL,
            model = "gpt-4o-realtime-preview",
            voiceName = "alloy",
            responseAudioEnabled = true,
            requiresAPIKey = true
        )
        QWEN_OMNI_REALTIME -> LiveProviderProfile(
            name = "通义 Qwen-Omni Realtime",
            protocolType = LiveProtocolType.OPENAI_REALTIME,
            websocketURL = "wss://dashscope.aliyuncs.com/api-ws/v1/realtime",
            model = "qwen-omni-turbo-realtime",
            voiceName = "Cherry",
            responseAudioEnabled = true,
            requiresAPIKey = true
        )
        CUSTOM_LIVE -> LiveProviderProfile(
            name = "自定义 Live 模型",
            protocolType = LiveProtocolType.OPENAI_REALTIME,
            websocketURL = "wss://example.com/v1/realtime",
            model = "realtime-model",
            voiceName = "alloy",
            responseAudioEnabled = false,
            requiresAPIKey = true
        )
    }
}

@Serializable
data class LiveProviderProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val protocolType: LiveProtocolType,
    val websocketURL: String,
    val model: String,
    val voiceName: String = "Aoede",
    val responseAudioEnabled: Boolean = true,
    val requiresAPIKey: Boolean = true
) {
    val normalizedWebSocketURL: String
        get() = websocketURL.trim().trimEnd('/')

    fun resolveWebSocketURL(): String {
        val cleaned = buildString(websocketURL.length) {
            for (ch in websocketURL) {
                if (ch !in invisibleChars) append(ch)
            }
        }
            .trim()
            .trim('"', '\'', '`')
            .replace('：', ':')

        if (cleaned.isEmpty()) {
            return defaultWebSocketURL(protocolType)
        }
        if (cleaned.any { it.isWhitespace() }) {
            throw LiveConfigException.InvalidWebSocketUrl("地址中包含空格，请检查后重试")
        }

        val (wsScheme, httpEquivalent) = when {
            cleaned.startsWith("wss://", ignoreCase = true) -> "wss" to "https://${cleaned.substring(6)}"
            cleaned.startsWith("ws://", ignoreCase = true) -> "ws" to "http://${cleaned.substring(5)}"
            cleaned.startsWith("https://", ignoreCase = true) -> "wss" to "https://${cleaned.substring(8)}"
            cleaned.startsWith("http://", ignoreCase = true) -> "ws" to "http://${cleaned.substring(7)}"
            cleaned.contains("://") ->
                throw LiveConfigException.InvalidWebSocketUrl("仅支持 wss://、ws://、https:// 或 http:// 协议")
            cleaned.startsWith("ws:", ignoreCase = true) ||
                cleaned.startsWith("wss:", ignoreCase = true) ||
                cleaned.startsWith("http:", ignoreCase = true) ||
                cleaned.startsWith("https:", ignoreCase = true) ->
                throw LiveConfigException.InvalidWebSocketUrl("协议格式缺少 //：$cleaned")
            else -> {
                val isLocal = NetworkRoutingHelper.shouldBypassProxy(cleaned)
                val targetWs = if (isLocal) "ws" else "wss"
                val targetHttp = if (isLocal) "http" else "https"
                targetWs to "$targetHttp://$cleaned"
            }
        }

        val parsed = httpEquivalent.toHttpUrlOrNull()
            ?: throw LiveConfigException.InvalidWebSocketUrl(cleaned)
        val builder = parsed.newBuilder()
        val cleanPath = parsed.encodedPath.trimEnd('/')

        when (protocolType) {
            LiveProtocolType.GEMINI_LIVE -> {
                if (cleanPath.isEmpty() ||
                    cleanPath.equals("/v1beta", ignoreCase = true) ||
                    cleanPath.equals("/v1alpha", ignoreCase = true) ||
                    cleanPath.equals("/v1", ignoreCase = true)
                ) {
                    val apiVersion = if (cleanPath.equals("/v1alpha", ignoreCase = true)) "v1alpha" else "v1beta"
                    builder.encodedPath("/ws/google.ai.generativelanguage.$apiVersion.GenerativeService.BidiGenerateContent")
                } else if (parsed.encodedPath.length > 1 && parsed.encodedPath.endsWith("/")) {
                    builder.encodedPath(cleanPath)
                }
            }
            LiveProtocolType.OPENAI_REALTIME -> {
                if (cleanPath.isEmpty()) {
                    builder.encodedPath("/v1/realtime")
                } else if (cleanPath.equals("/v1", ignoreCase = true) ||
                    cleanPath.equals("/api-ws/v1", ignoreCase = true)
                ) {
                    builder.encodedPath("$cleanPath/realtime")
                } else if (parsed.encodedPath.length > 1 && parsed.encodedPath.endsWith("/")) {
                    builder.encodedPath(cleanPath)
                }
            }
        }

        val rebuiltStr = builder.build().toString()
        return when {
            rebuiltStr.startsWith("https://", ignoreCase = true) -> "$wsScheme://${rebuiltStr.substring(8)}"
            rebuiltStr.startsWith("http://", ignoreCase = true) -> "$wsScheme://${rebuiltStr.substring(7)}"
            else -> rebuiltStr
        }
    }

    companion object {
        const val GEMINI_LIVE_DEFAULT_WS_URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        const val GEMINI_LIVE_DEFAULT_MODEL = "models/gemini-live-1"
        const val OPENAI_REALTIME_DEFAULT_WS_URL = "wss://api.openai.com/v1/realtime"

        val RETIRED_GEMINI_LIVE_MODELS = setOf(
            "models/gemini-2.5-flash-native-audio-preview-09-2025",
            "gemini-2.5-flash-native-audio-preview-09-2025"
        )

        val RECOMMENDED_GEMINI_MODELS = listOf(
            "models/gemini-live-1",
            "models/gemini-4-live-translate",
            "models/gemini-4-live",
            "models/gemini-3.1-flash-live-preview",
            "models/gemini-2.5-flash-native-audio-preview-12-2025"
        )

        val RECOMMENDED_OPENAI_MODELS = listOf(
            "gpt-4o-realtime-preview",
            "qwen-omni-turbo-realtime"
        )

        fun defaultWebSocketURL(protocolType: LiveProtocolType): String = when (protocolType) {
            LiveProtocolType.GEMINI_LIVE -> GEMINI_LIVE_DEFAULT_WS_URL
            LiveProtocolType.OPENAI_REALTIME -> OPENAI_REALTIME_DEFAULT_WS_URL
        }

        fun defaultModel(protocolType: LiveProtocolType): String = when (protocolType) {
            LiveProtocolType.GEMINI_LIVE -> GEMINI_LIVE_DEFAULT_MODEL
            LiveProtocolType.OPENAI_REALTIME -> "gpt-4o-realtime-preview"
        }
    }
}
