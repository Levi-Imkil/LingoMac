import Foundation

public struct AnthropicProvider: LLMProvider, Sendable {
    private let session: URLSession

    public init(session: URLSession = .shared) {
        self.session = session
    }

    public static func messagesURL(for profile: ProviderProfile) throws -> URL {
        let base = profile.normalizedBaseURL
        let full = base.hasSuffix("/messages") ? base : "\(base)/messages"
        guard let url = URL(string: full), url.scheme != nil, url.host != nil else {
            throw LLMError.invalidURL(full)
        }
        return url
    }

    public static func buildTextPayload(
        request: LLMTextRequest,
        profile: ProviderProfile,
        stream: Bool
    ) throws -> Data {
        var body: [String: Any] = [
            "model": profile.model,
            "max_tokens": 4096,
            "temperature": profile.enableThinking ? 1.0 : request.temperature,
            "stream": stream,
            "system": request.systemPrompt,
            "messages": [
                ["role": "user", "content": request.userPrompt]
            ]
        ]
        if profile.enableThinking {
            body["thinking"] = ["type": "enabled", "budget_tokens": 2048]
        }
        return try JSONSerialization.data(withJSONObject: body, options: [.withoutEscapingSlashes])
    }

    public static func buildVisionPayload(
        request: LLMVisionRequest,
        profile: ProviderProfile,
        stream: Bool
    ) throws -> Data {
        let base64 = request.imageData.base64EncodedString()
        var body: [String: Any] = [
            "model": profile.model,
            "max_tokens": 4096,
            "temperature": profile.enableThinking ? 1.0 : request.temperature,
            "stream": stream,
            "system": request.systemPrompt,
            "messages": [
                [
                    "role": "user",
                    "content": [
                        [
                            "type": "image",
                            "source": [
                                "type": "base64",
                                "media_type": request.mimeType,
                                "data": base64
                            ]
                        ],
                        [
                            "type": "text",
                            "text": request.userPrompt
                        ]
                    ]
                ]
            ]
        ]
        if profile.enableThinking {
            body["thinking"] = ["type": "enabled", "budget_tokens": 2048]
        }
        return try JSONSerialization.data(withJSONObject: body, options: [.withoutEscapingSlashes])
    }

    public static func parseStreamDelta(from eventData: String) -> String? {
        guard let data = eventData.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = json["type"] as? String else {
            return nil
        }
        if type == "content_block_delta",
           let delta = json["delta"] as? [String: Any],
           let text = delta["text"] as? String {
            return text
        }
        return nil
    }

    private func makeURLRequest(url: URL, body: Data, apiKey: String) -> URLRequest {
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 90
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
        if !apiKey.isEmpty {
            req.setValue(apiKey, forHTTPHeaderField: "x-api-key")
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
        let url = try Self.messagesURL(for: profile)
        let payload = try Self.buildTextPayload(request: request, profile: profile, stream: false)
        let urlRequest = makeURLRequest(url: url, body: payload, apiKey: apiKey)

        let (data, response): (Data, URLResponse)
        do {
            (data, response) = try await session.data(for: urlRequest)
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
              let content = json["content"] as? [[String: Any]] else {
            throw LLMError.decodingError("缺少 content 数组")
        }

        let text = content.compactMap { $0["text"] as? String }.joined()
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { throw LLMError.emptyResponse }
        return text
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
                    let url = try Self.messagesURL(for: profile)
                    let payload = try buildBody()
                    let urlRequest = makeURLRequest(url: url, body: payload, apiKey: apiKey)

                    let (bytes, response) = try await session.bytes(for: urlRequest)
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
                        if let json = try? JSONSerialization.jsonObject(with: fullData) as? [String: Any],
                           let content = json["content"] as? [[String: Any]] {
                            let text = content.compactMap { $0["text"] as? String }.joined()
                            if !text.isEmpty {
                                continuation.yield(text)
                                continuation.finish()
                                return
                            }
                        }
                        throw LLMError.emptyResponse
                    }

                    var parser = SSEByteParser()
                    var emittedAny = false

                    for try await byte in bytes {
                        try Task.checkCancellation()
                        if let event = parser.feed(byte) {
                            if let delta = Self.parseStreamDelta(from: event.data), !delta.isEmpty {
                                emittedAny = true
                                continuation.yield(delta)
                            }
                        }
                    }

                    for trailing in parser.finish() {
                        if let delta = Self.parseStreamDelta(from: trailing.data), !delta.isEmpty {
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
