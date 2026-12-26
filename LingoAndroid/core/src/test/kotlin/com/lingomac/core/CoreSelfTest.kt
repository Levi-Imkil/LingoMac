package com.lingomac.core

import com.lingomac.core.engine.LanguageDetector
import com.lingomac.core.engine.PromptBuilder
import com.lingomac.core.engine.TranslationEngine
import com.lingomac.core.llm.AnthropicProvider
import com.lingomac.core.llm.GeminiProvider
import com.lingomac.core.llm.LLMException
import com.lingomac.core.llm.LLMProvider
import com.lingomac.core.llm.LLMTextRequest
import com.lingomac.core.llm.LLMVisionRequest
import com.lingomac.core.llm.NetworkRoutingHelper
import com.lingomac.core.llm.OpenAIProvider
import com.lingomac.core.llm.SSEByteParser
import com.lingomac.core.llm.SSEParser
import com.lingomac.core.models.AppSettings
import com.lingomac.core.models.BatchTranslationItem
import com.lingomac.core.models.LiveProtocolType
import com.lingomac.core.models.LiveProviderPreset
import com.lingomac.core.models.ProviderPreset
import com.lingomac.core.models.ProviderProfile
import com.lingomac.core.models.ProviderType
import com.lingomac.core.models.SemanticVersion
import com.lingomac.core.models.TargetLanguage
import com.lingomac.core.models.TranslationEntryKind
import com.lingomac.core.models.TranslationHistoryItem
import com.lingomac.core.models.TranslationStyle
import com.lingomac.core.models.UpdateCheckInterval
import com.lingomac.core.models.UpdateException
import com.lingomac.core.models.UpdateSource
import com.lingomac.core.ocr.OcrLayoutProcessor
import com.lingomac.core.ocr.OcrLineBox
import com.lingomac.core.security.CaptureHandoffStore
import com.lingomac.core.storage.InMemorySecretStore
import com.lingomac.core.storage.SettingsStore
import com.lingomac.core.update.GitHubUpdateService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private class MockLLMProvider(
    private val handler: (LLMTextRequest, ProviderProfile) -> String = { _, _ -> "模拟译文" }
) : LLMProvider {
    var calls = 0

    override suspend fun translateText(
        request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ): String {
        calls++
        if (profile.requiresAPIKey && apiKey.isEmpty()) {
            throw LLMException.MissingAPIKey(profile.name)
        }
        return handler(request, profile)
    }

    override fun streamTranslateText(
        request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ): Flow<String> = flow {
        calls++
        if (profile.requiresAPIKey && apiKey.isEmpty()) {
            throw LLMException.MissingAPIKey(profile.name)
        }
        emit(handler(request, profile))
    }

    override fun streamTranslateImage(
        request: LLMVisionRequest,
        profile: ProviderProfile,
        apiKey: String
    ): Flow<String> = flow {
        emit("截图")
        emit("译文")
    }

    override suspend fun testConnection(profile: ProviderProfile, apiKey: String): String = "OK"
}

class CoreSelfTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun sseParserHandlesCommentsAndEvents() {
        val parser = SSEParser()
        assertNull(parser.feedLine(": keepalive"))
        assertNull(parser.feedLine("event: content_block_delta"))
        assertNull(parser.feedLine("data: {\"type\":\"content_block_delta\",\"delta\":{\"text\":\"你好\"}}"))
        val evt = parser.feedLine("")
        assertNotNull(evt)
        assertEquals("content_block_delta", evt!!.event)
        assertEquals("{\"type\":\"content_block_delta\",\"delta\":{\"text\":\"你好\"}}", evt.data)
    }

    @Test
    fun sseByteParserHandlesMultiEventReasoningStreamAndUTF8() {
        val rawSSE = (
            "data: {\"choices\":[{\"delta\":{\"content\":\"\",\"reasoning_content\":\"Thinking...\"}}]}\r\n\r\n" +
                "data: {\"choices\":[{\"delta\":{\"content\":\"你好\",\"reasoning_content\":\"\"}}]}\n\n" +
                "data: {\"choices\":[{\"delta\":{\"content\":\"世界\",\"reasoning_content\":\"\"}}]}\n\n" +
                "data: [DONE]\n\n"
            ).toByteArray(Charsets.UTF_8)

        val parser = SSEByteParser()
        val events = mutableListOf<String>()
        for (chunk in rawSSE.toList().chunked(5)) {
            events += parser.feedBytes(chunk.toByteArray()).map { it.data }
        }
        events += parser.finish().map { it.data }

        val deltas = events.flatMap { OpenAIProvider.parseStreamDeltas(it) }
        assertEquals(listOf("你好", "世界"), deltas)
    }

    @Test
    fun openAIURLNormalizationAndDeltaParsing() {
        val bareTailscale = ProviderProfile(
            name = "Tailscale Ollama",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "100.88.1.2:11434",
            model = "qwen2.5:7b",
            requiresAPIKey = false
        )
        assertEquals(
            "http://100.88.1.2:11434/v1/chat/completions",
            OpenAIProvider.chatCompletionsURL(bareTailscale).toString()
        )

        val withV1 = bareTailscale.copy(baseURL = "https://api.openai.com/v1/")
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            OpenAIProvider.chatCompletionsURL(withV1).toString()
        )

        val explicit = bareTailscale.copy(baseURL = "https://example.com/custom/chat/completions")
        assertEquals(
            "https://example.com/custom/chat/completions",
            OpenAIProvider.chatCompletionsURL(explicit).toString()
        )
    }

    @Test
    fun networkRoutingBypassesProxyForLocalLanAndTailscale() {
        assertTrue(NetworkRoutingHelper.shouldBypassProxy("http://127.0.0.1:11434/v1".toHttpUrl()))
        assertTrue(NetworkRoutingHelper.shouldBypassProxy("http://localhost:11434".toHttpUrl()))
        assertTrue(NetworkRoutingHelper.shouldBypassProxy("http://192.168.1.10:8080".toHttpUrl()))
        assertTrue(NetworkRoutingHelper.shouldBypassProxy("http://10.0.0.5:11434".toHttpUrl()))
        assertTrue(NetworkRoutingHelper.shouldBypassProxy("http://172.16.0.9:11434".toHttpUrl()))
        assertTrue(NetworkRoutingHelper.shouldBypassProxy("http://100.64.0.1:11434".toHttpUrl()))
        assertTrue(NetworkRoutingHelper.shouldBypassProxy("http://100.127.255.254:11434".toHttpUrl()))
        assertTrue(NetworkRoutingHelper.shouldBypassProxy("http://my-mac.ts.net:11434".toHttpUrl()))
        assertTrue(NetworkRoutingHelper.shouldBypassProxy("http://ollama.local:11434".toHttpUrl()))

        assertFalse(NetworkRoutingHelper.shouldBypassProxy("https://api.openai.com/v1".toHttpUrl()))
        assertFalse(NetworkRoutingHelper.shouldBypassProxy("https://api.deepseek.com/v1".toHttpUrl()))
        assertFalse(NetworkRoutingHelper.shouldBypassProxy("http://100.63.255.1:11434".toHttpUrl()))
        assertFalse(NetworkRoutingHelper.shouldBypassProxy("http://100.128.0.1:11434".toHttpUrl()))
    }

    @Test
    fun thinkingTogglePerVendorAndLegacyDecode() {
        val req = LLMTextRequest("sys", "usr", 0.2)

        val volc = ProviderPreset.VOLCENGINE_ARK.makeProfile().copy(enableThinking = false)
        val volcBody = json.parseToJsonElement(OpenAIProvider.buildTextPayload(req, volc, true)).jsonObject
        assertEquals("disabled", volcBody["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        val qwen = ProviderPreset.QWEN.makeProfile().copy(enableThinking = true)
        val qwenBody = json.parseToJsonElement(OpenAIProvider.buildTextPayload(req, qwen, false)).jsonObject
        assertEquals(true, qwenBody["enable_thinking"]!!.jsonPrimitive.boolean)

        val ollama = ProviderPreset.OLLAMA.makeProfile().copy(enableThinking = false)
        val ollamaBody = json.parseToJsonElement(OpenAIProvider.buildTextPayload(req, ollama, false)).jsonObject
        assertEquals(false, ollamaBody["think"]!!.jsonPrimitive.boolean)

        val gemini = ProviderPreset.GEMINI.makeProfile().copy(enableThinking = false)
        val geminiBody = json.parseToJsonElement(GeminiProvider.buildTextPayload(req, gemini)).jsonObject
        assertEquals(0, geminiBody["generationConfig"]!!.jsonObject["thinkingConfig"]!!.jsonObject["thinkingBudget"]!!.jsonPrimitive.int)

        val claude = ProviderPreset.CLAUDE.makeProfile().copy(enableThinking = true)
        val claudeBody = json.parseToJsonElement(AnthropicProvider.buildTextPayload(req, claude, true)).jsonObject
        assertEquals(1.0, claudeBody["temperature"]!!.jsonPrimitive.double, 0.001)
        assertEquals("enabled", claudeBody["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        // Legacy JSON missing newer fields decodes safely with defaults
        val legacyJson = """{"id":"legacy-1","name":"Old","providerType":"openai_compatible","baseURL":"https://api.openai.com/v1","model":"gpt-4o-mini"}"""
        val decoded = SettingsStore.json.decodeFromString<ProviderProfile>(legacyJson)
        assertEquals(false, decoded.enableThinking)
        assertEquals(true, decoded.supportsVision)
        assertEquals(true, decoded.requiresAPIKey)
        assertEquals(0.2, decoded.temperature, 0.001)
    }

    @Test
    fun anthropicAndGeminiUrlsAndParsing() {
        val claude = ProviderPreset.CLAUDE.makeProfile()
        assertEquals("https://api.anthropic.com/v1/messages", AnthropicProvider.messagesURL(claude).toString())
        assertEquals(
            "你好",
            AnthropicProvider.parseStreamDelta("""{"type":"content_block_delta","delta":{"text":"你好"}}""")
        )

        val gemini = ProviderPreset.GEMINI.makeProfile()
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse",
            GeminiProvider.endpointURL(gemini, stream = true).toString()
        )
        assertEquals(
            "世界",
            GeminiProvider.parseResponseText("""{"candidates":[{"content":{"parts":[{"text":"世"},{"text":"界"}]}}]}""")
        )
    }

    @Test
    fun languageDetectorResolvesDefaultTargetAndAutoSwap() {
        val detector = LanguageDetector()
        assertEquals(TargetLanguage.JA, detector.detect("こんにちは世界"))
        assertEquals(TargetLanguage.KO, detector.detect("안녕하세요"))
        assertEquals(TargetLanguage.RU, detector.detect("Привет мир"))

        val (_, enTarget) = detector.resolveTargetLanguage("Hello, how are you?", TargetLanguage.AUTO)
        assertEquals(TargetLanguage.ZH_HANS, enTarget)

        val (_, zhTarget) = detector.resolveTargetLanguage("你好世界", TargetLanguage.AUTO, autoChineseToEnglish = true)
        assertEquals(TargetLanguage.EN, zhTarget)

        val (_, zhNoSwap) = detector.resolveTargetLanguage("你好世界", TargetLanguage.AUTO, autoChineseToEnglish = false)
        assertEquals(TargetLanguage.ZH_HANS, zhNoSwap)

        val (_, zhToJa) = detector.resolveTargetLanguage(
            "你好世界",
            TargetLanguage.AUTO,
            autoChineseToEnglish = true,
            chineseTargetLanguage = TargetLanguage.JA
        )
        assertEquals(TargetLanguage.JA, zhToJa)
    }

    @Test
    fun promptBuilderStripsCodeFencesForBatchJSON() {
        val items = listOf(BatchTranslationItem("1", "Hello"), BatchTranslationItem("2", "World"))
        val fenced = "Here is the JSON:\n```json\n{\"translations\":[{\"id\":\"1\",\"translation\":\"你好\"},{\"id\":\"2\",\"translation\":\"世界\"}]}\n```"
        val parsed = PromptBuilder.parseBatchResponse(fenced, items)
        assertEquals(mapOf("1" to "你好", "2" to "世界"), parsed)

        val flat = PromptBuilder.parseBatchResponse("{\"1\":\"嗨\",\"2\":\"世界\"}", items)
        assertEquals(mapOf("1" to "嗨", "2" to "世界"), flat)
    }

    @Test
    fun translationEngineCacheStreamingBatchAndHistory() = runTest {
        val dir = Files.createTempDirectory("lingo_engine_test").toFile()
        try {
            val secrets = InMemorySecretStore()
            val store = SettingsStore(dir, secrets)
            val profile = ProviderPreset.OPENAI.makeProfile()
            store.saveSettings(AppSettings(profiles = listOf(profile), activeProfileID = profile.id))
            store.setAPIKey("test-key", profile.id)

            val mock = MockLLMProvider { req, _ ->
                if (req.userPrompt.contains("\"id\"")) {
                    """{"translations":[{"id":"a","translation":"你好"}]}"""
                } else {
                    "你好世界"
                }
            }
            val engine = TranslationEngine(store, providerResolver = { mock })

            val first = engine.translateText("Hello world")
            assertEquals("你好世界", first.translatedText)
            assertFalse(first.fromCache)
            assertEquals(1, mock.calls)
            assertEquals(1, store.history.size)

            val second = engine.translateText("Hello world")
            assertEquals("你好世界", second.translatedText)
            assertTrue(second.fromCache)
            assertEquals(1, mock.calls)

            val streamed = engine.streamTranslateText("Another line", recordKind = TranslationEntryKind.WEB_SELECTION).toList()
            assertEquals("你好世界", streamed.last().accumulated)
            assertEquals(2, store.history.size)

            val batch = engine.translateBatch(listOf(BatchTranslationItem("a", "Hello")))
            assertEquals("你好", batch.first().translation)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun translateBatchWithMetaAutoDetectsLanguageAndRecordsSingleHistory() = runTest {
        val dir = Files.createTempDirectory("lingo_batch_meta_test").toFile()
        try {
            val secrets = InMemorySecretStore()
            val store = SettingsStore(dir, secrets)
            val profile = ProviderPreset.OPENAI.makeProfile()
            store.saveSettings(
                AppSettings(
                    profiles = listOf(profile),
                    activeProfileID = profile.id,
                    autoChineseToEnglish = true,
                    chineseTargetLanguage = TargetLanguage.JA
                )
            )
            store.setAPIKey("test-key", profile.id)

            val mock = MockLLMProvider { req, _ ->
                if (req.userPrompt.contains("Hello")) {
                    """{"translations":[{"id":"b0","translation":"你好"},{"id":"b1","translation":"世界"}]}"""
                } else {
                    """{"translations":[{"id":"b0","translation":"こんにちは"},{"id":"b1","translation":"世界"}]}"""
                }
            }
            val engine = TranslationEngine(store, providerResolver = { mock })

            val enOut = engine.translateBatchWithMeta(
                items = listOf(
                    BatchTranslationItem("b0", "Hello"),
                    BatchTranslationItem("b1", "World")
                ),
                requestedTarget = TargetLanguage.AUTO,
                recordKind = TranslationEntryKind.SCREENSHOT_OCR
            )
            assertEquals(TargetLanguage.ZH_HANS, enOut.effectiveTargetLang)
            assertEquals(listOf("你好", "世界"), enOut.results.map { it.translation })
            assertEquals(1, store.history.size)

            val zhOut = engine.translateBatchWithMeta(
                items = listOf(
                    BatchTranslationItem("b0", "你好"),
                    BatchTranslationItem("b1", "世界")
                ),
                requestedTarget = TargetLanguage.AUTO,
                recordKind = TranslationEntryKind.SCREENSHOT_OCR
            )
            assertEquals(TargetLanguage.JA, zhOut.effectiveTargetLang)
            assertEquals(listOf("こんにちは", "世界"), zhOut.results.map { it.translation })
            assertEquals(2, store.history.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun languageDetectorSkipsAlreadyTargetLanguageBlocks() {
        val detector = LanguageDetector()
        assertTrue(detector.shouldSkipBlockForTarget("设置", TargetLanguage.ZH_HANS))
        assertTrue(detector.shouldSkipBlockForTarget("返回首页", TargetLanguage.ZH_HANS))
        assertTrue(detector.shouldSkipBlockForTarget("微信 5G", TargetLanguage.ZH_HANS))
        assertFalse(detector.shouldSkipBlockForTarget("Hello world", TargetLanguage.ZH_HANS))
        assertFalse(detector.shouldSkipBlockForTarget("こんにちは", TargetLanguage.ZH_HANS))
        assertFalse(detector.shouldSkipBlockForTarget("中文和 English 混合句子", TargetLanguage.ZH_HANS))

        assertTrue(detector.shouldSkipBlockForTarget("Hello world", TargetLanguage.EN))
        assertFalse(detector.shouldSkipBlockForTarget("你好世界", TargetLanguage.EN))
    }

    @Test
    fun semanticVersionAndGitHubUpdateServiceAPKSelection() {
        assertTrue(SemanticVersion.parse("v1.0.6")!! > SemanticVersion.parse("1.0.5")!!)
        assertTrue(SemanticVersion.parse("1.0.0")!! > SemanticVersion.parse("1.0.0-beta.1")!!)

        assertEquals("Levi-Imkil/LingoMac", GitHubUpdateService.normalizedRepository("https://github.com/Levi-Imkil/LingoMac.git"))
        var threwInvalid = false
        try {
            GitHubUpdateService.normalizedRepository("not a valid repo")
        } catch (_: UpdateException.InvalidRepository) {
            threwInvalid = true
        }
        assertTrue(threwInvalid)

        assertTrue(GitHubUpdateService.isTrustedGitHubURL("https://github.com/Levi-Imkil/LingoMac/releases/download/v1.0.0/Lingo-arm64.apk"))
        assertFalse(GitHubUpdateService.isTrustedGitHubURL("http://github.com/Levi-Imkil/LingoMac"))
        assertFalse(GitHubUpdateService.isTrustedGitHubURL("https://evil.example.com/Lingo.apk"))

        val releaseJSON = """
            {
              "tag_name": "v2.0.0",
              "name": "Lingo v2.0.0",
              "html_url": "https://github.com/Levi-Imkil/LingoMac/releases/tag/v2.0.0",
              "body": "Notes",
              "assets": [
                {"name": "LingoMac-2.0.0.dmg", "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/v2.0.0/LingoMac-2.0.0.dmg", "size": 100},
                {"name": "Lingo-debug.apk", "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/v2.0.0/Lingo-debug.apk", "size": 200},
                {"name": "Lingo-arm64-v2.0.0.apk", "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/v2.0.0/Lingo-arm64-v2.0.0.apk", "size": 300}
              ]
            }
        """.trimIndent()

        val info = GitHubUpdateService.parseReleaseJSON(releaseJSON, "Levi-Imkil/LingoMac")
        assertNotNull(info)
        assertEquals(UpdateSource.RELEASE, info!!.source)
        assertEquals("Lingo-arm64-v2.0.0.apk", info.apkAsset?.name)

        assertTrue(GitHubUpdateService.shouldAutoCheck(true, UpdateCheckInterval.DAILY, null, 1000L))
        assertFalse(GitHubUpdateService.shouldAutoCheck(true, UpdateCheckInterval.DAILY, 1000L, 10_000L))
        assertTrue(GitHubUpdateService.shouldAutoCheck(true, UpdateCheckInterval.DAILY, 0L, 86_400_000L))
        assertFalse(GitHubUpdateService.shouldAutoCheck(true, UpdateCheckInterval.MANUAL_ONLY, null, 999_999L))
    }

    @Test
    fun androidUpdaterPicksIndependentAndroidTagReleaseOverMacRelease() {
        assertEquals(SemanticVersion(1, 0, 9), SemanticVersion.parseAndroidTag("android-v1.0.9"))
        assertEquals(SemanticVersion(1, 0, 10), SemanticVersion.parseAndroidTag("android-1.0.10"))

        val releasesJSON = """
            [
              {
                "tag_name": "v2.0.0",
                "name": "LingoMac v2.0.0",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/Levi-Imkil/LingoMac/releases/tag/v2.0.0",
                "assets": [
                  {"name": "LingoMac-2.0.0.dmg", "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/v2.0.0/LingoMac-2.0.0.dmg", "size": 100}
                ]
              },
              {
                "tag_name": "android-v1.0.11",
                "name": "LingoAndroid v1.0.11 Draft",
                "draft": true,
                "prerelease": false,
                "html_url": "https://github.com/Levi-Imkil/LingoMac/releases/tag/android-v1.0.11",
                "assets": [
                  {"name": "Lingo-1.0.11-release.apk", "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/android-v1.0.11/Lingo-1.0.11-release.apk", "size": 200}
                ]
              },
              {
                "tag_name": "android-v1.0.12-beta.1",
                "name": "LingoAndroid v1.0.12 Beta",
                "draft": false,
                "prerelease": true,
                "html_url": "https://github.com/Levi-Imkil/LingoMac/releases/tag/android-v1.0.12-beta.1",
                "assets": [
                  {"name": "Lingo-1.0.12-beta.1.apk", "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/android-v1.0.12-beta.1/Lingo-1.0.12-beta.1.apk", "size": 200}
                ]
              },
              {
                "tag_name": "android-v1.0.10",
                "name": "LingoAndroid v1.0.10",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/Levi-Imkil/LingoMac/releases/tag/android-v1.0.10",
                "body": "Android release notes",
                "assets": [
                  {"name": "Lingo-1.0.10-release.apk", "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/android-v1.0.10/Lingo-1.0.10-release.apk", "size": 300}
                ]
              },
              {
                "tag_name": "android-v1.0.9",
                "name": "LingoAndroid v1.0.9",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/Levi-Imkil/LingoMac/releases/tag/android-v1.0.9",
                "assets": [
                  {"name": "Lingo-1.0.9-release.apk", "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/android-v1.0.9/Lingo-1.0.9-release.apk", "size": 290}
                ]
              }
            ]
        """.trimIndent()

        val selected = GitHubUpdateService.parseLatestAndroidReleaseJSON(releasesJSON, "Levi-Imkil/LingoMac")
        assertNotNull(selected)
        assertEquals("android-v1.0.10", selected!!.tagName)
        assertEquals(SemanticVersion(1, 0, 10), selected.version)
        assertEquals("Lingo-1.0.10-release.apk", selected.apkAsset?.name)
        assertEquals(UpdateSource.RELEASE, selected.source)

        val tagsJSON = """
            [
              {"name": "v2.0.0"},
              {"name": "android-v1.0.9"},
              {"name": "android-v1.0.10"}
            ]
        """.trimIndent()
        val selectedTag = GitHubUpdateService.parseHighestAndroidTagJSON(tagsJSON, "Levi-Imkil/LingoMac")
        assertNotNull(selectedTag)
        assertEquals("android-v1.0.10", selectedTag!!.tagName)
        assertEquals(SemanticVersion(1, 0, 10), selectedTag.version)
        assertEquals(UpdateSource.TAG, selectedTag.source)
    }

    @Test
    fun settingsStoreRoundTripAndCorruptBackup() {
        val dir = Files.createTempDirectory("lingo_settings_test").toFile()
        try {
            val secrets = InMemorySecretStore()
            val store1 = SettingsStore(dir, secrets)
            val custom = ProviderPreset.VOLCENGINE_ARK.makeProfile().copy(name = "Custom Ark")
            store1.updateSettings {
                it.copy(
                    profiles = it.profiles + custom,
                    activeProfileID = custom.id,
                    translationStyle = TranslationStyle.TECHNICAL,
                    lastUpdateCheckAtEpochMs = 1_760_000_000_000L
                )
            }

            val store2 = SettingsStore(dir, secrets)
            assertEquals(custom.id, store2.settings.activeProfileID)
            assertEquals(TranslationStyle.TECHNICAL, store2.settings.translationStyle)
            assertEquals(1_760_000_000_000L, store2.settings.lastUpdateCheckAtEpochMs)
            assertTrue(store2.settings.profiles.any { it.id == custom.id && it.name == "Custom Ark" })

            // Corrupt settings.json must trigger timestamped backup before reset
            val settingsFile = dir.resolve("settings.json")
            settingsFile.writeText("{corrupted json")
            SettingsStore(dir, secrets)
            val files = dir.list().orEmpty()
            assertTrue(files.any { it.startsWith("settings.backup-") && it.endsWith(".json") })
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun historyItem(index: Int) = TranslationHistoryItem(
        id = "item-$index",
        kind = TranslationEntryKind.TEXT,
        sourceText = "Hello $index",
        translatedText = "你好 $index",
        targetLang = TargetLanguage.ZH_HANS,
        modelName = "test"
    )

    @Test
    fun settingsAndHistoryFlowsReflectEachChangeImmediately() {
        val dir = Files.createTempDirectory("lingo_store_flows").toFile()
        try {
            val store = SettingsStore(dir)
            val settings = store.settingsFlow
            val history = store.historyFlow
            assertEquals(store.settings, settings.value)
            assertTrue(history.value.isEmpty())

            store.updateSettings { it.copy(maxHistoryCount = 42) }
            assertEquals(42, settings.value.maxHistoryCount)
            assertEquals(store.settings, settings.value)
            store.saveSettings(store.settings.copy(maxHistoryCount = 1))
            assertEquals(10, settings.value.maxHistoryCount)
            assertEquals(store.settings, settings.value)

            val first = historyItem(1)
            val second = historyItem(2)
            store.appendHistory(first)
            val firstSnapshot = history.value
            assertEquals(listOf(first), firstSnapshot)
            store.appendHistory(second)
            assertEquals(listOf(second, first), history.value)
            assertEquals(listOf(first), firstSnapshot)

            val reopened = SettingsStore(dir)
            assertEquals(settings.value, reopened.settingsFlow.value)
            assertEquals(history.value, reopened.historyFlow.value)
            store.clearHistory()
            assertTrue(history.value.isEmpty())
            assertTrue(SettingsStore(dir).history.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun concurrentHistoryAppendsPreserveEveryItemInMemoryAndOnDisk() {
        val dir = Files.createTempDirectory("lingo_concurrent_history").toFile()
        val workers = 4
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val store = SettingsStore(dir)
            val items = List(80, ::historyItem)
            store.updateSettings { it.copy(maxHistoryCount = items.size) }
            val start = CyclicBarrier(workers)
            val tasks = items.chunked(items.size / workers).map { batch ->
                pool.submit {
                    start.await(5, TimeUnit.SECONDS)
                    batch.forEach(store::appendHistory)
                }
            }
            tasks.forEach { it.get(15, TimeUnit.SECONDS) }

            val history = store.history
            assertEquals(items.size, history.size)
            assertEquals(items.toSet(), history.toSet())
            assertEquals(history, store.historyFlow.value)
            assertEquals(history, SettingsStore(dir).history)
        } finally {
            pool.shutdownNow()
            dir.deleteRecursively()
        }
    }

    @Test
    fun livePresetsAndInterpreterPrompt() {
        assertEquals(4, LiveProviderPreset.entries.size)
        val geminiLive = LiveProviderPreset.GEMINI_LIVE_FLASH.makeProfile()
        assertEquals(LiveProtocolType.GEMINI_LIVE, geminiLive.protocolType)
        assertTrue(geminiLive.normalizedWebSocketURL.startsWith("wss://"))

        val qwenLive = LiveProviderPreset.QWEN_OMNI_REALTIME.makeProfile()
        assertEquals(LiveProtocolType.OPENAI_REALTIME, qwenLive.protocolType)

        val prompt = PromptBuilder().liveInterpreterSystemPrompt(
            targetLanguage = TargetLanguage.ZH_HANS,
            interpretMode = com.lingomac.core.live.LiveInterpretMode.AUTO_BIDIRECTIONAL,
            foreignLanguage = TargetLanguage.JA,
            includeVisionGuidance = true
        )
        assertTrue(prompt.contains("Bidirectional mode"))
        assertTrue(prompt.contains("Japanese"))
        assertTrue(prompt.contains("video frames"))

        val listenPrompt = PromptBuilder().liveInterpreterSystemPrompt(
            targetLanguage = TargetLanguage.ZH_HANS,
            interpretMode = com.lingomac.core.live.LiveInterpretMode.LISTEN_FOREIGN_TO_CHINESE,
            foreignLanguage = TargetLanguage.EN
        )
        assertTrue(listenPrompt.contains("earphone output"))

        val speakPrompt = PromptBuilder().liveInterpreterSystemPrompt(
            targetLanguage = TargetLanguage.ZH_HANS,
            interpretMode = com.lingomac.core.live.LiveInterpretMode.SPEAK_CHINESE_TO_FOREIGN,
            foreignLanguage = TargetLanguage.KO
        )
        assertTrue(speakPrompt.contains("on-screen display"))
        assertTrue(speakPrompt.contains("Korean"))
    }

    @Test
    fun batchTranslationRetriesMissingIdsInsteadOfReturningSource() = runTest {
        val dir = Files.createTempDirectory("lingo_batch_retry_test").toFile()
        try {
            val secrets = InMemorySecretStore()
            val store = SettingsStore(dir, secrets)
            val profile = ProviderPreset.OPENAI.makeProfile()
            store.saveSettings(AppSettings(profiles = listOf(profile), activeProfileID = profile.id))
            store.setAPIKey("test-key", profile.id)

            val mock = MockLLMProvider { req, _ ->
                if (req.userPrompt.contains("\"b1\"") && req.userPrompt.contains("\"b2\"")) {
                    // Intentionally omit b2 on first batch call
                    """{"translations":[{"id":"b1","translation":"你好"}]}"""
                } else if (req.userPrompt.contains("\"b2\"")) {
                    """{"translations":[{"id":"b2","translation":"世界"}]}"""
                } else {
                    "世界"
                }
            }
            val engine = TranslationEngine(store, providerResolver = { mock })
            val out = engine.translateBatchWithMeta(
                items = listOf(
                    BatchTranslationItem("b1", "Hello"),
                    BatchTranslationItem("b2", "World")
                ),
                requestedTarget = TargetLanguage.AUTO,
                isImageOcr = true
            )
            assertEquals(listOf("你好", "世界"), out.results.map { it.translation })
            assertTrue(mock.calls >= 2)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun visionRefineResponseParsesRefinedItemsAndValidExtras() {
        val raw = """
            ```json
            {
              "items": [
                {"id": "b0", "source": "Settings", "translation": "设置"}
              ],
              "extra": [
                {"source": "Sign In", "translation": "登录", "box_2d": [100, 200, 180, 420]},
                {"source": "Invalid", "translation": "无效", "box_2d": [300, 200, 200, 400]}
              ]
            }
            ```
        """.trimIndent()
        val parsed = PromptBuilder.parseVisionRefineResponse(raw)
        assertNotNull(parsed)
        val (refined, extras) = parsed!!
        assertEquals(1, refined.size)
        assertEquals("Settings", refined["b0"]?.source)
        assertEquals("设置", refined["b0"]?.translation)
        assertEquals(1, extras.size)
        assertEquals("Sign In", extras[0].source)
        assertEquals("登录", extras[0].translation)
        assertEquals(100, extras[0].ymin)
        assertEquals(420, extras[0].xmax)
    }

    @Test
    fun imageTargetLanguageDoesNotFlipMixedScreenshotToEnglish() {
        val detector = LanguageDetector()
        val mixedBlocks = listOf("中国移动", "微信", "返回", "Breaking News: New SDK Released Today")
        val (_, mixedTarget) = detector.resolveImageTargetLanguage(
            blocks = mixedBlocks,
            requestedTarget = TargetLanguage.AUTO,
            defaultTarget = TargetLanguage.ZH_HANS,
            autoChineseToEnglish = true,
            chineseTargetLanguage = TargetLanguage.EN
        )
        assertEquals(TargetLanguage.ZH_HANS, mixedTarget)

        val pureChineseBlocks = listOf("系统设置", "显示与亮度", "声音与振动")
        val (_, zhTarget) = detector.resolveImageTargetLanguage(
            blocks = pureChineseBlocks,
            requestedTarget = TargetLanguage.AUTO,
            defaultTarget = TargetLanguage.ZH_HANS,
            autoChineseToEnglish = true,
            chineseTargetLanguage = TargetLanguage.EN
        )
        assertEquals(TargetLanguage.EN, zhTarget)
    }

    @Test
    fun ocrLayoutMergesSameLineAndParagraphsWhileFilteringNumbersAndSingleChars() {
        val whiteBg = 0xFFFFFFFF.toInt()
        val lines = listOf(
            // Same line split into 3 fragments with inline price
            OcrLineBox("Save", 20, 40, 80, 70, whiteBg, isDarkBg = false),
            OcrLineBox("$19.99", 92, 40, 170, 70, whiteBg, isDarkBg = false),
            OcrLineBox("today", 182, 40, 250, 70, whiteBg, isDarkBg = false),
            // Multi-line left-aligned paragraph with natural 1.3x spacing & hyphenated break
            OcrLineBox("Please read these impor-", 20, 120, 320, 148, whiteBg, isDarkBg = false),
            OcrLineBox("tant instructions carefully", 20, 168, 330, 196, whiteBg, isDarkBg = false),
            OcrLineBox("before use.", 20, 216, 150, 244, whiteBg, isDarkBg = false),
            // Centered two-line heading
            OcrLineBox("Welcome to", 120, 340, 280, 368, whiteBg, isDarkBg = false),
            OcrLineBox("Quick Start Guide", 90, 386, 310, 414, whiteBg, isDarkBg = false),
            // Standalone numbers, times, prices, counters, versions, single-char noise (must ALL be filtered)
            OcrLineBox("12", 420, 40, 460, 68, whiteBg, isDarkBg = false),
            OcrLineBox("10:25", 420, 100, 490, 128, whiteBg, isDarkBg = false),
            OcrLineBox("50%", 420, 160, 470, 188, whiteBg, isDarkBg = false),
            OcrLineBox("1.2K", 420, 220, 475, 248, whiteBg, isDarkBg = false),
            OcrLineBox("$19.99", 420, 280, 500, 308, whiteBg, isDarkBg = false),
            OcrLineBox("3h", 420, 340, 455, 368, whiteBg, isDarkBg = false),
            OcrLineBox("v1.0.7", 420, 400, 500, 428, whiteBg, isDarkBg = false),
            OcrLineBox("X", 420, 460, 440, 488, whiteBg, isDarkBg = false),
            OcrLineBox("i", 420, 520, 435, 548, whiteBg, isDarkBg = false),
            OcrLineBox("口", 420, 580, 448, 608, whiteBg, isDarkBg = false)
        )

        val result = OcrLayoutProcessor.process(lines = lines, imageHeight = 1000)
        assertEquals(3, result.size)
        assertEquals("Save $19.99 today", result[0].text)
        assertEquals("Please read these important instructions carefully before use.", result[1].text)
        assertEquals("Welcome to Quick Start Guide", result[2].text)
    }

    @Test
    fun ocrLayoutSplitsAcrossVisualBoundariesAndDifferentBackgrounds() {
        val whiteBg = 0xFFFFFFFF.toInt()
        val grayCardBg = 0xFFD1D5DB.toInt()

        val row1 = OcrLineBox("Tonkotsu Ramen", 20, 100, 260, 130, whiteBg, isDarkBg = false)
        val row2 = OcrLineBox("Miso Ramen", 20, 146, 220, 176, whiteBg, isDarkBg = false)
        val colLeft = OcrLineBox("Power Mode", 20, 260, 180, 290, whiteBg, isDarkBg = false)
        val colRight = OcrLineBox("Eco Setting", 210, 260, 370, 290, whiteBg, isDarkBg = false)
        val grayNote = OcrLineBox("Warm notice here", 20, 306, 240, 336, grayCardBg, isDarkBg = false)

        val result = OcrLayoutProcessor.process(
            lines = listOf(row1, row2, colLeft, colRight, grayNote),
            imageHeight = 1000,
            hasVerticalBoundary = { l, r -> l.text == "Power Mode" && r.text == "Eco Setting" },
            hasHorizontalBoundary = { u, d -> u.text == "Tonkotsu Ramen" && d.text == "Miso Ramen" }
        )
        assertEquals(5, result.size)
        assertEquals(
            listOf("Tonkotsu Ramen", "Miso Ramen", "Power Mode", "Eco Setting", "Warm notice here"),
            result.map { it.text }
        )
    }

    @Test
    fun ocrLayoutFusesChineseAndLatinLinesWithoutDuplicatingFragments() {
        val whiteBg = 0xFFFFFFFF.toInt()
        val zhLines = listOf(
            OcrLineBox("系统设置", 20, 40, 160, 72, whiteBg, isDarkBg = false),
            OcrLineBox("口", 20, 100, 200, 130, whiteBg, isDarkBg = false)
        )
        val enLines = listOf(
            OcrLineBox("Settings", 22, 100, 198, 130, whiteBg, isDarkBg = false),
            OcrLineBox("ab", 260, 100, 290, 130, whiteBg, isDarkBg = false),
            OcrLineBox("Bluetooth", 260, 160, 410, 190, whiteBg, isDarkBg = false)
        )

        val fused = OcrLayoutProcessor.fuseChineseAndLatinLines(zhLines, enLines)
        assertEquals(3, fused.size)
        assertEquals(listOf("系统设置", "Settings", "Bluetooth"), fused.map { it.text })
    }

    @Test
    fun explicitForeignSourceLanguageKeepsChineseTargetForKanjiOnlyJapanese() {
        val detector = LanguageDetector()
        val (textDetected, textTarget) = detector.resolveTargetLanguage(
            text = "取扱説明書",
            requestedTarget = TargetLanguage.AUTO,
            defaultTarget = TargetLanguage.ZH_HANS,
            autoChineseToEnglish = true,
            chineseTargetLanguage = TargetLanguage.EN,
            sourceLanguageHint = TargetLanguage.JA
        )
        assertEquals(TargetLanguage.JA, textDetected)
        assertEquals(TargetLanguage.ZH_HANS, textTarget)

        val (imgDetected, imgTarget) = detector.resolveImageTargetLanguage(
            blocks = listOf("取扱説明書", "注意事項"),
            requestedTarget = TargetLanguage.AUTO,
            defaultTarget = TargetLanguage.ZH_HANS,
            autoChineseToEnglish = true,
            chineseTargetLanguage = TargetLanguage.EN,
            sourceLanguageHint = TargetLanguage.JA
        )
        assertEquals(TargetLanguage.JA, imgDetected)
        assertEquals(TargetLanguage.ZH_HANS, imgTarget)
    }

    @Test
    fun promptBuilderIncludesExplicitSourceLanguageHint() {
        val builder = PromptBuilder()
        val sysJa = builder.systemPrompt(TargetLanguage.ZH_HANS, TranslationStyle.NATURAL, "", TargetLanguage.JA)
        val visJa = builder.visionSystemPrompt(TargetLanguage.ZH_HANS, TranslationStyle.NATURAL, "", TargetLanguage.JA)
        val ocrJa = builder.ocrBatchSystemPrompt(TargetLanguage.ZH_HANS, TranslationStyle.NATURAL, TargetLanguage.JA)
        assertTrue(sysJa.contains("Source language: Japanese"))
        assertTrue(visJa.contains("Source language: Japanese"))
        assertTrue(ocrJa.contains("Source language: Japanese"))

        val sysAuto = builder.systemPrompt(TargetLanguage.ZH_HANS, TranslationStyle.NATURAL, "", TargetLanguage.AUTO)
        val sysNull = builder.systemPrompt(TargetLanguage.ZH_HANS, TranslationStyle.NATURAL, "", null)
        assertFalse(sysAuto.contains("Source language:"))
        assertFalse(sysNull.contains("Source language:"))
    }

    @Test
    fun captureHandoffStoreRejectsTraversalReplayAndBadExtensions() {
        val root = Files.createTempDirectory("lingo_capture_sec_test").toFile()
        try {
            CaptureHandoffStore.clear()
            val capturesDir = root.resolve("captures").apply { mkdirs() }
            val evilSiblingDir = root.resolve("captures_evil").apply { mkdirs() }

            val validPng = capturesDir.resolve("capture_1.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val traversal = capturesDir.resolve("../settings.json").apply { writeText("{}") }
            val siblingFile = evilSiblingDir.resolve("a.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val badExt = capturesDir.resolve("secret.xml").apply { writeText("<x/>") }

            assertTrue(CaptureHandoffStore.isInsideDirectory(capturesDir, validPng))
            assertFalse(CaptureHandoffStore.isInsideDirectory(capturesDir, traversal))
            assertFalse(CaptureHandoffStore.isInsideDirectory(capturesDir, siblingFile))
            assertFalse(CaptureHandoffStore.isAllowedImageExtension(badExt.name))
            assertTrue(CaptureHandoffStore.isAllowedImageExtension(validPng.name))
            assertTrue(CaptureHandoffStore.isAllowedImageExtension("latest.jpg"))

            assertNull(CaptureHandoffStore.consume(capturesDir, "forged-token"))

            val token = CaptureHandoffStore.register(capturesDir, validPng)
            val consumed = CaptureHandoffStore.consume(capturesDir, token)
            assertNotNull(consumed)
            assertEquals(validPng.canonicalFile, consumed)
            // Replay must be rejected
            assertNull(CaptureHandoffStore.consume(capturesDir, token))

            var threwTraversal = false
            try {
                CaptureHandoffStore.register(capturesDir, traversal)
            } catch (_: IllegalArgumentException) {
                threwTraversal = true
            }
            assertTrue(threwTraversal)

            var threwExt = false
            try {
                CaptureHandoffStore.register(capturesDir, badExt)
            } catch (_: IllegalArgumentException) {
                threwExt = true
            }
            assertTrue(threwExt)
        } finally {
            CaptureHandoffStore.clear()
            root.deleteRecursively()
        }
    }
}
