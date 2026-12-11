import Foundation

public struct BridgeHTTPRequest: Sendable {
    public var method: String
    public var path: String
    public var headers: [String: String]
    public var body: Data

    public init(method: String, path: String, headers: [String: String] = [:], body: Data = Data()) {
        self.method = method.uppercased()
        self.path = path
        // Normalize header keys to lowercase
        var lower: [String: String] = [:]
        for (k, v) in headers {
            lower[k.lowercased()] = v
        }
        self.headers = lower
        self.body = body
    }

    public func header(_ name: String) -> String? {
        headers[name.lowercased()]
    }

    public static func parse(from rawData: Data) -> BridgeHTTPRequest? {
        let separator = Data("\r\n\r\n".utf8)
        guard let range = rawData.range(of: separator) else { return nil }
        let headerData = rawData[..<range.lowerBound]
        let bodyData = rawData[range.upperBound...]

        guard let headerString = String(data: headerData, encoding: .utf8) else { return nil }
        let lines = headerString.components(separatedBy: "\r\n")
        guard let requestLine = lines.first else { return nil }

        let parts = requestLine.split(separator: " ", omittingEmptySubsequences: true)
        guard parts.count >= 2 else { return nil }

        let method = String(parts[0]).uppercased()
        let rawPath = String(parts[1])
        let pathOnly = rawPath.split(separator: "?", maxSplits: 1).first.map(String.init) ?? rawPath

        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            guard let colonIdx = line.firstIndex(of: ":") else { continue }
            let key = line[..<colonIdx].trimmingCharacters(in: .whitespaces).lowercased()
            let val = line[line.index(after: colonIdx)...].trimmingCharacters(in: .whitespaces)
            headers[key] = val
        }

        return BridgeHTTPRequest(method: method, path: pathOnly, headers: headers, body: Data(bodyData))
    }
}

public struct BridgeHTTPResponse: Sendable {
    public var statusCode: Int
    public var statusText: String
    public var headers: [String: String]
    public var body: Data

    public init(
        statusCode: Int,
        statusText: String,
        headers: [String: String] = [:],
        body: Data = Data()
    ) {
        self.statusCode = statusCode
        self.statusText = statusText
        self.headers = headers
        self.body = body
    }

    public static func json(
        statusCode: Int = 200,
        statusText: String = "OK",
        object: Any,
        extraHeaders: [String: String] = [:]
    ) -> BridgeHTTPResponse {
        let data = (try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])) ?? Data("{}".utf8)
        var headers = extraHeaders
        headers["Content-Type"] = "application/json; charset=utf-8"
        return BridgeHTTPResponse(statusCode: statusCode, statusText: statusText, headers: headers, body: data)
    }

    public static func error(
        statusCode: Int,
        statusText: String,
        message: String,
        extraHeaders: [String: String] = [:]
    ) -> BridgeHTTPResponse {
        json(
            statusCode: statusCode,
            statusText: statusText,
            object: ["error": message],
            extraHeaders: extraHeaders
        )
    }

    public func serialize() -> Data {
        var allHeaders = headers
        allHeaders["Content-Length"] = "\(body.count)"
        allHeaders["Connection"] = "close"

        var head = "HTTP/1.1 \(statusCode) \(statusText)\r\n"
        for (k, v) in allHeaders.sorted(by: { $0.key < $1.key }) {
            head += "\(k): \(v)\r\n"
        }
        head += "\r\n"

        var data = Data(head.utf8)
        data.append(body)
        return data
    }
}

public final class BridgeRouter: Sendable {
    private let engine: TranslationEngine

    public init(engine: TranslationEngine) {
        self.engine = engine
    }

