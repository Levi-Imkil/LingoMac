import Foundation

public struct OpenAIProvider: LLMProvider, Sendable {
    private let session: URLSession

    public init(session: URLSession = .shared) {
        self.session = session
    }

    public static func chatCompletionsURL(for profile: ProviderProfile) throws -> URL {
        var base = profile.normalizedBaseURL
        guard !base.isEmpty else {
            throw LLMError.invalidURL(base)
        }

        // Auto-prepend scheme when user enters bare host/IP (e.g. "100.88.1.2:11434" or "my-pc.ts.net:11434/v1")
        if !base.contains("://") {
            let candidateHTTP = URL(string: "http://\(base)")
            if let candidateHTTP, NetworkRoutingHelper.shouldBypassProxy(for: candidateHTTP) || base.contains(":") {
                base = "http://\(base)"
            } else {
                base = "https://\(base)"
            }
        }

        guard let parsedBase = URL(string: base), parsedBase.scheme != nil, parsedBase.host != nil else {
            throw LLMError.invalidURL(base)
        }

        let full: String
        if base.hasSuffix("/chat/completions") {
            full = base
        } else if parsedBase.path.isEmpty || parsedBase.path == "/" {
            // Root host without path (e.g. Ollama http://100.x.y.z:11434) -> default to /v1/chat/completions
            full = "\(base)/v1/chat/completions"
        } else {
            full = "\(base)/chat/completions"
        }

        guard let url = URL(string: full), url.scheme != nil, url.host != nil else {
            throw LLMError.invalidURL(full)
        }
        return url
    }

    public static func applyThinkingConfig(to body: inout [String: Any], profile: ProviderProfile) {
        let baseLower = profile.normalizedBaseURL.lowercased()
        let nameLower = profile.name.lowercased()

        if baseLower.contains("volces.com") || baseLower.contains("volcengine") {
            body["thinking"] = ["type": profile.enableThinking ? "enabled" : "disabled"]
            return
        }

        if baseLower.contains("dashscope.aliyuncs.com") || baseLower.contains("siliconflow.cn") {
            body["enable_thinking"] = profile.enableThinking
            return
        }

        let isLocalOrOllama: Bool = {
            if baseLower.contains(":11434") || nameLower.contains("ollama") {
                return true
            }
            if let url = URL(string: baseLower.contains("://") ? baseLower : "http://\(baseLower)"),
               NetworkRoutingHelper.shouldBypassProxy(for: url) {
                return true
            }
            return false
        }()

        if isLocalOrOllama {
            body["think"] = profile.enableThinking
        }
    }

    public static func buildTextPayload(
        request: LLMTextRequest,
        profile: ProviderProfile,
        stream: Bool
    ) throws -> Data {
        var body: [String: Any] = [
            "model": profile.model,
            "temperature": request.temperature,
            "stream": stream,
            "messages": [
                ["role": "system", "content": request.systemPrompt],
                ["role": "user", "content": request.userPrompt]
            ]
        ]
        applyThinkingConfig(to: &body, profile: profile)
        return try JSONSerialization.data(withJSONObject: body, options: [.withoutEscapingSlashes])
    }

    public static func buildVisionPayload(
        request: LLMVisionRequest,
        profile: ProviderProfile,
        stream: Bool
    ) throws -> Data {
        let base64 = request.imageData.base64EncodedString()
        let dataURI = "data:\(request.mimeType);base64,\(base64)"
        var body: [String: Any] = [
            "model": profile.model,
            "temperature": request.temperature,
            "stream": stream,
            "messages": [
                ["role": "system", "content": request.systemPrompt],
                [
                    "role": "user",
                    "content": [
                        ["type": "text", "text": request.userPrompt],
                        ["type": "image_url", "image_url": ["url": dataURI]]
                    ]
                ]
            ]
        ]
        applyThinkingConfig(to: &body, profile: profile)
        return try JSONSerialization.data(withJSONObject: body, options: [.withoutEscapingSlashes])
    }

    public static func parseStreamDeltas(from eventData: String) -> [String] {
        if eventData == "[DONE]" { return [] }
        if let single = parseStreamDelta(from: eventData) {
            return single.isEmpty ? [] : [single]
        }
        // Fallback when multiple JSON data lines were delivered without blank-line separators
        var results: [String] = []
        for rawLine in eventData.components(separatedBy: "\n") {
            let trimmed = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty || trimmed == "[DONE]" { continue }
            if let delta = parseStreamDelta(from: trimmed), !delta.isEmpty {
                results.append(delta)
            }
        }
        return results
    }

    public static func parseStreamDelta(from eventData: String) -> String? {
        if eventData == "[DONE]" { return nil }
        guard let data = eventData.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let choices = json["choices"] as? [[String: Any]],
              let first = choices.first else {
            return nil
        }
        if let delta = first["delta"] as? [String: Any], let content = delta["content"] as? String {
            return content
        }
        if let message = first["message"] as? [String: Any], let content = message["content"] as? String {
            return content
        }
        return nil
    }

