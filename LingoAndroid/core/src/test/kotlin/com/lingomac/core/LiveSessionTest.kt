package com.lingomac.core

import com.lingomac.core.live.GeminiLiveCodec
import com.lingomac.core.live.LiveServerEvent
import com.lingomac.core.live.LiveSessionConfig
import com.lingomac.core.live.LiveSessionEngine
import com.lingomac.core.live.LiveSessionState
import com.lingomac.core.live.LiveTranscriptAccumulator
import com.lingomac.core.live.OpenAIRealtimeCodec
import com.lingomac.core.models.AppSettings
import com.lingomac.core.models.LiveConfigException
import com.lingomac.core.models.LiveProtocolType
import com.lingomac.core.models.LiveProviderPreset
import com.lingomac.core.models.LiveProviderProfile
import com.lingomac.core.models.TargetLanguage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LiveSessionTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun geminiLiveCodecEncodesAndParsesMessages() {
        val codec = GeminiLiveCodec()
        val profile = LiveProviderPreset.GEMINI_LIVE_FLASH.makeProfile()
        assertEquals(LiveProviderProfile.GEMINI_LIVE_DEFAULT_MODEL, profile.model)
        val audioConfig = LiveSessionConfig(
            profile = profile,
            apiKey = "test-gemini-key",
            targetLanguage = TargetLanguage.ZH_HANS,
            enableAudioOutput = true,
            enableVision = true
        )

        val request = codec.buildConnectRequest(audioConfig)
        assertTrue(request.url.toString().contains("key=test-gemini-key"))
        assertEquals("test-gemini-key", request.header("x-goog-api-key"))

        val setupAudio = json.parseToJsonElement(codec.buildSetupMessage(audioConfig, "sys")).jsonObject
        val genCfg = setupAudio["setup"]!!.jsonObject["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", genCfg["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals(
            "Aoede",
            genCfg["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content
        )

        // Native audio Gemini Live models must stay AUDIO even when local playback is muted (avoiding close code 1007)
        val mutedNativeConfig = audioConfig.copy(enableAudioOutput = false)
        val setupMutedNative = json.parseToJsonElement(codec.buildSetupMessage(mutedNativeConfig, "sys")).jsonObject
        assertEquals(
            "AUDIO",
            setupMutedNative["setup"]!!.jsonObject["generationConfig"]!!.jsonObject["responseModalities"]!!.jsonArray[0].jsonPrimitive.content
        )

        // Non-native-audio models still allow TEXT modality when audio output is disabled
        val textConfig = audioConfig.copy(
            profile = profile.copy(model = "models/gemini-2.0-flash-exp"),
            enableAudioOutput = false
        )
        val setupText = json.parseToJsonElement(codec.buildSetupMessage(textConfig, "sys")).jsonObject
        assertEquals(
            "TEXT",
            setupText["setup"]!!.jsonObject["generationConfig"]!!.jsonObject["responseModalities"]!!.jsonArray[0].jsonPrimitive.content
        )

        val pcmSample = byteArrayOf(1, 2, 3, 4)
        val audioFrame = json.parseToJsonElement(codec.buildAudioChunkMessage(pcmSample, 16_000)).jsonObject
        assertEquals(
            "audio/pcm;rate=16000",
            audioFrame["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content
        )

        val jpegFrame = json.parseToJsonElement(codec.buildVideoFrameMessage(byteArrayOf(9, 8))).jsonObject
        assertEquals(
            "image/jpeg",
            jpegFrame["realtimeInput"]!!.jsonObject["video"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content
        )

        val textTurns = codec.buildTextTurnMessages("Hello")
        assertEquals(1, textTurns.size)

        // Parse setupComplete
        assertEquals(listOf(LiveServerEvent.SessionReady), codec.parseServerMessage("""{"setupComplete":{}}"""))

        // Parse thought filtering + output audio + transcription + turnComplete
        val pcmB64 = Base64.getEncoder().encodeToString(pcmSample)
        val serverMsg = """
            {
              "serverContent": {
                "interrupted": true,
                "inputTranscription": {"text": "Hello"},
                "outputTranscription": {"text": "你好"},
                "modelTurn": {
                  "parts": [
                    {"text": "internal thought", "thought": true},
                    {"text": "！"},
                    {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "$pcmB64"}}
                  ]
                },
                "turnComplete": true
              }
            }
        """.trimIndent()
        val parsed = codec.parseServerMessage(serverMsg)
        assertTrue(parsed.contains(LiveServerEvent.Interrupted))
        assertTrue(parsed.contains(LiveServerEvent.InputTranscriptDelta("Hello", false)))
        assertTrue(parsed.contains(LiveServerEvent.OutputTextDelta("你好", false)))
        assertTrue(parsed.contains(LiveServerEvent.OutputTextDelta("！", false)))
        assertTrue(parsed.none { it is LiveServerEvent.OutputTextDelta && it.text.contains("internal thought") })
        val audioEvent = parsed.filterIsInstance<LiveServerEvent.OutputAudioChunk>().single()
        assertEquals(24_000, audioEvent.sampleRateHz)
        assertArrayEquals(pcmSample, audioEvent.pcm16Bytes)
        assertTrue(parsed.contains(LiveServerEvent.TurnComplete))

        val errorParsed = codec.parseServerMessage("""{"error":{"message":"invalid api key"}}""")
        assertEquals(listOf(LiveServerEvent.Error("invalid api key")), errorParsed)
    }

    @Test
    fun openAIRealtimeCodecEncodesAndParsesMessages() {
        val codec = OpenAIRealtimeCodec()
        val profile = LiveProviderPreset.OPENAI_REALTIME.makeProfile()
        val config = LiveSessionConfig(
            profile = profile,
            apiKey = "sk-test",
            enableAudioOutput = true
        )

        val request = codec.buildConnectRequest(config)
        assertTrue(request.url.toString().contains("model=gpt-4o-realtime-preview"))
        assertEquals("Bearer sk-test", request.header("Authorization"))
        assertEquals("realtime=v1", request.header("OpenAI-Beta"))

        val setup = json.parseToJsonElement(codec.buildSetupMessage(config, "interpret")).jsonObject
        assertEquals("session.update", setup["type"]!!.jsonPrimitive.content)
        val session = setup["session"]!!.jsonObject
        assertEquals("server_vad", session["turn_detection"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("pcm16", session["input_audio_format"]!!.jsonPrimitive.content)
        assertEquals(2, session["modalities"]!!.jsonArray.size)

        val pcmSample = byteArrayOf(5, 6, 7, 8)
        val audioChunk = json.parseToJsonElement(codec.buildAudioChunkMessage(pcmSample, 16_000)).jsonObject
        assertEquals("input_audio_buffer.append", audioChunk["type"]!!.jsonPrimitive.content)
        assertNull(codec.buildVideoFrameMessage(byteArrayOf(1, 2)))
        assertEquals(2, codec.buildTextTurnMessages("Hi").size)
        assertTrue(codec.buildAudioCommitMessage().contains("input_audio_buffer.commit"))

        assertEquals(listOf(LiveServerEvent.SessionReady), codec.parseServerMessage("""{"type":"session.created"}"""))
        assertEquals(listOf(LiveServerEvent.Interrupted), codec.parseServerMessage("""{"type":"input_audio_buffer.speech_started"}"""))
        assertEquals(
            listOf(LiveServerEvent.InputTranscriptDelta("Hel", false)),
            codec.parseServerMessage("""{"type":"conversation.item.input_audio_transcription.delta","delta":"Hel"}""")
        )
        assertEquals(
            listOf(LiveServerEvent.InputTranscriptDelta("Hello world", true)),
            codec.parseServerMessage("""{"type":"conversation.item.input_audio_transcription.completed","transcript":"Hello world"}""")
        )
        assertEquals(
            listOf(LiveServerEvent.OutputTextDelta("你好", false)),
            codec.parseServerMessage("""{"type":"response.audio_transcript.delta","delta":"你好"}""")
        )
        val b64 = Base64.getEncoder().encodeToString(pcmSample)
        val audioEvt = codec.parseServerMessage("""{"type":"response.audio.delta","delta":"$b64"}""")
            .filterIsInstance<LiveServerEvent.OutputAudioChunk>()
            .single()
        assertArrayEquals(pcmSample, audioEvt.pcm16Bytes)
        assertEquals(listOf(LiveServerEvent.TurnComplete), codec.parseServerMessage("""{"type":"response.done"}"""))
        assertEquals(
            listOf(LiveServerEvent.Error("quota exceeded")),
            codec.parseServerMessage("""{"type":"error","error":{"message":"quota exceeded"}}""")
        )
    }

    @Test
    fun liveTranscriptAccumulatorDeduplicatesFinalTranscriptAndCommitsTurns() {
        val acc = LiveTranscriptAccumulator()
        acc.apply(LiveServerEvent.InputTranscriptDelta("Hel", false))
        acc.apply(LiveServerEvent.InputTranscriptDelta("lo", false))
        // Completed Whisper transcript should replace streaming deltas instead of duplicating
        val (afterFinal, _) = acc.apply(LiveServerEvent.InputTranscriptDelta("Hello there", true))
        assertEquals("Hello there", afterFinal.activeSourceText)

        acc.apply(LiveServerEvent.OutputTextDelta("你", false))
        acc.apply(LiveServerEvent.OutputTextDelta("好", false))

        val (afterDone, committed) = acc.apply(LiveServerEvent.TurnComplete)
        assertEquals("", afterDone.activeSourceText)
        assertEquals("", afterDone.activeTranslatedText)
        assertEquals(1, afterDone.segments.size)
        assertEquals("Hello there", committed?.sourceText)
        assertEquals("你好", committed?.translatedText)

        val cleared = acc.clear()
        assertTrue(cleared.segments.isEmpty())
    }

    @Test
    fun geminiLiveUrlNormalizationAndApiKeySanitization() {
        val codec = GeminiLiveCodec()
        val base = LiveProviderPreset.GEMINI_LIVE_FLASH.makeProfile()
        val expectedV1Beta = LiveProviderProfile.GEMINI_LIVE_DEFAULT_WS_URL
        val expectedV1Alpha =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent"

        assertEquals(expectedV1Beta, base.copy(websocketURL = "https://generativelanguage.googleapis.com").resolveWebSocketURL())
        assertEquals(expectedV1Beta, base.copy(websocketURL = "https://generativelanguage.googleapis.com/v1beta").resolveWebSocketURL())
        assertEquals(expectedV1Alpha, base.copy(websocketURL = "https://generativelanguage.googleapis.com/v1alpha").resolveWebSocketURL())
        assertEquals(expectedV1Beta, base.copy(websocketURL = "generativelanguage.googleapis.com").resolveWebSocketURL())
        assertEquals(expectedV1Beta, base.copy(websocketURL = "wss：//generativelanguage.googleapis.com/v1beta").resolveWebSocketURL())
        assertEquals(expectedV1Beta, base.copy(websocketURL = "   ").resolveWebSocketURL())

        // Placeholder ?key=YOUR_API_KEY gets replaced by sanitized key
        val placeholderReq = codec.buildConnectRequest(
            LiveSessionConfig(
                profile = base.copy(websocketURL = "$expectedV1Beta?key=YOUR_API_KEY"),
                apiKey = "  AIza\n\r\u200BTestKey123  "
            )
        )
        assertEquals("AIzaTestKey123", placeholderReq.url.queryParameter("key"))
        assertEquals("AIzaTestKey123", placeholderReq.header("x-goog-api-key"))

        // Ephemeral access_token skips adding key query param and x-goog-api-key header
        val tokenReq = codec.buildConnectRequest(
            LiveSessionConfig(
                profile = base.copy(websocketURL = "$expectedV1Beta?access_token=tok123"),
                apiKey = "AIzaShouldNotAttach"
            )
        )
        assertEquals("tok123", tokenReq.url.queryParameter("access_token"))
        assertNull(tokenReq.url.queryParameter("key"))
        assertNull(tokenReq.header("x-goog-api-key"))

        // Non-ASCII API key throws InvalidApiKey (not InvalidWebSocketUrl)
        val badKeyErr = runCatching {
            codec.buildConnectRequest(LiveSessionConfig(profile = base, apiKey = "密钥错误"))
        }.exceptionOrNull()
        assertTrue(badKeyErr is LiveConfigException.InvalidApiKey)

        // Malformed URL with whitespace or unsupported scheme throws InvalidWebSocketUrl
        val spaceUrlErr = runCatching {
            base.copy(websocketURL = "wss://example.com/bad path").resolveWebSocketURL()
        }.exceptionOrNull()
        assertTrue(spaceUrlErr is LiveConfigException.InvalidWebSocketUrl)

        val ftpUrlErr = runCatching {
            base.copy(websocketURL = "ftp://example.com/live").resolveWebSocketURL()
        }.exceptionOrNull()
        assertTrue(ftpUrlErr is LiveConfigException.InvalidWebSocketUrl)
    }

    @Test
    fun openAIRealtimeUrlNormalization() {
        val base = LiveProviderPreset.OPENAI_REALTIME.makeProfile()
        assertEquals(
            "wss://api.openai.com/v1/realtime",
            base.copy(websocketURL = "https://api.openai.com/v1").resolveWebSocketURL()
        )
        assertEquals(
            "ws://192.168.1.5:8080/v1/realtime",
            base.copy(websocketURL = "http://192.168.1.5:8080/v1").resolveWebSocketURL()
        )
        assertEquals(
            "wss://api.openai.com/v1/realtime",
            base.copy(websocketURL = "api.openai.com/v1/realtime").resolveWebSocketURL()
        )
    }

    @Test
    fun appSettingsMigratesRetiredGeminiLiveModel() {
        val retired = LiveProviderProfile(
            name = "Old Gemini Live",
            protocolType = LiveProtocolType.GEMINI_LIVE,
            websocketURL = LiveProviderProfile.GEMINI_LIVE_DEFAULT_WS_URL,
            model = "models/gemini-2.5-flash-native-audio-preview-09-2025"
        )
        val normalized = AppSettings(liveProfiles = listOf(retired)).normalized()
        assertEquals(LiveProviderProfile.GEMINI_LIVE_DEFAULT_MODEL, normalized.liveProfiles.single().model)
        assertFalse(normalized.liveProfiles.single().model.contains("09-2025"))
    }

    @Test
    fun abortWithErrorCancelsConnectionAndRejectsMedia() {
        // Hold the handshake locally so media can be queued without contacting a server.
        val handshake = CompletableFuture<Call>()
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            handshake.complete(chain.call())
            release.await(10, TimeUnit.SECONDS)
            throw IOException("Handshake stopped")
        }.build()
        val engine = LiveSessionEngine(baseClient = client)
        try {
            val config = LiveSessionConfig(
                profile = LiveProviderPreset.GEMINI_LIVE_FLASH.makeProfile(),
                apiKey = "test-key",
                enableVision = true
            )
            engine.connect(config)
            val call = handshake.get(5, TimeUnit.SECONDS)
            val bytes = byteArrayOf(1, 2)
            assertTrue(engine.sendAudioPcm16(bytes))
            assertTrue(engine.sendVideoJpeg(bytes))

            engine.abortWithError("boom")
            assertTrue(call.isCanceled())
            assertEquals(LiveSessionState.ERROR, engine.state.value)
            assertEquals("boom", engine.lastError.value)
            assertFalse(engine.sendAudioPcm16(bytes))
            assertFalse(engine.sendVideoJpeg(bytes))
        } finally {
            release.countDown()
            client.dispatcher.executorService.shutdown()
        }
        // The late failure callback must not overwrite the reason for aborting.
        assertTrue(client.dispatcher.executorService.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals("boom", engine.lastError.value)
        engine.abortWithError()
        assertEquals("boom", engine.lastError.value)
    }

    @Test
    fun liveSessionEngineTestConnectionValidatesConfigQuickly() = runTest {
        val engine = LiveSessionEngine()
        val profile = LiveProviderPreset.GEMINI_LIVE_FLASH.makeProfile()

        val missingErr = runCatching { engine.testConnection(profile, "   ") }.exceptionOrNull()
        assertTrue(missingErr is LiveConfigException.MissingApiKey)

        val invalidKeyErr = runCatching { engine.testConnection(profile, "中文密钥") }.exceptionOrNull()
        assertTrue(invalidKeyErr is LiveConfigException.InvalidApiKey)

        val invalidUrlErr = runCatching {
            engine.testConnection(profile.copy(websocketURL = "ftp://bad.example/ws"), "AIzaValidKey")
        }.exceptionOrNull()
        assertTrue(invalidUrlErr is LiveConfigException.InvalidWebSocketUrl)
    }
}