    public func handle(_ request: BridgeHTTPRequest) async -> BridgeHTTPResponse {
        if let host = request.header("host"), !isAllowedHost(host) {
            return .error(statusCode: 403, statusText: "Forbidden", message: "不允许的 Host 请求头")
        }

        let origin = request.header("origin")
        if let origin, !isAllowedOrigin(origin) {
            return .error(statusCode: 403, statusText: "Forbidden", message: "不允许的 Origin 来源")
        }

        let corsHeaders = makeCORSHeaders(origin: origin)

        if request.method == "OPTIONS" {
            return BridgeHTTPResponse(statusCode: 204, statusText: "No Content", headers: corsHeaders)
        }

        let settings = engine.currentSettings()
        let isAuthenticated = validateToken(request.header("authorization"), expected: settings.bridgeToken)

        if request.method == "GET" && request.path == "/v1/health" {
            var payload: [String: Any] = [
                "ok": true,
                "app": "LingoMac",
                "version": AppVersion.currentString,
                "authenticated": isAuthenticated
            ]
            if isAuthenticated {
                payload["activeModel"] = settings.effectiveWebProfile?.model ?? settings.activeProfile?.model ?? ""
                payload["activeProfileName"] = settings.effectiveWebProfile?.name ?? settings.activeProfile?.name ?? ""
                payload["defaultTargetLang"] = settings.defaultTargetLanguage.rawValue
                payload["webBatchConcurrency"] = settings.webBatchConcurrency
                payload["webBatchMaxItems"] = settings.webBatchMaxItems
                payload["webBatchMaxChars"] = settings.webBatchMaxChars
            }
            return .json(object: payload, extraHeaders: corsHeaders)
        }

        guard isAuthenticated else {
            return .error(
                statusCode: 401,
                statusText: "Unauthorized",
                message: "配对密钥无效或缺失，请从 LingoMac 设置中复制最新配对 Token。",
                extraHeaders: corsHeaders
            )
        }

        switch (request.method, request.path) {
        case ("GET", "/v1/config"):
            let payload: [String: Any] = [
                "activeProfileName": settings.effectiveWebProfile?.name ?? settings.activeProfile?.name ?? "",
                "activeModel": settings.effectiveWebProfile?.model ?? settings.activeProfile?.model ?? "",
                "defaultTargetLang": settings.defaultTargetLanguage.rawValue,
                "autoChineseToEnglish": settings.autoChineseToEnglish,
                "webBatchConcurrency": settings.webBatchConcurrency,
                "webBatchMaxItems": settings.webBatchMaxItems,
                "webBatchMaxChars": settings.webBatchMaxChars,
                "languages": TargetLanguage.selectableTargets.map { [
                    "code": $0.rawValue,
                    "name": $0.displayName
                ] }
            ]
            return .json(object: payload, extraHeaders: corsHeaders)

        case ("POST", "/v1/translate"):
            return await handleSingleTranslate(request, corsHeaders: corsHeaders)

        case ("POST", "/v1/translate/batch"):
            return await handleBatchTranslate(request, corsHeaders: corsHeaders)

        default:
            return .error(
                statusCode: 404,
                statusText: "Not Found",
                message: "未知接口：\(request.method) \(request.path)",
                extraHeaders: corsHeaders
            )
        }
    }

    private func handleSingleTranslate(
        _ request: BridgeHTTPRequest,
        corsHeaders: [String: String]
    ) async -> BridgeHTTPResponse {
        guard let json = try? JSONSerialization.jsonObject(with: request.body) as? [String: Any],
              let text = json["text"] as? String,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return .error(
                statusCode: 400,
                statusText: "Bad Request",
                message: "请求体缺少有效的 text 字段",
                extraHeaders: corsHeaders
            )
        }

        let requestedTarget = TargetLanguage.from(code: json["targetLang"] as? String) ?? .auto
        let sourceKindRaw = (json["kind"] as? String) ?? "selection"
        let recordKind: TranslationEntryKind? = sourceKindRaw == "selection" ? .chromeSelection : nil

