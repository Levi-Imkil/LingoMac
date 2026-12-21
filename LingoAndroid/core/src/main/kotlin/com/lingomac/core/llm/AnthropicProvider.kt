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

class AnthropicProvider(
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
        val url = messagesURL(profile)
        val payload = buildTextPayload(request, profile, stream = false)
        val httpRequest = makeRequest(url, payload, apiKey)
        val targetClient = NetworkRoutingHelper.clientFor(url, client)

        val raw = try {
            targetClient.newCall(httpRequest).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw LLMException.HttpError(response.code, extractAPIErrorMessage(body))
                }
                body
            }
        } catch (e: LLMException) {
            throw e
        } catch (e: IOException) {
            throw LLMException.NetworkError(e.message ?: "IO 异常")
        }

        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: throw LLMException.DecodingError("无效 JSON")
        val content = root["content"]?.jsonArray ?: throw LLMException.DecodingError("缺少 content 数组")
        val text = content.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
            .joinToString("")
            .trim()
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
        val url = messagesURL(profile)
        val httpRequest = makeRequest(url, payloadBuilder(), apiKey)
        val targetClient = NetworkRoutingHelper.clientFor(url, client)

        try {
            targetClient.newCall(httpRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    val raw = response.body?.string().orEmpty()
                    throw LLMException.HttpError(response.code, extractAPIErrorMessage(raw))
                }
                val stream = response.body?.byteStream() ?: throw LLMException.EmptyResponse()
                val parser = SSEByteParser()
                val buffer = ByteArray(4096)
                var emittedAny = false

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = stream.read(buffer)
                    if (read == -1) break
                    for (event in parser.feedBytes(buffer, read)) {
                        val delta = parseStreamDelta(event.data)
                        if (!delta.isNullOrEmpty()) {
                            emittedAny = true
                            emit(delta)
                        }
                    }
                }
                for (event in parser.finish()) {
                    val delta = parseStreamDelta(event.data)
                    if (!delta.isNullOrEmpty()) {
                        emittedAny = true
                        emit(delta)
                    }
                }
                if (!emittedAny) throw LLMException.EmptyResponse()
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
            .header("anthropic-version", "2023-06-01")
        if (apiKey.isNotBlank()) {
            builder.header("x-api-key", apiKey)
        }
        return builder.build()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        fun messagesURL(profile: ProviderProfile): HttpUrl {
            val base = profile.normalizedBaseURL
            val full = if (base.endsWith("/messages")) base else "$base/messages"
            return full.toHttpUrlOrNull() ?: throw LLMException.InvalidURL(full)
        }

        fun buildTextPayload(request: LLMTextRequest, profile: ProviderProfile, stream: Boolean): String {
            val obj = buildJsonObject {
                put("model", profile.model)
                put("max_tokens", 4096)
                put("temperature", if (profile.enableThinking) 1.0 else request.temperature)
                put("stream", stream)
                put("system", request.systemPrompt)
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", request.userPrompt)
                    })
                })
                if (profile.enableThinking) {
                    putJsonObject("thinking") {
                        put("type", "enabled")
                        put("budget_tokens", 2048)
                    }
                }
            }
            return obj.toString()
        }

        fun buildVisionPayload(request: LLMVisionRequest, profile: ProviderProfile, stream: Boolean): String {
            val base64 = Base64.getEncoder().encodeToString(request.imageBytes)
            val obj = buildJsonObject {
                put("model", profile.model)
                put("max_tokens", 4096)
                put("temperature", if (profile.enableThinking) 1.0 else request.temperature)
                put("stream", stream)
                put("system", request.systemPrompt)
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "image")
                                putJsonObject("source") {
                                    put("type", "base64")
                                    put("media_type", request.mimeType)
                                    put("data", base64)
                                }
                            })
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", request.userPrompt)
                            })
                        })
                    })
                })
                if (profile.enableThinking) {
                    putJsonObject("thinking") {
                        put("type", "enabled")
                        put("budget_tokens", 2048)
                    }
                }
            }
            return obj.toString()
        }

        fun parseStreamDelta(eventData: String): String? {
            val root = runCatching { json.parseToJsonElement(eventData) as? JsonObject }.getOrNull() ?: return null
            val type = root["type"]?.jsonPrimitive?.contentOrNull ?: return null
            if (type == "content_block_delta") {
                return root["delta"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            }
            return null
        }
    }
}
