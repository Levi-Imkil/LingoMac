package com.lingomac.core.llm

import com.lingomac.core.models.ProviderProfile
import com.lingomac.core.models.ProviderType
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.net.Proxy
import java.util.concurrent.TimeUnit

sealed class LLMException(message: String) : Exception(message) {
    class MissingProfile : LLMException("未找到可用的模型配置，请先在设置中添加模型。")
    class MissingAPIKey(name: String) : LLMException("模型配置「$name」尚未填写 API Key，请在设置中配置。")
    class InvalidURL(url: String) : LLMException("无效的 API 地址：$url")
    class HttpError(val statusCode: Int, detail: String) : LLMException("API 请求失败 (HTTP $statusCode)：$detail")
    class DecodingError(detail: String) : LLMException("解析模型响应失败：$detail")
    class EmptyResponse : LLMException("模型返回了空内容。")
    class Cancelled : LLMException("翻译已取消。")
    class NetworkError(detail: String) : LLMException("网络请求异常：$detail")
}

data class LLMTextRequest(
    val systemPrompt: String,
    val userPrompt: String,
    val temperature: Double = 0.2
)

data class LLMVisionRequest(
    val systemPrompt: String,
    val userPrompt: String,
    val imageBytes: ByteArray,
    val mimeType: String = "image/jpeg",
    val temperature: Double = 0.2
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LLMVisionRequest) return false
        return systemPrompt == other.systemPrompt &&
            userPrompt == other.userPrompt &&
            imageBytes.contentEquals(other.imageBytes) &&
            mimeType == other.mimeType &&
            temperature == other.temperature
    }

    override fun hashCode(): Int {
        var result = systemPrompt.hashCode()
        result = 31 * result + userPrompt.hashCode()
        result = 31 * result + imageBytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + temperature.hashCode()
        return result
    }
}

interface LLMProvider {
    suspend fun translateText(request: LLMTextRequest, profile: ProviderProfile, apiKey: String): String
    fun streamTranslateText(request: LLMTextRequest, profile: ProviderProfile, apiKey: String): Flow<String>
    fun streamTranslateImage(request: LLMVisionRequest, profile: ProviderProfile, apiKey: String): Flow<String>
    suspend fun testConnection(profile: ProviderProfile, apiKey: String): String
}

object LLMProviderFactory {
    fun makeProvider(type: ProviderType, client: OkHttpClient = NetworkRoutingHelper.sharedClient): LLMProvider =
        when (type) {
            ProviderType.OPENAI_COMPATIBLE -> OpenAIProvider(client)
            ProviderType.ANTHROPIC -> AnthropicProvider(client)
            ProviderType.GEMINI -> GeminiProvider(client)
        }
}

private val errorJson = Json { ignoreUnknownKeys = true }

internal fun extractAPIErrorMessage(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return "未知错误"
    runCatching {
        val obj = errorJson.parseToJsonElement(trimmed).jsonObject
        obj["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content?.let { return it }
        obj["message"]?.jsonPrimitive?.content?.let { return it }
    }
    return trimmed.take(400)
}

object NetworkRoutingHelper {
    val sharedClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    val directClient: OkHttpClient = sharedClient.newBuilder()
        .proxy(Proxy.NO_PROXY)
        .readTimeout(300, TimeUnit.SECONDS)
        .build()

    /**
     * Returns true for loopback, RFC1918 LAN, Tailscale CGNAT (100.64.0.0/10), and .ts.net / .local hosts.
     */
    fun shouldBypassProxy(url: HttpUrl): Boolean {
        val host = url.host.lowercase()
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1" || host == "[::1]" ||
            host.endsWith(".local") || host.endsWith(".ts.net")
        ) {
            return true
        }
        val parts = host.split('.')
        if (parts.size == 4) {
            val octets = parts.map { it.toIntOrNull() }
            if (octets.all { it != null && it in 0..255 }) {
                val a = octets[0]!!
                val b = octets[1]!!
                if (a == 127) return true
                if (a == 10) return true
                if (a == 192 && b == 168) return true
                if (a == 172 && b in 16..31) return true
                if (a == 100 && b in 64..127) return true
            }
        }
        return false
    }

    fun shouldBypassProxy(rawUrl: String): Boolean {
        val normalized = if (rawUrl.contains("://")) rawUrl else "http://$rawUrl"
        return normalized.toHttpUrlOrNull()?.let { shouldBypassProxy(it) } ?: false
    }

    fun clientFor(url: HttpUrl, defaultClient: OkHttpClient): OkHttpClient =
        if (defaultClient === sharedClient && shouldBypassProxy(url)) directClient else defaultClient
}