        do {
            let output = try await engine.translateText(
                text,
                requestedTarget: requestedTarget,
                profileOverride: engine.currentSettings().effectiveWebProfile,
                recordKind: recordKind
            )
            let payload: [String: Any] = [
                "translation": output.translatedText,
                "detectedSourceLang": output.detectedSourceLang?.rawValue ?? "",
                "targetLang": output.effectiveTargetLang.rawValue,
                "model": output.modelName,
                "fromCache": output.fromCache
            ]
            return .json(object: payload, extraHeaders: corsHeaders)
        } catch {
            return .error(
                statusCode: 502,
                statusText: "Bad Gateway",
                message: error.localizedDescription,
                extraHeaders: corsHeaders
            )
        }
    }

    private func handleBatchTranslate(
        _ request: BridgeHTTPRequest,
        corsHeaders: [String: String]
    ) async -> BridgeHTTPResponse {
        guard let json = try? JSONSerialization.jsonObject(with: request.body) as? [String: Any],
              let rawItems = json["items"] as? [[String: Any]], !rawItems.isEmpty else {
            return .error(
                statusCode: 400,
                statusText: "Bad Request",
                message: "请求体缺少有效的 items 数组",
                extraHeaders: corsHeaders
            )
        }

        let items: [BatchTranslationItem] = rawItems.compactMap { entry in
            guard let id = entry["id"] as? String, let text = entry["text"] as? String else { return nil }
            return BatchTranslationItem(id: id, text: text)
        }

        guard !items.isEmpty else {
            return .error(
                statusCode: 400,
                statusText: "Bad Request",
                message: "items 中没有合法的 {id, text} 项",
                extraHeaders: corsHeaders
            )
        }

        guard items.count <= 50 else {
            return .error(
                statusCode: 400,
                statusText: "Bad Request",
                message: "单次批量翻译最多支持 50 个段落",
                extraHeaders: corsHeaders
            )
        }

        let requestedTarget = TargetLanguage.from(code: json["targetLang"] as? String) ?? .auto

        do {
            let results = try await engine.translateBatch(items: items, requestedTarget: requestedTarget)
            let payload: [String: Any] = [
                "translations": results.map { [
                    "id": $0.id,
                    "translation": $0.translation
                ] }
            ]
            return .json(object: payload, extraHeaders: corsHeaders)
        } catch {
            return .error(
                statusCode: 502,
                statusText: "Bad Gateway",
                message: error.localizedDescription,
                extraHeaders: corsHeaders
            )
        }
    }

    private func isAllowedHost(_ hostHeader: String) -> Bool {
        let trimmed = hostHeader.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let hostOnly: String
        if trimmed.hasPrefix("[") {
            hostOnly = trimmed.split(separator: "]", maxSplits: 1).first.map { String($0) + "]" } ?? trimmed
        } else {
            hostOnly = trimmed.split(separator: ":", maxSplits: 1).first.map(String.init) ?? trimmed
        }
        return hostOnly == "127.0.0.1" || hostOnly == "localhost" || hostOnly == "[::1]"
    }

    private func isAllowedOrigin(_ origin: String) -> Bool {
        let lower = origin.lowercased()
        return lower.hasPrefix("chrome-extension://") || lower.hasPrefix("moz-extension://")
    }

    private func makeCORSHeaders(origin: String?) -> [String: String] {
        var headers: [String: String] = [
            "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
            "Access-Control-Allow-Headers": "Content-Type, Authorization",
            "Access-Control-Max-Age": "600"
        ]
        if let origin, isAllowedOrigin(origin) {
            headers["Access-Control-Allow-Origin"] = origin
        }
        return headers
    }

    private func validateToken(_ authHeader: String?, expected: String) -> Bool {
        guard !expected.isEmpty, let header = authHeader else { return false }
        let prefix = "Bearer "
        guard header.hasPrefix(prefix) else { return false }
        let provided = String(header.dropFirst(prefix.count)).trimmingCharacters(in: .whitespaces)
        return constantTimeEquals(provided, expected)
    }

    private func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        let aBytes = Array(a.utf8)
        let bBytes = Array(b.utf8)
        guard aBytes.count == bBytes.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<aBytes.count {
            diff |= aBytes[i] ^ bBytes[i]
        }
        return diff == 0
    }
}
