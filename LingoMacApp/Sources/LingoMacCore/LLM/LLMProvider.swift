import Foundation

public enum LLMError: LocalizedError, Equatable, Sendable {
    case missingProfile
    case missingAPIKey(String)
    case invalidURL(String)
    case httpError(statusCode: Int, message: String)
    case decodingError(String)
    case emptyResponse
    case cancelled
    case networkError(String)

    public var errorDescription: String? {
        switch self {
        case .missingProfile:
            return "未找到可用的模型配置，请先在设置中添加模型。"
        case .missingAPIKey(let name):
            return "模型配置「\(name)」尚未填写 API Key，请在设置中配置。"
        case .invalidURL(let url):
            return "无效的 API 地址：\(url)"
        case .httpError(let code, let message):
            return "API 请求失败 (HTTP \(code))：\(message)"
        case .decodingError(let detail):
            return "解析模型响应失败：\(detail)"
        case .emptyResponse:
            return "模型返回了空内容。"
        case .cancelled:
            return "翻译已取消。"
        case .networkError(let detail):
            return "网络请求异常：\(detail)"
        }
    }
}

public struct LLMTextRequest: Sendable {
    public var systemPrompt: String
    public var userPrompt: String
    public var temperature: Double

    public init(systemPrompt: String, userPrompt: String, temperature: Double = 0.2) {
        self.systemPrompt = systemPrompt
        self.userPrompt = userPrompt
        self.temperature = temperature
    }
}

public struct LLMVisionRequest: Sendable {
    public var systemPrompt: String
    public var userPrompt: String
    public var imageData: Data
    public var mimeType: String
    public var temperature: Double

    public init(
        systemPrompt: String,
        userPrompt: String,
        imageData: Data,
        mimeType: String = "image/jpeg",
        temperature: Double = 0.2
    ) {
        self.systemPrompt = systemPrompt
        self.userPrompt = userPrompt
        self.imageData = imageData
        self.mimeType = mimeType
        self.temperature = temperature
    }
}

public protocol LLMProvider: Sendable {
    func translateText(
        _ request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ) async throws -> String

    func streamTranslateText(
        _ request: LLMTextRequest,
        profile: ProviderProfile,
        apiKey: String
    ) -> AsyncThrowingStream<String, Error>

    func streamTranslateImage(
        _ request: LLMVisionRequest,
        profile: ProviderProfile,
        apiKey: String
    ) -> AsyncThrowingStream<String, Error>

    func testConnection(profile: ProviderProfile, apiKey: String) async throws -> String
}

public enum LLMProviderFactory {
    public static func makeProvider(
        for type: ProviderType,
        session: URLSession = .shared
    ) -> any LLMProvider {
        switch type {
        case .openAICompatible:
            return OpenAIProvider(session: session)
        case .anthropic:
            return AnthropicProvider(session: session)
        case .gemini:
            return GeminiProvider(session: session)
        }
    }
}

internal func extractAPIErrorMessage(from data: Data) -> String {
    if let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
        if let err = json["error"] as? [String: Any], let msg = err["message"] as? String {
            return msg
        }
        if let msg = json["message"] as? String {
            return msg
        }
    }
    let raw = String(data: data, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    return raw.isEmpty ? "未知错误" : String(raw.prefix(400))
}

public enum NetworkRoutingHelper {
    /// Dedicated direct URLSession bypassing system HTTP proxies for localhost, LAN, and Tailscale peers.
    public static let directSession: URLSession = {
        let config = URLSessionConfiguration.default
        config.connectionProxyDictionary = [:]
        config.timeoutIntervalForRequest = 90
        config.timeoutIntervalForResource = 300
        return URLSession(configuration: config)
    }()

    /// Returns true for loopback, RFC1918 LAN, Tailscale CGNAT (100.64.0.0/10), and .ts.net / .local hosts.
    public static func shouldBypassProxy(for url: URL) -> Bool {
        guard let host = url.host?.lowercased(), !host.isEmpty else { return false }

        if host == "localhost" || host == "::1" || host.hasSuffix(".local") || host.hasSuffix(".ts.net") {
            return true
        }

        let octets = host.split(separator: ".").compactMap { Int($0) }
        if octets.count == 4 && octets.allSatisfy({ (0...255).contains($0) }) {
            let a = octets[0], b = octets[1]
            if a == 127 { return true }                       // 127.0.0.0/8 loopback
            if a == 10 { return true }                        // 10.0.0.0/8 private LAN
            if a == 192 && b == 168 { return true }           // 192.168.0.0/16 private LAN
            if a == 172 && (16...31).contains(b) { return true } // 172.16.0.0/12 private LAN
            if a == 100 && (64...127).contains(b) { return true } // 100.64.0.0/10 Tailscale CGNAT
        }

        return false
    }

    public static func session(for url: URL, defaultSession: URLSession) -> URLSession {
        if defaultSession === URLSession.shared && shouldBypassProxy(for: url) {
            return directSession
        }
        return defaultSession
    }
}
