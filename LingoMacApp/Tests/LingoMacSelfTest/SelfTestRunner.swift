import AppKit
import CoreGraphics
import Foundation
import LingoMacCore

struct AssertionFailure: Error, CustomStringConvertible {
    let description: String
}

func assertEqual<T: Equatable>(_ actual: T, _ expected: T, _ msg: String = "", line: Int = #line) throws {
    guard actual == expected else {
        throw AssertionFailure(description: "Line \(line): expected \(expected), got \(actual). \(msg)")
    }
}

func assertTrue(_ cond: Bool, _ msg: String = "", line: Int = #line) throws {
    guard cond else {
        throw AssertionFailure(description: "Line \(line): condition failed. \(msg)")
    }
}

func unwrap<T>(_ value: T?, _ msg: String = "", line: Int = #line) throws -> T {
    guard let value else {
        throw AssertionFailure(description: "Line \(line): unexpected nil. \(msg)")
    }
    return value
}

final class MockLLMProvider: LLMProvider, @unchecked Sendable {
    var translateHandler: (@Sendable (LLMTextRequest, ProviderProfile) -> String)?

    func translateText(_ request: LLMTextRequest, profile: ProviderProfile, apiKey: String) async throws -> String {
        if profile.requiresAPIKey && apiKey.isEmpty {
            throw LLMError.missingAPIKey(profile.name)
        }
        return translateHandler?(request, profile) ?? "模拟译文"
    }

    func streamTranslateText(_ request: LLMTextRequest, profile: ProviderProfile, apiKey: String) -> AsyncThrowingStream<String, Error> {
        AsyncThrowingStream { continuation in
            if profile.requiresAPIKey && apiKey.isEmpty {
                continuation.finish(throwing: LLMError.missingAPIKey(profile.name))
                return
            }
            let out = translateHandler?(request, profile) ?? "模拟流式译文"
            continuation.yield(out)
            continuation.finish()
        }
    }

    func streamTranslateImage(_ request: LLMVisionRequest, profile: ProviderProfile, apiKey: String) -> AsyncThrowingStream<String, Error> {
        AsyncThrowingStream { continuation in
            continuation.yield("截图")
            continuation.yield("译文")
            continuation.finish()
        }
    }

    func testConnection(profile: ProviderProfile, apiKey: String) async throws -> String {
        "你好"
    }
}

@main
struct LingoMacSelfTestRunner {
    static func main() async {
        let tests: [(String, @Sendable () async throws -> Void)] = [
            ("SSE parser handles events and comments", testSSEParser),
            ("SSEByteParser parses multi-event Volcengine reasoning+content stream", testSSEByteParserStream),
            ("OpenAI payload and delta parsing", testOpenAIPayloadAndDelta),
            ("Tailscale and Ollama URL normalization & proxy bypass", testTailscaleAndOllamaRouting),
            ("Thinking toggle per-vendor payloads & legacy settings decode", testThinkingToggleAndBackwardCompat),
            ("Optimized Apple Vision OCR direct CGImage recognition & speed", testOptimizedVisionOCR),
            ("Anthropic and Gemini payloads and parsing", testAnthropicAndGemini),
            ("Default target language resolves to Simplified Chinese", testDefaultTargetLanguage),
            ("PromptBuilder strips code fences from batch JSON", testBatchParsing),
            ("TranslationEngine cache and BridgeRouter security & batch", testEngineAndBridge),
            ("SemanticVersion comparison and GitHub update service", testGitHubUpdateService),
            ("SettingsStore ISO-8601 persistence round-trip and backup safety", testSettingsStoreRoundTripAndBackup),
            ("UpdateInstaller target resolution, verification and rollback", testUpdateInstaller),
            ("LaunchAtLoginService bundle guard, state transitions, and error handling", testLaunchAtLoginService)
        ]

        var passed = 0
        var failed = 0

        for (name, body) in tests {
            do {
                try await body()
                print("✔ \(name)")
                passed += 1
            } catch {
                print("✗ \(name): \(error)")
                failed += 1
            }
        }

        print("\nSummary: \(passed) passed, \(failed) failed")
        if failed > 0 {
            exit(1)
        }
    }

    static func testSSEParser() throws {
        var parser = SSEParser()
        try assertTrue(parser.feedLine(": keepalive") == nil)
        try assertTrue(parser.feedLine("event: content_block_delta") == nil)
        try assertTrue(parser.feedLine("data: {\"type\":\"content_block_delta\",\"delta\":{\"text\":\"你好\"}}") == nil)
        let evt = try unwrap(parser.feedLine(""))
        try assertEqual(evt.event, "content_block_delta")
        try assertEqual(evt.data, "{\"type\":\"content_block_delta\",\"delta\":{\"text\":\"你好\"}}")
    }

