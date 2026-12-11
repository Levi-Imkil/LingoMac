import Foundation

public enum ProviderType: String, Codable, CaseIterable, Identifiable, Sendable {
    case openAICompatible = "openai_compatible"
    case anthropic = "anthropic"
    case gemini = "gemini"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .openAICompatible: return "OpenAI 兼容接口"
        case .anthropic: return "Anthropic Claude 原生"
        case .gemini: return "Google Gemini 原生"
        }
    }
}

public enum ProviderPreset: String, CaseIterable, Identifiable, Sendable {
    case openAI
    case deepSeek
    case volcengineArk
    case gemini
    case claude
    case openRouter
    case siliconFlow
    case qwen
    case moonshot
    case ollama
    case custom

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .openAI: return "OpenAI"
        case .deepSeek: return "DeepSeek"
        case .volcengineArk: return "火山引擎方舟 (Ark)"
        case .gemini: return "Google Gemini"
        case .claude: return "Anthropic Claude"
        case .openRouter: return "OpenRouter"
        case .siliconFlow: return "硅基流动 (SiliconFlow)"
        case .qwen: return "通义千问 (DashScope)"
        case .moonshot: return "月之暗面 (Kimi)"
        case .ollama: return "本地 Ollama"
        case .custom: return "自定义 OpenAI 兼容"
        }
    }

    public func makeProfile() -> ProviderProfile {
        switch self {
        case .openAI:
            return ProviderProfile(
                name: "OpenAI GPT-4o",
                providerType: .openAICompatible,
                baseURL: "https://api.openai.com/v1",
                model: "gpt-4o-mini",
                supportsVision: true
            )
        case .deepSeek:
            return ProviderProfile(
                name: "DeepSeek Chat",
                providerType: .openAICompatible,
                baseURL: "https://api.deepseek.com/v1",
                model: "deepseek-chat",
                supportsVision: false
            )
        case .volcengineArk:
            return ProviderProfile(
                name: "火山引擎方舟",
                providerType: .openAICompatible,
                baseURL: "https://ark.cn-beijing.volces.com/api/v3",
                model: "deepseek-v4.1-flash-economy",
                supportsVision: true
            )
        case .gemini:
            return ProviderProfile(
                name: "Google Gemini",
                providerType: .gemini,
                baseURL: "https://generativelanguage.googleapis.com/v1beta",
                model: "gemini-2.5-flash",
                supportsVision: true
            )
        case .claude:
            return ProviderProfile(
                name: "Anthropic Claude",
                providerType: .anthropic,
                baseURL: "https://api.anthropic.com/v1",
                model: "claude-3-5-sonnet-latest",
                supportsVision: true
            )
        case .openRouter:
            return ProviderProfile(
                name: "OpenRouter",
                providerType: .openAICompatible,
                baseURL: "https://openrouter.ai/api/v1",
                model: "openai/gpt-4o-mini",
                supportsVision: true
            )
        case .siliconFlow:
            return ProviderProfile(
                name: "硅基流动",
                providerType: .openAICompatible,
                baseURL: "https://api.siliconflow.cn/v1",
                model: "Qwen/Qwen2.5-72B-Instruct",
                supportsVision: false
            )
        case .qwen:
            return ProviderProfile(
                name: "通义千问",
                providerType: .openAICompatible,
                baseURL: "https://dashscope.aliyuncs.com/compatible-mode/v1",
                model: "qwen-plus",
                supportsVision: false
            )
        case .moonshot:
            return ProviderProfile(
                name: "Kimi (Moonshot)",
                providerType: .openAICompatible,
                baseURL: "https://api.moonshot.cn/v1",
                model: "moonshot-v1-8k",
                supportsVision: false
            )
        case .ollama:
            return ProviderProfile(
                name: "本地 Ollama",
                providerType: .openAICompatible,
                baseURL: "http://127.0.0.1:11434/v1",
                model: "qwen2.5:7b",
                supportsVision: false,
                requiresAPIKey: false
            )
        case .custom:
            return ProviderProfile(
                name: "自定义模型",
                providerType: .openAICompatible,
                baseURL: "https://api.openai.com/v1",
                model: "gpt-4o-mini",
                supportsVision: true
            )
        }
    }
}

public struct ProviderProfile: Codable, Identifiable, Equatable, Hashable, Sendable {
    public var id: UUID
    public var name: String
    public var providerType: ProviderType
    public var baseURL: String
    public var model: String
    public var supportsVision: Bool
    public var requiresAPIKey: Bool
    public var enableThinking: Bool
    public var temperature: Double

    public init(
        id: UUID = UUID(),
        name: String,
        providerType: ProviderType,
        baseURL: String,
        model: String,
        supportsVision: Bool = true,
        requiresAPIKey: Bool = true,
        enableThinking: Bool = false,
        temperature: Double = 0.2
    ) {
        self.id = id
        self.name = name
        self.providerType = providerType
        self.baseURL = baseURL
        self.model = model
        self.supportsVision = supportsVision
        self.requiresAPIKey = requiresAPIKey
        self.enableThinking = enableThinking
        self.temperature = temperature
    }

    private enum CodingKeys: String, CodingKey {
        case id, name, providerType, baseURL, model, supportsVision, requiresAPIKey, enableThinking, temperature
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(UUID.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        providerType = try c.decode(ProviderType.self, forKey: .providerType)
        baseURL = try c.decode(String.self, forKey: .baseURL)
        model = try c.decode(String.self, forKey: .model)
        supportsVision = try c.decodeIfPresent(Bool.self, forKey: .supportsVision) ?? true
        requiresAPIKey = try c.decodeIfPresent(Bool.self, forKey: .requiresAPIKey) ?? true
        enableThinking = try c.decodeIfPresent(Bool.self, forKey: .enableThinking) ?? false
        temperature = try c.decodeIfPresent(Double.self, forKey: .temperature) ?? 0.2
    }

    public var normalizedBaseURL: String {
        baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    }
}