    private func makeURLRequest(url: URL, body: Data, apiKey: String) -> URLRequest {
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 90
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        if !apiKey.isEmpty {
            req.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
        }
        req.httpBody = body
        return req
    }

    public func translateText(
        _ request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ) async throws -> String {
        if profile.requiresAPIKey && apiKey.isEmpty {
            throw LLMError.missingAPIKey(profile.name)
        }
        let url = try Self.chatCompletionsURL(for: profile)
        let payload = try Self.buildTextPayload(request: request, profile: profile, stream: false)
        let urlRequest = makeURLRequest(url: url, body: payload, apiKey: apiKey)
        let activeSession = NetworkRoutingHelper.session(for: url, defaultSession: session)

        let (data, response): (Data, URLResponse)
        do {
            (data, response) = try await activeSession.data(for: urlRequest)
        } catch is CancellationError {
            throw LLMError.cancelled
        } catch {
            throw LLMError.networkError(error.localizedDescription)
        }

        guard let http = response as? HTTPURLResponse else {
            throw LLMError.networkError("无效的 HTTP 响应")
        }
        guard (200...299).contains(http.statusCode) else {
            throw LLMError.httpError(statusCode: http.statusCode, message: extractAPIErrorMessage(from: data))
        }

        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let choices = json["choices"] as? [[String: Any]],
              let message = choices.first?["message"] as? [String: Any],
              let content = message["content"] as? String else {
            throw LLMError.decodingError("缺少 choices[0].message.content")
        }

        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw LLMError.emptyResponse }
        return trimmed
    }

    public func streamTranslateText(
        _ request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ) -> AsyncThrowingStream<String, Error> {
        stream(profile: profile, apiKey: apiKey) {
            try Self.buildTextPayload(request: request, profile: profile, stream: true)
        }
    }

    public func streamTranslateImage(
        _ request: LLMVisionRequest,
        profile: ProviderProfile,
        apiKey: String
    ) -> AsyncThrowingStream<String, Error> {
        stream(profile: profile, apiKey: apiKey) {
            try Self.buildVisionPayload(request: request, profile: profile, stream: true)
        }
    }

    public func testConnection(profile: ProviderProfile, apiKey: String) async throws -> String {
        let req = LLMTextRequest(
            systemPrompt: "You are a translation assistant.",
            userPrompt: "Translate 'Hello' into Simplified Chinese. Reply with only the translation.",
            temperature: 0.0
        )
        return try await translateText(req, profile: profile, apiKey: apiKey)
    }

    private func stream(
        profile: ProviderProfile,
        apiKey: String,
        buildBody: @escaping @Sendable () throws -> Data
    ) -> AsyncThrowingStream<String, Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    if profile.requiresAPIKey && apiKey.isEmpty {
                        throw LLMError.missingAPIKey(profile.name)
                    }
                    let url = try Self.chatCompletionsURL(for: profile)
                    let payload = try buildBody()
                    let urlRequest = makeURLRequest(url: url, body: payload, apiKey: apiKey)
                    let activeSession = NetworkRoutingHelper.session(for: url, defaultSession: session)

                    let (bytes, response) = try await activeSession.bytes(for: urlRequest)
                    guard let http = response as? HTTPURLResponse else {
                        throw LLMError.networkError("无效的 HTTP 响应")
                    }

                    if !(200...299).contains(http.statusCode) {
                        var errData = Data()
                        for try await byte in bytes {
                            errData.append(byte)
                            if errData.count > 16_384 { break }
                        }
                        throw LLMError.httpError(
                            statusCode: http.statusCode,
                            message: extractAPIErrorMessage(from: errData)
                        )
                    }

                    let contentType = (http.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
                    if contentType.contains("application/json") && !contentType.contains("text/event-stream") {
                        var fullData = Data()
                        for try await byte in bytes {
                            try Task.checkCancellation()
                            fullData.append(byte)
                        }
                        if let raw = String(data: fullData, encoding: .utf8),
                           let text = Self.parseStreamDelta(from: raw),
                           !text.isEmpty {
                            continuation.yield(text)
                            continuation.finish()
                            return
                        }
                        throw LLMError.emptyResponse
                    }

                    var parser = SSEByteParser()
                    var emittedAny = false

                    for try await byte in bytes {
                        try Task.checkCancellation()
                        if let event = parser.feed(byte) {
                            if event.data == "[DONE]" { break }
                            for delta in Self.parseStreamDeltas(from: event.data) {
                                emittedAny = true
                                continuation.yield(delta)
                            }
                        }
                    }

                    for trailing in parser.finish() {
                        if trailing.data == "[DONE]" { break }
                        for delta in Self.parseStreamDeltas(from: trailing.data) {
                            emittedAny = true
                            continuation.yield(delta)
                        }
                    }

                    if !emittedAny {
                        throw LLMError.emptyResponse
                    }
                    continuation.finish()
                } catch is CancellationError {
                    continuation.finish(throwing: LLMError.cancelled)
                } catch let err as LLMError {
                    continuation.finish(throwing: err)
                } catch {
                    continuation.finish(throwing: LLMError.networkError(error.localizedDescription))
                }
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }
}