    static func testSSEByteParserStream() throws {
        let rawSSE = """
        data: {"choices":[{"delta":{"content":"","reasoning_content":"Thinking..."}}]}

        data: {"choices":[{"delta":{"content":"你好","reasoning_content":""}}]}

        data: {"choices":[{"delta":{"content":"世界","reasoning_content":""}}]}

        data: [DONE]

        """
        var byteParser = SSEByteParser()
        var collected = ""
        for byte in rawSSE.utf8 {
            if let event = byteParser.feed(byte) {
                if event.data == "[DONE]" { break }
                for delta in OpenAIProvider.parseStreamDeltas(from: event.data) {
                    collected += delta
                }
            }
        }
        try assertEqual(collected, "你好世界")
    }

    static func testOpenAIPayloadAndDelta() throws {
        let profile = ProviderPreset.openAI.makeProfile()
        let url = try OpenAIProvider.chatCompletionsURL(for: profile)
        try assertEqual(url.absoluteString, "https://api.openai.com/v1/chat/completions")

        let textPayload = try OpenAIProvider.buildTextPayload(
            request: LLMTextRequest(systemPrompt: "sys", userPrompt: "hello"),
            profile: profile,
            stream: true
        )
        let textJSON = try unwrap(try JSONSerialization.jsonObject(with: textPayload) as? [String: Any])
        try assertEqual(textJSON["model"] as? String, "gpt-4o-mini")
        try assertEqual(textJSON["stream"] as? Bool, true)

        let visionPayload = try OpenAIProvider.buildVisionPayload(
            request: LLMVisionRequest(systemPrompt: "sys", userPrompt: "translate", imageData: Data([0xFF, 0xD8])),
            profile: profile,
            stream: true
        )
        let visionStr = String(data: visionPayload, encoding: .utf8) ?? ""
        try assertTrue(visionStr.contains("data:image/jpeg;base64,/9g="))

        let delta = OpenAIProvider.parseStreamDelta(
            from: "{\"choices\":[{\"delta\":{\"content\":\"世界\"}}]}"
        )
        try assertEqual(delta, "世界")
        try assertTrue(OpenAIProvider.parseStreamDelta(from: "[DONE]") == nil)
    }

    static func testTailscaleAndOllamaRouting() throws {
        // 1. Bare Tailscale IP:port without scheme or /v1
        let p1 = ProviderProfile(
            name: "Ollama TS",
            providerType: .openAICompatible,
            baseURL: "100.88.12.34:11434",
            model: "qwen2.5:7b",
            requiresAPIKey: false
        )
        let u1 = try OpenAIProvider.chatCompletionsURL(for: p1)
        try assertEqual(u1.absoluteString, "http://100.88.12.34:11434/v1/chat/completions")
        try assertTrue(NetworkRoutingHelper.shouldBypassProxy(for: u1))

        // 2. MagicDNS *.ts.net with http:// and no /v1
        let p2 = ProviderProfile(
            name: "Ollama MagicDNS",
            providerType: .openAICompatible,
            baseURL: "http://gpu-server.tail1234.ts.net:11434",
            model: "qwen2.5:7b",
            requiresAPIKey: false
        )
        let u2 = try OpenAIProvider.chatCompletionsURL(for: p2)
        try assertEqual(u2.absoluteString, "http://gpu-server.tail1234.ts.net:11434/v1/chat/completions")
        try assertTrue(NetworkRoutingHelper.shouldBypassProxy(for: u2))

        // 3. Public cloud API should NOT bypass system proxy
        let p3 = ProviderPreset.openAI.makeProfile()
        let u3 = try OpenAIProvider.chatCompletionsURL(for: p3)
        try assertTrue(!NetworkRoutingHelper.shouldBypassProxy(for: u3))

        // 4. Volcengine Ark custom path preserved
        let p4 = ProviderProfile(
            name: "Volc",
            providerType: .openAICompatible,
            baseURL: "https://ark.cn-beijing.volces.com/api/plan/v3",
            model: "deepseek-v4.1-flash-economy"
        )
        let u4 = try OpenAIProvider.chatCompletionsURL(for: p4)
        try assertEqual(u4.absoluteString, "https://ark.cn-beijing.volces.com/api/plan/v3/chat/completions")
        try assertTrue(!NetworkRoutingHelper.shouldBypassProxy(for: u4))
    }

