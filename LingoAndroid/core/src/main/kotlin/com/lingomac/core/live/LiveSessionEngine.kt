package com.lingomac.core.live

import com.lingomac.core.engine.PromptBuilder
import com.lingomac.core.llm.NetworkRoutingHelper
import com.lingomac.core.llm.extractAPIErrorMessage
import com.lingomac.core.models.LiveConfigException
import com.lingomac.core.models.LiveProtocolType
import com.lingomac.core.models.LiveProviderProfile
import com.lingomac.core.models.sanitizeApiKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

object LiveProtocolCodecFactory {
    fun forProtocol(type: LiveProtocolType): LiveProtocolCodec = when (type) {
        LiveProtocolType.GEMINI_LIVE -> GeminiLiveCodec()
        LiveProtocolType.OPENAI_REALTIME -> OpenAIRealtimeCodec()
    }
}

class LiveSessionEngine(
    private val promptBuilder: PromptBuilder = PromptBuilder(),
    private val baseClient: OkHttpClient = NetworkRoutingHelper.sharedClient
) {
    private val _state = MutableStateFlow(LiveSessionState.DISCONNECTED)
    val state: StateFlow<LiveSessionState> = _state.asStateFlow()

    private val _transcriptState = MutableStateFlow(LiveTranscriptSnapshot())
    val transcriptState: StateFlow<LiveTranscriptSnapshot> = _transcriptState.asStateFlow()

    private val _events = MutableSharedFlow<LiveServerEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<LiveServerEvent> = _events.asSharedFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val accumulator = LiveTranscriptAccumulator()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var activeCodec: LiveProtocolCodec? = null

    @Volatile
    private var activeConfig: LiveSessionConfig? = null

    fun connect(config: LiveSessionConfig) {
        disconnect()

        val cleanConfig = config.copy(apiKey = sanitizeApiKey(config.apiKey))
        if (cleanConfig.profile.requiresAPIKey && cleanConfig.apiKey.isBlank()) {
            val msg = LiveConfigException.MissingApiKey(cleanConfig.profile.name).message
                ?: "Live 模型尚未填写 API Key"
            _lastError.value = msg
            _state.value = LiveSessionState.ERROR
            _events.tryEmit(LiveServerEvent.Error(msg))
            return
        }

        val codec = LiveProtocolCodecFactory.forProtocol(cleanConfig.profile.protocolType)
        val request = try {
            codec.buildConnectRequest(cleanConfig)
        } catch (err: LiveConfigException) {
            val msg = err.message ?: "Live 配置无效"
            _lastError.value = msg
            _state.value = LiveSessionState.ERROR
            _events.tryEmit(LiveServerEvent.Error(msg))
            return
        } catch (err: Exception) {
            val msg = "建立连接失败：${err.message ?: cleanConfig.profile.websocketURL}"
            _lastError.value = msg
            _state.value = LiveSessionState.ERROR
            _events.tryEmit(LiveServerEvent.Error(msg))
            return
        }

        activeCodec = codec
        activeConfig = cleanConfig
        _lastError.value = null
        _state.value = LiveSessionState.CONNECTING

        val client = NetworkRoutingHelper.clientFor(request.url, baseClient)
            .newBuilder()
            .pingInterval(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()

        val systemPrompt = promptBuilder.liveInterpreterSystemPrompt(
            targetLanguage = cleanConfig.targetLanguage,
            interpretMode = cleanConfig.interpretMode,
            foreignLanguage = cleanConfig.foreignLanguage,
            includeVisionGuidance = cleanConfig.enableVision
        )

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (this@LiveSessionEngine.webSocket !== webSocket) return
                val setupMsg = codec.buildSetupMessage(cleanConfig, systemPrompt)
                webSocket.send(setupMsg)
                _state.value = LiveSessionState.READY
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (this@LiveSessionEngine.webSocket !== webSocket) return
                handleRawMessage(codec, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                // Gemini Live frequently sends JSON payloads in binary WebSocket frames
                if (this@LiveSessionEngine.webSocket !== webSocket) return
                handleRawMessage(codec, bytes.utf8())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (this@LiveSessionEngine.webSocket !== webSocket) return
                detachWebSocket()
                val detail = formatWebSocketFailure(t, response)
                _lastError.value = detail
                _state.value = LiveSessionState.ERROR
                _events.tryEmit(LiveServerEvent.Error(detail))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (this@LiveSessionEngine.webSocket !== webSocket) return
                detachWebSocket()
                if (code != 1000) {
                    val detail = "服务端关闭连接 ($code)：${reason.ifBlank { "请检查模型 ID、WebSocket 地址或 API Key" }}"
                    _lastError.value = detail
                    _state.value = LiveSessionState.ERROR
                    _events.tryEmit(LiveServerEvent.Error(detail))
                } else {
                    _state.value = LiveSessionState.DISCONNECTED
                }
                _events.tryEmit(LiveServerEvent.Closed(code, reason))
            }
        })
    }

    suspend fun testConnection(
        profile: LiveProviderProfile,
        apiKey: String,
        timeoutMs: Long = 15_000L
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = sanitizeApiKey(apiKey)
        val testConfig = LiveSessionConfig(
            profile = profile,
            apiKey = cleanKey,
            enableAudioOutput = true
        )
        val codec = LiveProtocolCodecFactory.forProtocol(profile.protocolType)
        val request = codec.buildConnectRequest(testConfig)

        val client = NetworkRoutingHelper.clientFor(request.url, baseClient)
            .newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()

        try {
            withTimeout(timeoutMs) {
                coroutineScope {
                    val result = CompletableDeferred<String>()
                    val startNanos = System.nanoTime()
                    val graceJobRef = AtomicReference<Job?>(null)
                    val wsRef = AtomicReference<WebSocket?>(null)

                    fun handleTestFrame(rawJson: String) {
                        val events = codec.parseServerMessage(rawJson)
                        val err = events.filterIsInstance<LiveServerEvent.Error>().firstOrNull()
                        if (err != null) {
                            graceJobRef.getAndSet(null)?.cancel()
                            if (result.completeExceptionally(Exception(err.message))) {
                                wsRef.get()?.close(1000, "test_error")
                            }
                            return
                        }
                        if (events.any { it is LiveServerEvent.SessionReady }) {
                            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
                            val modelLabel = profile.model.trim().ifEmpty { LiveProviderProfile.defaultModel(profile.protocolType) }
                            val confirmed = profile.protocolType == LiveProtocolType.GEMINI_LIVE ||
                                rawJson.contains("\"session.updated\"")
                            if (confirmed) {
                                graceJobRef.getAndSet(null)?.cancel()
                                if (result.complete("握手成功 (${elapsedMs}ms · $modelLabel)")) {
                                    wsRef.get()?.close(1000, "test_ok")
                                }
                            } else if (graceJobRef.get() == null) {
                                val delayed = launch {
                                    delay(1200L)
                                    if (result.complete("握手成功 (${elapsedMs}ms · $modelLabel)")) {
                                        wsRef.get()?.close(1000, "test_ok")
                                    }
                                }
                                if (!graceJobRef.compareAndSet(null, delayed)) {
                                    delayed.cancel()
                                }
                            }
                        }
                    }

                    val ws = client.newWebSocket(request, object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            val setupMsg = codec.buildSetupMessage(testConfig, "Connection test.")
                            webSocket.send(setupMsg)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            handleTestFrame(text)
                        }

                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            handleTestFrame(bytes.utf8())
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            graceJobRef.getAndSet(null)?.cancel()
                            result.completeExceptionally(Exception(formatWebSocketFailure(t, response)))
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            graceJobRef.getAndSet(null)?.cancel()
                            if (!result.isCompleted) {
                                val detail = "服务端关闭连接 ($code)：${reason.ifBlank { "请检查模型 ID、WebSocket 地址或 API Key" }}"
                                result.completeExceptionally(Exception(detail))
                            }
                        }
                    })
                    wsRef.set(ws)

                    try {
                        result.await()
                    } finally {
                        graceJobRef.getAndSet(null)?.cancel()
                        if (result.isCompleted) {
                            ws.close(1000, "test_done")
                        } else {
                            ws.cancel()
                        }
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            throw Exception("连接超时（${timeoutMs / 1000}s），请检查网络、代理或 WebSocket 地址")
        }
    }

    private fun formatWebSocketFailure(t: Throwable, response: Response?): String {
        val code = response?.code
        val rawBody = runCatching { response?.body?.string().orEmpty() }.getOrDefault("")
        val apiErr = if (rawBody.isNotBlank()) extractAPIErrorMessage(rawBody) else ""
        if (code != null) {
            val prefix = when (code) {
                401, 403 -> "鉴权失败 (HTTP $code)，请检查 API Key 与权限"
                404 -> "接口路径不存在 (HTTP 404)，请检查 WebSocket 地址或 API 版本"
                else -> "WebSocket 握手失败 (HTTP $code)"
            }
            val detail = when {
                apiErr.isNotBlank() && apiErr != "未知错误" -> apiErr
                response.message.isNotBlank() -> response.message
                !t.message.isNullOrBlank() -> t.message!!
                else -> ""
            }
            return if (detail.isNotBlank()) "$prefix：$detail" else prefix
        }
        return when (t) {
            is UnknownHostException -> "无法连接服务器（域名解析失败），请检查网络或代理设置"
            is SSLException -> "TLS 安全握手失败：${t.message ?: "请检查网络或代理证书"}"
            else -> t.message ?: "WebSocket 连接异常"
        }
    }

    private fun handleRawMessage(codec: LiveProtocolCodec, rawJson: String) {
        val parsed = codec.parseServerMessage(rawJson)
        for (event in parsed) {
            if (activeCodec !== codec) return
            when (event) {
                is LiveServerEvent.SessionReady -> {
                    _state.value = LiveSessionState.ACTIVE
                }
                is LiveServerEvent.Error -> abortWithError(event.message)
                is LiveServerEvent.InputTranscriptDelta,
                is LiveServerEvent.OutputTextDelta,
                is LiveServerEvent.TurnComplete -> {
                    val (snapshot, _) = accumulator.apply(event)
                    _transcriptState.value = snapshot
                }
                else -> Unit
            }
            _events.tryEmit(event)
        }
    }

    fun sendAudioPcm16(bytes: ByteArray, sampleRateHz: Int = activeConfig?.inputSampleRateHz ?: 16_000): Boolean {
        val ws = webSocket ?: return false
        val codec = activeCodec ?: return false
        if (bytes.isEmpty()) return false
        return ws.send(codec.buildAudioChunkMessage(bytes, sampleRateHz))
    }

    fun sendVideoJpeg(bytes: ByteArray): Boolean {
        val ws = webSocket ?: return false
        val codec = activeCodec ?: return false
        if (bytes.isEmpty()) return false
        val frame = codec.buildVideoFrameMessage(bytes) ?: return false
        return ws.send(frame)
    }

    fun sendText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val ws = webSocket ?: return false
        val codec = activeCodec ?: return false
        var ok = true
        for (frame in codec.buildTextTurnMessages(trimmed)) {
            ok = ws.send(frame) && ok
        }
        return ok
    }

    fun commitAudioTurn(): Boolean {
        val ws = webSocket ?: return false
        val codec = activeCodec ?: return false
        val frame = codec.buildAudioCommitMessage() ?: return false
        return ws.send(frame)
    }

    fun clearTranscripts() {
        _transcriptState.value = accumulator.clear()
    }

    private fun detachWebSocket(): WebSocket? {
        val ws = webSocket
        webSocket = null
        activeCodec = null
        activeConfig = null
        return ws
    }

    fun abortWithError(message: String? = null) {
        detachWebSocket()?.cancel()
        if (message != null) _lastError.value = message
        _state.value = LiveSessionState.ERROR
    }

    fun disconnect() {
        detachWebSocket()?.close(1000, "client_disconnect")
        _state.value = LiveSessionState.DISCONNECTED
    }
}
