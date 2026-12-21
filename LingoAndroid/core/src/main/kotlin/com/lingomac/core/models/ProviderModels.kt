package com.lingomac.core.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ProviderType(val serialValue: String, val displayName: String) {
    @SerialName("openai_compatible")
    OPENAI_COMPATIBLE("openai_compatible", "OpenAI 兼容接口"),

    @SerialName("anthropic")
    ANTHROPIC("anthropic", "Anthropic Claude 原生"),

    @SerialName("gemini")
    GEMINI("gemini", "Google Gemini 原生")
}

enum class ProviderPreset(val displayName: String) {
    OPENAI("OpenAI"),
    DEEPSEEK("DeepSeek"),
    VOLCENGINE_ARK("火山引擎方舟 (Ark)"),
    GEMINI("Google Gemini"),
    CLAUDE("Anthropic Claude"),
    OPENROUTER("OpenRouter"),
    SILICONFLOW("硅基流动 (SiliconFlow)"),
    QWEN("通义千问 (DashScope)"),
    MOONSHOT("月之暗面 (Kimi)"),
    OLLAMA("本地 Ollama"),
    CUSTOM("自定义 OpenAI 兼容");

    fun makeProfile(): ProviderProfile = when (this) {
        OPENAI -> ProviderProfile(
            name = "OpenAI GPT-4o",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "https://api.openai.com/v1",
            model = "gpt-4o-mini",
            supportsVision = true
        )
        DEEPSEEK -> ProviderProfile(
            name = "DeepSeek Chat",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "https://api.deepseek.com/v1",
            model = "deepseek-chat",
            supportsVision = false
        )
        VOLCENGINE_ARK -> ProviderProfile(
            name = "火山引擎方舟",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "https://ark.cn-beijing.volces.com/api/v3",
            model = "deepseek-v4.1-flash-economy",
            supportsVision = true
        )
        GEMINI -> ProviderProfile(
            name = "Google Gemini",
            providerType = ProviderType.GEMINI,
            baseURL = "https://generativelanguage.googleapis.com/v1beta",
            model = "gemini-2.5-flash",
            supportsVision = true
        )
        CLAUDE -> ProviderProfile(
            name = "Anthropic Claude",
            providerType = ProviderType.ANTHROPIC,
            baseURL = "https://api.anthropic.com/v1",
            model = "claude-3-5-sonnet-latest",
            supportsVision = true
        )
        OPENROUTER -> ProviderProfile(
            name = "OpenRouter",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "https://openrouter.ai/api/v1",
            model = "openai/gpt-4o-mini",
            supportsVision = true
        )
        SILICONFLOW -> ProviderProfile(
            name = "硅基流动",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "https://api.siliconflow.cn/v1",
            model = "Qwen/Qwen2.5-72B-Instruct",
            supportsVision = false
        )
        QWEN -> ProviderProfile(
            name = "通义千问",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            model = "qwen-plus",
            supportsVision = false
        )
        MOONSHOT -> ProviderProfile(
            name = "Kimi (Moonshot)",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "https://api.moonshot.cn/v1",
            model = "moonshot-v1-8k",
            supportsVision = false
        )
        OLLAMA -> ProviderProfile(
            name = "本地 Ollama",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "http://127.0.0.1:11434/v1",
            model = "qwen2.5:7b",
            supportsVision = false,
            requiresAPIKey = false
        )
        CUSTOM -> ProviderProfile(
            name = "自定义模型",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseURL = "https://api.openai.com/v1",
            model = "gpt-4o-mini",
            supportsVision = true
        )
    }
}

@Serializable
data class ProviderProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val providerType: ProviderType,
    val baseURL: String,
    val model: String,
    val supportsVision: Boolean = true,
    val requiresAPIKey: Boolean = true,
    val enableThinking: Boolean = false,
    val temperature: Double = 0.2
) {
    val normalizedBaseURL: String
        get() = baseURL.trim().trimEnd('/')
}