    static func testThinkingToggleAndBackwardCompat() throws {
        // 1. Volcengine Ark thinking disabled vs enabled
        var volc = ProviderPreset.volcengineArk.makeProfile()
        volc.enableThinking = false
        let volcOffData = try OpenAIProvider.buildTextPayload(
            request: LLMTextRequest(systemPrompt: "sys", userPrompt: "hi"),
            profile: volc,
            stream: true
        )
        let volcOff = try unwrap(try JSONSerialization.jsonObject(with: volcOffData) as? [String: Any])
        let thinkingOff = try unwrap(volcOff["thinking"] as? [String: String])
        try assertEqual(thinkingOff["type"], "disabled")

        volc.enableThinking = true
        let volcOnData = try OpenAIProvider.buildTextPayload(
            request: LLMTextRequest(systemPrompt: "sys", userPrompt: "hi"),
            profile: volc,
            stream: true
        )
        let volcOn = try unwrap(try JSONSerialization.jsonObject(with: volcOnData) as? [String: Any])
        let thinkingOn = try unwrap(volcOn["thinking"] as? [String: String])
        try assertEqual(thinkingOn["type"], "enabled")

        // 2. Tailscale Ollama thinking disabled (RFC 6598 documentation example IP)
        let ollamaTS = ProviderProfile(
            name: "Ollama TS",
            providerType: .openAICompatible,
            baseURL: "http://100.64.0.42:11434/v1",
            model: "qwen3.5:9b",
            requiresAPIKey: false,
            enableThinking: false
        )
        let ollamaData = try OpenAIProvider.buildTextPayload(
            request: LLMTextRequest(systemPrompt: "sys", userPrompt: "hi"),
            profile: ollamaTS,
            stream: false
        )
        let ollamaJSON = try unwrap(try JSONSerialization.jsonObject(with: ollamaData) as? [String: Any])
        try assertEqual(ollamaJSON["think"] as? Bool, false)

        // 3. Standard OpenAI payload does NOT include non-standard thinking keys
        let openAI = ProviderPreset.openAI.makeProfile()
        let openAIData = try OpenAIProvider.buildTextPayload(
            request: LLMTextRequest(systemPrompt: "sys", userPrompt: "hi"),
            profile: openAI,
            stream: false
        )
        let openAIJSON = try unwrap(try JSONSerialization.jsonObject(with: openAIData) as? [String: Any])
        try assertTrue(openAIJSON["thinking"] == nil && openAIJSON["think"] == nil)

        // 4. Gemini 2.5 thinkingBudget = 0 when disabled
        let gemini = ProviderPreset.gemini.makeProfile()
        let geminiData = try GeminiProvider.buildTextPayload(
            request: LLMTextRequest(systemPrompt: "sys", userPrompt: "hi"),
            profile: gemini
        )
        let geminiJSON = try unwrap(try JSONSerialization.jsonObject(with: geminiData) as? [String: Any])
        let genCfg = try unwrap(geminiJSON["generationConfig"] as? [String: Any])
        let thinkCfg = try unwrap(genCfg["thinkingConfig"] as? [String: Any])
        try assertEqual(thinkCfg["thinkingBudget"] as? Int, 0)

        // 5. Legacy ProviderProfile JSON without enableThinking decodes cleanly
        let legacyJSON = """
        {"id":"11111111-1111-1111-1111-111111111111","name":"Old","providerType":"openai_compatible","baseURL":"https://api.openai.com/v1","model":"gpt-4o-mini"}
        """
        let decoded = try JSONDecoder().decode(ProviderProfile.self, from: Data(legacyJSON.utf8))
        try assertEqual(decoded.enableThinking, false)
        try assertEqual(decoded.supportsVision, true)
    }

