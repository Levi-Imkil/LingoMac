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

class GeminiProvider(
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
        val url = endpointURL(profile, stream = false)
        val httpRequest = makeRequest(url, buildTextPayload(request, profile), apiKey)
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

        val text = parseResponseText(raw)?.trim().orEmpty()
        if (text.isEmpty()) throw LLMException.EmptyResponse()
        text
    }

    override fun streamTranslateText(
        request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ): Flow<String> = stream(profile, apiKey) {
        buildTextPayload(request, profile)
    }

    override fun streamTranslateImage(
        request: LLMVisionRequest,
        profile: ProviderProfile,
        apiKey: String
    ): Flow<String> = stream(profile, apiKey) {
        buildVisionPayload(request, profile)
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
        val url = endpointURL(profile, stream = true)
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
                        val delta = parseResponseText(event.data)
                        if (!delta.isNullOrEmpty()) {
                            emittedAny = true
                            emit(delta)
                        }
                    }
                }
                for (event in parser.finish()) {
                    val delta = parseResponseText(event.data)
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
        if (apiKey.isNotBlank()) {
            builder.header("x-goog-api-key", apiKey)
        }
        return builder.build()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        fun endpointURL(profile: ProviderProfile, stream: Boolean): HttpUrl {
            val base = profile.normalizedBaseURL
            val modelPath = if (profile.model.startsWith("models/")) profile.model else "models/${profile.model}"
            val action = if (stream) "streamGenerateContent?alt=sse" else "generateContent"
            val full = "$base/$modelPath:$action"
            return full.toHttpUrlOrNull() ?: throw LLMException.InvalidURL(full)
        }

        fun buildTextPayload(request: LLMTextRequest, profile: ProviderProfile? = null): String {
            val obj = buildJsonObject {
                putJsonObject("system_instruction") {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", request.systemPrompt) })
                    })
                }
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", request.userPrompt) })
                        })
                    })
                })
                put("generationConfig", buildGenerationConfig(request.temperature, profile))
            }
            return obj.toString()
        }

        fun buildVisionPayload(request: LLMVisionRequest, profile: ProviderProfile? = null): String {
            val base64 = Base64.getEncoder().encodeToString(request.imageBytes)
            val obj = buildJsonObject {
                putJsonObject("system_instruction") {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", request.systemPrompt) })
                    })
                }
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", request.userPrompt) })
                            add(buildJsonObject {
                                putJsonObject("inline_data") {
                                    put("mime_type", request.mimeType)
                                    put("data", base64)
                                }
                            })
                        })
                    })
                })
                put("generationConfig", buildGenerationConfig(request.temperature, profile))
            }
            return obj.toString()
        }

        private fun buildGenerationConfig(temperature: Double, profile: ProviderProfile?) = buildJsonObject {
            put("temperature", temperature)
            if (profile != null && !profile.enableThinking) {
                val modelLower = profile.model.lowercase()
                if (modelLower.contains("2.5") || modelLower.contains("gemini-3")) {
                    putJsonObject("thinkingConfig") {
                        put("thinkingBudget", 0)
                    }
                }
            }
        }

        fun parseResponseText(eventData: String): String? {
            val root = runCatching { json.parseToJsonElement(eventData) as? JsonObject }.getOrNull() ?: return null
            val candidates = root["candidates"]?.jsonArray ?: return null
            val parts = candidates.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray ?: return null
            val joined = parts.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.joinToString("")
            return joined.ifEmpty { null }
        }
    }
}
