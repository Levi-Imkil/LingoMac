import Foundation

public struct GeminiProvider: LLMProvider, Sendable {
    private let session: URLSession

    public init(session: URLSession = .shared) {
        self.session = session
    }

    public static func endpointURL(for profile: ProviderProfile, stream: Bool) throws -> URL {
        let base = profile.normalizedBaseURL
        let modelPath = profile.model.hasPrefix("models/") ? profile.model : "models/\(profile.model)"
        let action = stream ? "streamGenerateContent?alt=sse" : "generateContent"
        let full = "\(base)/\(modelPath):\(action)"
        guard let url = URL(string: full), url.scheme != nil, url.host != nil else {
            throw LLMError.invalidURL(full)
        }
        return url
    }

    private static func makeGenerationConfig(temperature: Double, profile: ProviderProfile?) -> [String: Any] {
        var config: [String: Any] = [
            "temperature": temperature
        ]
        if let profile, !profile.enableThinking {
            let modelLower = profile.model.lowercased()
            if modelLower.contains("2.5") || modelLower.contains("gemini-3") {
                config["thinkingConfig"] = ["thinkingBudget": 0]
            }
        }
        return config
    }

    public static func buildTextPayload(request: LLMTextRequest, profile: ProviderProfile? = nil) throws -> Data {
        let body: [String: Any] = [
            "system_instruction": [
                "parts": [["text": request.systemPrompt]]
            ],
            "contents": [
                [
                    "role": "user",
                    "parts": [["text": request.userPrompt]]
                ]
            ],
            "generationConfig": makeGenerationConfig(temperature: request.temperature, profile: profile)
        ]
        return try JSONSerialization.data(withJSONObject: body, options: [.withoutEscapingSlashes])
    }

    public static func buildVisionPayload(request: LLMVisionRequest, profile: ProviderProfile? = nil) throws -> Data {
        let base64 = request.imageData.base64EncodedString()
        let body: [String: Any] = [
            "system_instruction": [
                "parts": [["text": request.systemPrompt]]
            ],
            "contents": [
                [
                    "role": "user",
                    "parts": [
                        ["text": request.userPrompt],
                        [
                            "inline_data": [
                                "mime_type": request.mimeType,
                                "data": base64
                            ]
                        ]
                    ]
                ]
            ],
            "generationConfig": makeGenerationConfig(temperature: request.temperature, profile: profile)
        ]
        return try JSONSerialization.data(withJSONObject: body, options: [.withoutEscapingSlashes])
    }

    public static func parseResponseText(from eventData: String) -> String? {
        guard let data = eventData.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let candidates = json["candidates"] as? [[String: Any]],
              let content = candidates.first?["content"] as? [String: Any],
              let parts = content["parts"] as? [[String: Any]] else {
            return nil
        }
        let joined = parts.compactMap { $0["text"] as? String }.joined()
        return joined.isEmpty ? nil : joined
    }

    private func makeURLRequest(url: URL, body: Data, apiKey: String) -> URLRequest {
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 90
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        if !apiKey.isEmpty {
            req.setValue(apiKey, forHTTPHeaderField: "x-goog-api-key")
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
        let url = try Self.endpointURL(for: profile, stream: false)
        let payload = try Self.buildTextPayload(request: request, profile: profile)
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

        let rawString = String(data: data, encoding: .utf8) ?? ""
        guard let text = Self.parseResponseText(from: rawString)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !text.isEmpty else {
            throw LLMError.emptyResponse
        }
        return text
    }

    public func streamTranslateText(
        _ request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ) -> AsyncThrowingStream<String, Error> {
        stream(profile: profile, apiKey: apiKey) {
            try Self.buildTextPayload(request: request, profile: profile)
        }
    }

    public func streamTranslateImage(
        _ request: LLMVisionRequest,
        profile: ProviderProfile,
        apiKey: String
    ) -> AsyncThrowingStream<String, Error> {
        stream(profile: profile, apiKey: apiKey) {
            try Self.buildVisionPayload(request: request, profile: profile)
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
                    let url = try Self.endpointURL(for: profile, stream: true)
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
                        if let raw = String(data: fullData, encoding: .utf8),
                           let text = Self.parseResponseText(from: raw),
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
                            if let delta = Self.parseResponseText(from: event.data), !delta.isEmpty {
                                emittedAny = true
                                continuation.yield(delta)
                            }
                        }
                    }

                    for trailing in parser.finish() {
                        if let delta = Self.parseResponseText(from: trailing.data), !delta.isEmpty {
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