    static func testOptimizedVisionOCR() async throws {
        // Render a crisp synthetic English + Chinese image to benchmark real Apple Vision OCR
        let width = 800
        let height = 220
        let image = NSImage(size: NSSize(width: width, height: height))
        image.lockFocus()
        NSColor.white.setFill()
        NSRect(x: 0, y: 0, width: width, height: height).fill()
        let attrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 36, weight: .medium),
            .foregroundColor: NSColor.black
        ]
        NSString(string: "Hello LingoMac Fast OCR").draw(at: NSPoint(x: 40, y: 120), withAttributes: attrs)
        NSString(string: "Apple Vision 极速文字识别测试").draw(at: NSPoint(x: 40, y: 55), withAttributes: attrs)
        image.unlockFocus()

        let cgImage = try unwrap(image.cgImage(forProposedRect: nil, context: nil, hints: nil))
        let ocr = VisionOCRService()
        // First run warms Vision, second run measures steady-state warmed performance
        let cold = try await ocr.recognizeText(from: cgImage, preset: .englishAndChinese, usesLanguageCorrection: false)
        let warm = try await ocr.recognizeText(from: cgImage, preset: .englishAndChinese, usesLanguageCorrection: false)
        print("   [OCR Benchmark] en_zh cold: \(cold.elapsedMs)ms, warmed: \(warm.elapsedMs)ms -> \(warm.text.replacingOccurrences(of: "\n", with: " | "))")
        try assertTrue(warm.text.contains("Hello") && warm.text.contains("OCR"))
        try assertTrue(warm.text.contains("极速文字识别"))
    }

    static func testAnthropicAndGemini() throws {
        let claude = ProviderPreset.claude.makeProfile()
        let claudeURL = try AnthropicProvider.messagesURL(for: claude)
        try assertEqual(claudeURL.absoluteString, "https://api.anthropic.com/v1/messages")

        let claudeVision = try AnthropicProvider.buildVisionPayload(
            request: LLMVisionRequest(systemPrompt: "sys", userPrompt: "img", imageData: Data([1, 2, 3])),
            profile: claude,
            stream: true
        )
        let claudeStr = String(data: claudeVision, encoding: .utf8) ?? ""
        try assertTrue(claudeStr.contains("\"type\":\"base64\""))
        try assertEqual(
            AnthropicProvider.parseStreamDelta(from: "{\"type\":\"content_block_delta\",\"delta\":{\"text\":\"测试\"}}"),
            "测试"
        )

        let gemini = ProviderPreset.gemini.makeProfile()
        let geminiURL = try GeminiProvider.endpointURL(for: gemini, stream: true)
        try assertEqual(
            geminiURL.absoluteString,
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse"
        )
        let geminiDelta = GeminiProvider.parseResponseText(
            from: "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"你好世界\"}]}}]}"
        )
        try assertEqual(geminiDelta, "你好世界")
    }

    static func testDefaultTargetLanguage() throws {
        let detector = LanguageDetector()

        let enResolved = detector.resolveTargetLanguage(
            for: "Swift is a powerful programming language.",
            requestedTarget: .auto,
            defaultTarget: .zhHans,
            autoChineseToEnglish: true
        )
        try assertEqual(enResolved.detected, .en)
        try assertEqual(enResolved.effectiveTarget, .zhHans)

        let jaResolved = detector.resolveTargetLanguage(
            for: "こんにちは、今日はいい天気ですね。",
            requestedTarget: .auto,
            defaultTarget: .zhHans,
            autoChineseToEnglish: true
        )
        try assertEqual(jaResolved.detected, .ja)
        try assertEqual(jaResolved.effectiveTarget, .zhHans)

        let zhResolved = detector.resolveTargetLanguage(
            for: "今天天气非常好，适合去散步。",
            requestedTarget: .auto,
            defaultTarget: .zhHans,
            autoChineseToEnglish: true
        )
        try assertEqual(zhResolved.effectiveTarget, .en)
    }

    static func testBatchParsing() throws {
        let items = [
            BatchTranslationItem(id: "1", text: "Hello"),
            BatchTranslationItem(id: "2", text: "World")
        ]
        let raw = """
        ```json
        {"translations": [{"id": "1", "translation": "你好"}, {"id": "2", "translation": "世界"}]}
        ```
        """
        let parsed = try unwrap(PromptBuilder.parseBatchResponse(raw: raw, expectedItems: items))
        try assertEqual(parsed["1"], "你好")
        try assertEqual(parsed["2"], "世界")
    }

    static func testEngineAndBridge() async throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("lingomac_test_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let secrets = InMemorySecretStore()
        let store = SettingsStore(directory: tempDir, secrets: secrets)
        let profile = try unwrap(store.settings.activeProfile)
        try store.setAPIKey("sk-test-key", for: profile.id)
        store.updateSettings { $0.bridgeToken = "lm_secret_token_123" }

        let mock = MockLLMProvider()
        mock.translateHandler = { req, _ in
            if req.userPrompt.contains("\"id\"") {
                return "{\"translations\":[{\"id\":\"p1\",\"translation\":\"第一段\"},{\"id\":\"p2\",\"translation\":\"第二段\"}]}"
            }
            return "翻译结果：你好"
        }

        let engine = TranslationEngine(
            settingsStore: store,
            providerResolver: { _ in mock }
        )

        let first = try await engine.translateText("Hello world", requestedTarget: .auto)
        try assertEqual(first.translatedText, "翻译结果：你好")
        try assertEqual(first.effectiveTargetLang, .zhHans)
        try assertTrue(!first.fromCache)

        let second = try await engine.translateText("Hello world", requestedTarget: .auto)
        try assertTrue(second.fromCache)

        let router = BridgeRouter(engine: engine)

        let forbidden = await router.handle(
            BridgeHTTPRequest(
                method: "POST",
                path: "/v1/translate",
                headers: [
                    "Host": "127.0.0.1:24680",
                    "Origin": "https://evil.example.com",
                    "Authorization": "Bearer lm_secret_token_123"
                ],
                body: Data("{\"text\":\"hi\"}".utf8)
            )
        )
        try assertEqual(forbidden.statusCode, 403)

        // Rejects DNS-rebinding Host header
        let rebindBlocked = await router.handle(
            BridgeHTTPRequest(
                method: "GET",
                path: "/v1/health",
                headers: [
                    "Host": "attacker.example.com:24680",
                    "Authorization": "Bearer lm_secret_token_123"
                ]
            )
        )
        try assertEqual(rebindBlocked.statusCode, 403)

        let unauthorized = await router.handle(
            BridgeHTTPRequest(
                method: "POST",
                path: "/v1/translate",
                headers: [
                    "Origin": "chrome-extension://abcdefghijklmnop",
                    "Authorization": "Bearer wrong_token"
                ],
                body: Data("{\"text\":\"hi\"}".utf8)
            )
        )
        try assertEqual(unauthorized.statusCode, 401)

        let health = await router.handle(
            BridgeHTTPRequest(
                method: "GET",
                path: "/v1/health",
                headers: ["Authorization": "Bearer lm_secret_token_123"]
            )
        )
        try assertEqual(health.statusCode, 200)
        let healthObj = try unwrap(try JSONSerialization.jsonObject(with: health.body) as? [String: Any])
        try assertEqual(healthObj["authenticated"] as? Bool, true)
        try assertEqual(healthObj["webBatchConcurrency"] as? Int, 3)
        try assertEqual(healthObj["webBatchMaxItems"] as? Int, 4)
        try assertEqual(healthObj["webBatchMaxChars"] as? Int, 900)

        store.updateSettings {
            $0.webBatchConcurrency = 5
            $0.webBatchMaxItems = 2
            $0.webBatchMaxChars = 600
        }
        let configResp = await router.handle(
            BridgeHTTPRequest(
                method: "GET",
                path: "/v1/config",
                headers: ["Authorization": "Bearer lm_secret_token_123"]
            )
        )
        try assertEqual(configResp.statusCode, 200)
        let configObj = try unwrap(try JSONSerialization.jsonObject(with: configResp.body) as? [String: Any])
        try assertEqual(configObj["webBatchConcurrency"] as? Int, 5)
        try assertEqual(configObj["webBatchMaxItems"] as? Int, 2)
        try assertEqual(configObj["webBatchMaxChars"] as? Int, 600)

        let batchReqBody = try JSONSerialization.data(withJSONObject: [
            "targetLang": "zh-Hans",
            "items": [
                ["id": "p1", "text": "First paragraph"],
                ["id": "p2", "text": "Second paragraph"]
            ]
        ])
        let batchResp = await router.handle(
            BridgeHTTPRequest(
                method: "POST",
                path: "/v1/translate/batch",
                headers: [
                    "Origin": "chrome-extension://abcdefghijklmnop",
                    "Authorization": "Bearer lm_secret_token_123"
                ],
                body: batchReqBody
            )
        )
        try assertEqual(batchResp.statusCode, 200)
        let batchJSON = try unwrap(try JSONSerialization.jsonObject(with: batchResp.body) as? [String: Any])
        let translations = try unwrap(batchJSON["translations"] as? [[String: Any]])
        try assertEqual(translations.count, 2)
        try assertEqual(translations[0]["translation"] as? String, "第一段")
        try assertEqual(translations[1]["translation"] as? String, "第二段")
    }

    static func testGitHubUpdateService() throws {
        // 1. SemanticVersion parsing & comparison
        let v101 = try unwrap(SemanticVersion(parsing: "1.0.1"))
        let v102 = try unwrap(SemanticVersion(parsing: "v1.0.2"))
        let v110 = try unwrap(SemanticVersion(parsing: "v1.10.0"))
        let v12 = try unwrap(SemanticVersion(parsing: "1.2"))
        let v102Beta = try unwrap(SemanticVersion(parsing: "v1.0.2-beta.1"))

        try assertTrue(v102 > v101)
        try assertTrue(v110 > v12)
        try assertTrue(v102Beta < v102)
        try assertTrue(v102Beta > v101)
        try assertTrue(SemanticVersion(parsing: "not-a-version") == nil)

        // 2. Repository normalization & trusted URL validation
        try assertEqual(
            try GitHubUpdateService.normalizedRepository("https://github.com/Levi-Imkil/LingoMac.git"),
            "Levi-Imkil/LingoMac"
        )
        try assertEqual(
            try GitHubUpdateService.normalizedRepository("git@github.com:Levi-Imkil/LingoMac.git"),
            "Levi-Imkil/LingoMac"
        )
        try assertTrue(GitHubUpdateService.isTrustedGitHubURL(URL(string: "https://github.com/Levi-Imkil/LingoMac/releases/download/v1.0.2/LingoMac-1.0.2.dmg")!))
        try assertTrue(GitHubUpdateService.isTrustedGitHubURL(URL(string: "https://objects.githubusercontent.com/github-production-release-asset/123")!))
        try assertTrue(!GitHubUpdateService.isTrustedGitHubURL(URL(string: "http://github.com/evil.dmg")!))
        try assertTrue(!GitHubUpdateService.isTrustedGitHubURL(URL(string: "https://evil.example.com/LingoMac.dmg")!))

        // 3. Releases JSON parsing (picks .dmg asset and filters untrusted URLs)
        let releaseJSON = """
        {
          "tag_name": "v1.0.2",
          "name": "LingoMac v1.0.2",
          "body": "- 新增自动检查更新\\n- 修复若干体验问题",
          "html_url": "https://github.com/Levi-Imkil/LingoMac/releases/tag/v1.0.2",
          "published_at": "2026-12-11T12:00:00Z",
          "assets": [
            {
              "name": "checksums.txt",
              "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/v1.0.2/checksums.txt",
              "size": 128
            },
            {
              "name": "LingoMac-1.0.2.dmg",
              "browser_download_url": "https://github.com/Levi-Imkil/LingoMac/releases/download/v1.0.2/LingoMac-1.0.2.dmg",
              "size": 1048576
            }
          ]
        }
        """
        let parsedRelease = try unwrap(
            GitHubUpdateService.parseReleaseJSON(Data(releaseJSON.utf8), repository: "Levi-Imkil/LingoMac")
        )
        try assertEqual(parsedRelease.version, v102)
        try assertEqual(parsedRelease.source, .release)
        try assertEqual(parsedRelease.dmgAsset?.name, "LingoMac-1.0.2.dmg")
        try assertEqual(parsedRelease.dmgAsset?.sizeBytes, 1048576)

        // 4. Tags JSON fallback selects highest valid semver
        let tagsJSON = """
        [
          {"name": "release-notes"},
          {"name": "v1.0.1"},
          {"name": "v1.0.3"},
          {"name": "v1.0.2"}
        ]
        """
        let parsedTag = try unwrap(
            GitHubUpdateService.parseHighestTagJSON(Data(tagsJSON.utf8), repository: "Levi-Imkil/LingoMac")
        )
        try assertEqual(parsedTag.tagName, "v1.0.3")
        try assertEqual(parsedTag.source, .tag)
        try assertTrue(parsedTag.dmgAsset == nil)

        // 5. Auto-check scheduling eligibility
        let now = Date()
        try assertTrue(GitHubUpdateService.shouldAutoCheck(autoEnabled: true, interval: .daily, lastCheckedAt: nil, now: now))
        try assertTrue(!GitHubUpdateService.shouldAutoCheck(autoEnabled: true, interval: .daily, lastCheckedAt: now.addingTimeInterval(-3600), now: now))
        try assertTrue(GitHubUpdateService.shouldAutoCheck(autoEnabled: true, interval: .daily, lastCheckedAt: now.addingTimeInterval(-25 * 3600), now: now))
        try assertTrue(!GitHubUpdateService.shouldAutoCheck(autoEnabled: true, interval: .manualOnly, lastCheckedAt: nil, now: now))
        try assertTrue(!GitHubUpdateService.shouldAutoCheck(autoEnabled: false, interval: .daily, lastCheckedAt: nil, now: now))

        // 6. Legacy AppSettings JSON backward compatibility
        let legacySettings = try JSONDecoder().decode(AppSettings.self, from: Data("{}".utf8))
        try assertEqual(legacySettings.autoCheckUpdates, true)
        try assertEqual(legacySettings.updateCheckInterval, .daily)
        try assertEqual(legacySettings.updateRepository, "Levi-Imkil/LingoMac")

        // 7. Chrome extension download URL & release tag URL helpers
        let extURL = try unwrap(
            GitHubUpdateService.chromeExtensionDownloadURL(repository: "https://github.com/Levi-Imkil/LingoMac.git", version: "v1.0.5")
        )
        try assertEqual(
            extURL.absoluteString,
            "https://github.com/Levi-Imkil/LingoMac/releases/download/v1.0.5/LingoMac-ChromeExtension-1.0.5.zip"
        )
        let tagURL = try unwrap(
            GitHubUpdateService.releaseTagURL(repository: "Levi-Imkil/LingoMac", version: "1.0.5")
        )
        try assertEqual(tagURL.absoluteString, "https://github.com/Levi-Imkil/LingoMac/releases/tag/v1.0.5")
    }

    static func testSettingsStoreRoundTripAndBackup() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("lingomac_settings_rt_\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let secrets = InMemorySecretStore()
        let store1 = SettingsStore(directory: tempDir, secrets: secrets)
        let customProfile = ProviderProfile(
            name: "Custom Ark",
            providerType: .openAICompatible,
            baseURL: "https://ark.cn-beijing.volces.com/api/v3",
            model: "deepseek-v4.1-flash-economy",
            supportsVision: true,
            enableThinking: false
        )
        let checkDate = Date(timeIntervalSince1970: 1_796_990_000)
        store1.updateSettings { s in
            s.profiles.append(customProfile)
            s.activeProfileID = customProfile.id
            s.lastUpdateCheckAt = checkDate
        }

        // Reload with a fresh SettingsStore (must decode ISO-8601 lastUpdateCheckAt without resetting!)
        let store2 = SettingsStore(directory: tempDir, secrets: secrets)
        try assertEqual(store2.settings.activeProfileID, customProfile.id)
        try assertTrue(store2.settings.profiles.contains(where: { $0.id == customProfile.id && $0.name == "Custom Ark" }))
        try assertTrue(store2.settings.lastUpdateCheckAt != nil)

        // Corrupted settings.json should be backed up before reset
        let settingsFile = tempDir.appendingPathComponent("settings.json")
        try Data("{corrupted json".utf8).write(to: settingsFile)
        _ = SettingsStore(directory: tempDir, secrets: secrets)
        let files = try FileManager.default.contentsOfDirectory(atPath: tempDir.path)
        try assertTrue(files.contains(where: { $0.hasPrefix("settings.backup-") && $0.hasSuffix(".json") }))
    }

    static func testUpdateInstaller() throws {
        let appInApplications = URL(fileURLWithPath: "/Applications/LingoMac.app")
        try assertEqual(
            UpdateInstaller.resolveTargetAppURL(currentBundleURL: appInApplications).path,
            "/Applications/LingoMac.app"
        )

        let devBuildApp = URL(fileURLWithPath: "/tmp/build/LingoMac.app")
        try assertEqual(
            UpdateInstaller.resolveTargetAppURL(currentBundleURL: devBuildApp).path,
            "/Applications/LingoMac.app"
        )

        // Rejects non-existent or non-.dmg path
        var threwInvalid = false
        do {
            try UpdateInstaller.launchDMGInstallerAndRelaunch(dmgURL: URL(fileURLWithPath: "/tmp/nonexistent.dmg"))
        } catch is UpdateInstallError {
            threwInvalid = true
        }
        try assertTrue(threwInvalid)

        let script = UpdateInstaller.buildInstallScript()
        try assertTrue(script.contains(#"EXPECTED_BUNDLE_ID="${4:-com.lingomac.app}""#))
        try assertTrue(script.contains(#"STAGE_APP="${TARGET_APP}.staging.$$""#))
        try assertTrue(script.contains(#"BACKUP_APP="${TARGET_APP}.backup.$$""#))
        try assertTrue(script.contains("trap cleanup EXIT"))
        try assertTrue(script.contains("SWAPPED=0"))
        try assertTrue(script.contains(#"[ "$SWAPPED" -ne 1 ]"#))
        try assertTrue(script.contains(#"[ -d "$BACKUP_APP" ] && [ ! -d "$TARGET_APP" ]"#))
        try assertTrue(script.contains(#"/bin/mv "$BACKUP_APP" "$TARGET_APP""#))
        try assertTrue(!script.contains(#"/bin/rm -rf "$TARGET_APP""#))

        // Both signatures must pass before removing quarantine or moving the installed app.
        let steps = [
            #"/usr/libexec/PlistBuddy -c "Print :CFBundleIdentifier" "$SRC_APP/Contents/Info.plist""#,
            #"[ "$BUNDLE_ID" = "$EXPECTED_BUNDLE_ID" ] || exit 1"#,
            #"[ -x "$SRC_APP/Contents/MacOS/LingoMac" ]"#,
            #"/usr/bin/codesign --verify --deep --strict "$SRC_APP""#,
            #"/usr/bin/ditto "$SRC_APP" "$STAGE_APP""#,
            #"/usr/bin/codesign --verify --deep --strict "$STAGE_APP""#,
            #"/usr/bin/xattr -dr com.apple.quarantine "$STAGE_APP""#,
            #"/bin/mv "$TARGET_APP" "$BACKUP_APP""#,
            #"/bin/mv "$STAGE_APP" "$TARGET_APP""#,
            "SWAPPED=1",
            #"/bin/rm -rf "$BACKUP_APP""#,
            #"/usr/bin/open "$TARGET_APP""#
        ]
        var cursor = script.startIndex
        for step in steps {
            let range = try unwrap(script.range(of: step), "Missing installer step: \(step)")
            try assertTrue(range.lowerBound >= cursor, "Out-of-order installer step: \(step)")
            cursor = range.upperBound
        }
        try assertEqual(script.components(separatedBy: "xattr -dr com.apple.quarantine").count, 2)
        try assertTrue(!UpdateInstaller.buildInstallScript(expectedBundleIdentifier: "$(id)").contains("$(id)"))
    }

    static func testLaunchAtLoginService() throws {
        final class MockLaunchAtLoginBackend: LaunchAtLoginBackend, @unchecked Sendable {
            private let lock = NSLock()
            var currentStatus: LaunchAtLoginStatus = .notRegistered
            var registerResultStatus: LaunchAtLoginStatus = .enabled
            var shouldThrowOnRegister = false
            var openedSettingsCount = 0

            func status() -> LaunchAtLoginStatus {
                lock.lock()
                defer { lock.unlock() }
                return currentStatus
            }

            func register() throws {
                lock.lock()
                defer { lock.unlock() }
                if shouldThrowOnRegister {
                    throw NSError(domain: "TestLaunchAtLogin", code: 1, userInfo: [NSLocalizedDescriptionKey: "mock failure"])
                }
                currentStatus = registerResultStatus
            }

            func unregister() throws {
                lock.lock()
                defer { lock.unlock() }
                currentStatus = .notRegistered
            }

            func openSystemSettings() {
                lock.lock()
                defer { lock.unlock() }
                openedSettingsCount += 1
            }
        }

        let backend = MockLaunchAtLoginBackend()

        // Outside .app bundle -> unavailable
        let devService = LaunchAtLoginService(backend: backend, isAppBundleProvider: { false })
        try assertEqual(devService.currentStatus(), .unavailableOutsideAppBundle)
        var threwOutsideBundle = false
        do {
            try devService.setEnabled(true)
        } catch LaunchAtLoginError.unavailableOutsideAppBundle {
            threwOutsideBundle = true
        }
        try assertTrue(threwOutsideBundle)

        // Inside .app bundle -> enable, requiresApproval, disable, error propagation
        let appService = LaunchAtLoginService(backend: backend, isAppBundleProvider: { true })
        try assertEqual(appService.currentStatus(), .notRegistered)
        try assertTrue(!appService.currentStatus().isEffectivelyEnabled)

        let enabledStatus = try appService.setEnabled(true)
        try assertEqual(enabledStatus, .enabled)
        try assertTrue(enabledStatus.isEffectivelyEnabled)

        backend.registerResultStatus = .requiresApproval
        let approvalStatus = try appService.setEnabled(true)
        try assertEqual(approvalStatus, .requiresApproval)
        try assertTrue(approvalStatus.isEffectivelyEnabled)

        let disabledStatus = try appService.setEnabled(false)
        try assertEqual(disabledStatus, .notRegistered)
        try assertTrue(!disabledStatus.isEffectivelyEnabled)

        backend.shouldThrowOnRegister = true
        var threwOpFailed = false
        do {
            try appService.setEnabled(true)
        } catch LaunchAtLoginError.operationFailed {
            threwOpFailed = true
        }
        try assertTrue(threwOpFailed)

        appService.openLoginItemsSettings()
        try assertEqual(backend.openedSettingsCount, 1)
    }
}
