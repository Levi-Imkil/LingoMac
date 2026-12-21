package com.lingomac.core.llm

import com.lingomac.core.models.ProviderProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64

class OpenAIProvider(
    private val client: OkHttpClient = NetworkRoutingHelper.sharedClient
) : LLMProvider {

    override suspend fun translateText(
        request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ): String = withContext(Dispatchers.IO) {
        if (profile.requiresAPIKey && apiKey.isBlank()) {
            throw LLMException.MissingAPIKey(profile.name)
        }
        val url = chatCompletionsURL(profile)
        val payload = buildTextPayload(request, profile, stream = false)
        val httpRequest = makeRequest(url, payload, apiKey)
        val targetClient = NetworkRoutingHelper.clientFor(url, client)

        val responseBody = try {
            targetClient.newCall(httpRequest).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw LLMException.HttpError(response.code, extractAPIErrorMessage(raw))
                }
                raw
            }
        } catch (e: LLMException) {
            throw e
        } catch (e: IOException) {
            throw LLMException.NetworkError(e.message ?: "IO 异常")
        }

        val text = parseStreamDelta(responseBody)?.trim().orEmpty()
        if (text.isEmpty()) throw LLMException.EmptyResponse()
        text
    }

    override fun streamTranslateText(
        request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ): Flow<String> = stream(profile, apiKey) {
        buildTextPayload(request, profile, stream = true)
    }

    override fun streamTranslateImage(
        request: LLMVisionRequest,
        profile: ProviderProfile,
        apiKey: String
    ): Flow<String> = stream(profile, apiKey) {
        buildVisionPayload(request, profile, stream = true)
    }

    override suspend fun testConnection(profile: ProviderProfile, apiKey: String): String {
        val testReq = LLMTextRequest(
            systemPrompt = "Reply concisely with only the requested word.",
            userPrompt = "Say OK.",
            temperature = 0.0
        )
        return translateText(testReq, profile, apiKey)
    }

    private fun stream(
        profile: ProviderProfile,
        apiKey: String,
        payloadBuilder: () -> String
    ): Flow<String> = flow {
        if (profile.requiresAPIKey && apiKey.isBlank()) {
            throw LLMException.MissingAPIKey(profile.name)
        }
        val url = chatCompletionsURL(profile)
        val payload = payloadBuilder()
        val httpRequest = makeRequest(url, payload, apiKey)
        val targetClient = NetworkRoutingHelper.clientFor(url, client)

        val call = targetClient.newCall(httpRequest)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errRaw = response.body?.string().orEmpty()
                    throw LLMException.HttpError(response.code, extractAPIErrorMessage(errRaw))
                }
                val stream = response.body?.byteStream() ?: throw LLMException.EmptyResponse()
                val parser = SSEByteParser()
                val buffer = ByteArray(4096)
                var emittedAny = false

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = stream.read(buffer)
                    if (read == -1) break
                    val events = parser.feedBytes(buffer, read)
                    for (event in events) {
                        for (delta in parseStreamDeltas(event.data)) {
                            emittedAny = true
                            emit(delta)
                        }
                    }
                }
                for (event in parser.finish()) {
                    for (delta in parseStreamDeltas(event.data)) {
                        emittedAny = true
                        emit(delta)
                    }
                }
                if (!emittedAny) {
                    throw LLMException.EmptyResponse()
                }
            }
        } catch (e: LLMException) {
            throw e
        } catch (e: IOException) {
            throw LLMException.NetworkError(e.message ?: "流式连接中断")
        }
    }.flowOn(Dispatchers.IO)

    private fun makeRequest(url: HttpUrl, body: String, apiKey: String): Request {
        val builder = Request.Builder()
            .url(url)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
        if (apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer $apiKey")
        }
        return builder.build()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        fun chatCompletionsURL(profile: ProviderProfile): HttpUrl {
            var base = profile.normalizedBaseURL
            if (base.isEmpty()) throw LLMException.InvalidURL(base)

            if (!base.contains("://")) {
                val httpCandidate = "http://$base".toHttpUrlOrNull()
                base = if (httpCandidate != null && (NetworkRoutingHelper.shouldBypassProxy(httpCandidate) || base.contains(":"))) {
                    "http://$base"
                } else {
                    "https://$base"
                }
            }

            val parsedBase = base.toHttpUrlOrNull() ?: throw LLMException.InvalidURL(base)
            val full = when {
                base.endsWith("/chat/completions") -> base
                parsedBase.encodedPath.isEmpty() || parsedBase.encodedPath == "/" -> "$base/v1/chat/completions"
                else -> "$base/chat/completions"
            }
            return full.toHttpUrlOrNull() ?: throw LLMException.InvalidURL(full)
        }

        fun buildTextPayload(request: LLMTextRequest, profile: ProviderProfile, stream: Boolean): String {
            val obj = buildJsonObject {
                put("model", profile.model)
                put("temperature", request.temperature)
                put("stream", stream)
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", request.systemPrompt)
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", request.userPrompt)
                    })
                })
                applyThinkingConfig(this, profile)
            }
            return obj.toString()
        }

        fun buildVisionPayload(request: LLMVisionRequest, profile: ProviderProfile, stream: Boolean): String {
            val base64 = Base64.getEncoder().encodeToString(request.imageBytes)
            val dataUri = "data:${request.mimeType};base64,$base64"
            val obj = buildJsonObject {
                put("model", profile.model)
                put("temperature", request.temperature)
                put("stream", stream)
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", request.systemPrompt)
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", request.userPrompt)
                            })
                            add(buildJsonObject {
                                put("type", "image_url")
                                putJsonObject("image_url") {
                                    put("url", dataUri)
                                }
                            })
                        })
                    })
                })
                applyThinkingConfig(this, profile)
            }
            return obj.toString()
        }

        private fun applyThinkingConfig(builder: kotlinx.serialization.json.JsonObjectBuilder, profile: ProviderProfile) {
            val baseLower = profile.normalizedBaseURL.lowercase()
            val nameLower = profile.name.lowercase()

            if (baseLower.contains("volces.com") || baseLower.contains("volcengine")) {
                builder.putJsonObject("thinking") {
                    put("type", if (profile.enableThinking) "enabled" else "disabled")
                }
                return
            }

            if (baseLower.contains("dashscope.aliyuncs.com") || baseLower.contains("siliconflow.cn")) {
                builder.put("enable_thinking", profile.enableThinking)
                return
            }

            val isLocalOrOllama = baseLower.contains(":11434") ||
                nameLower.contains("ollama") ||
                NetworkRoutingHelper.shouldBypassProxy(baseLower)
            if (isLocalOrOllama) {
                builder.put("think", profile.enableThinking)
            }
        }

        fun parseStreamDeltas(eventData: String): List<String> {
            if (eventData == "[DONE]") return emptyList()
            parseStreamDelta(eventData)?.let { single ->
                return if (single.isEmpty()) emptyList() else listOf(single)
            }
            val results = mutableListOf<String>()
            for (rawLine in eventData.lineSequence()) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty() || trimmed == "[DONE]") continue
                val delta = parseStreamDelta(trimmed)
                if (!delta.isNullOrEmpty()) {
                    results.add(delta)
                }
            }
            return results
        }

        fun parseStreamDelta(eventData: String): String? {
            if (eventData == "[DONE]") return null
            val root = runCatching { json.parseToJsonElement(eventData) as? JsonObject }.getOrNull() ?: return null
            val choices = root["choices"]?.jsonArray ?: return null
            val first = choices.firstOrNull()?.jsonObject ?: return null
            first["delta"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull?.let { return it }
            first["message"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull?.let { return it }
            return null
        }
    }
}
