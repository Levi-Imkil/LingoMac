import Foundation

public struct HotkeyCombo: Codable, Equatable, Hashable, Sendable {
    /// Carbon virtual key code (e.g. 0 = A, 49 = Space)
    public var keyCode: UInt32
    /// Carbon modifier flags (cmdKey=256, shiftKey=512, optionKey=2048, controlKey=4096)
    public var modifiers: UInt32
    public var displayLabel: String

    public init(keyCode: UInt32, modifiers: UInt32, displayLabel: String) {
        self.keyCode = keyCode
        self.modifiers = modifiers
        self.displayLabel = displayLabel
    }

    // Carbon modifier constants mirrored to avoid Carbon dependency inside LingoMacCore
    public static let cmdFlag: UInt32 = 1 << 8       // 256
    public static let shiftFlag: UInt32 = 1 << 9     // 512
    public static let optionFlag: UInt32 = 1 << 11   // 2048
    public static let controlFlag: UInt32 = 1 << 12  // 4096

    /// Default: Option + Space
    public static let defaultToggleWindow = HotkeyCombo(
        keyCode: 49,
        modifiers: optionFlag,
        displayLabel: "⌥ Space"
    )

    /// Default: Option + Shift + A
    public static let defaultScreenshotTranslate = HotkeyCombo(
        keyCode: 0,
        modifiers: optionFlag | shiftFlag,
        displayLabel: "⌥ ⇧ A"
    )
}

public struct AppSettings: Codable, Equatable, Sendable {
    public var profiles: [ProviderProfile]
    public var activeProfileID: UUID?
    public var visionProfileID: UUID?
    public var webProfileID: UUID?

    public var defaultTargetLanguage: TargetLanguage
    public var autoChineseToEnglish: Bool
    public var translationStyle: TranslationStyle
    public var customSystemPrompt: String

    public var screenshotMode: ScreenshotMode
    public var screenshotMaxDimension: Int
    public var ocrLanguagePreset: OCRLanguagePreset
    public var ocrUseLanguageCorrection: Bool

    public var toggleWindowHotkey: HotkeyCombo
    public var screenshotHotkey: HotkeyCombo

    public var bridgeEnabled: Bool
    public var bridgePort: UInt16
    public var bridgeToken: String
    public var webBatchConcurrency: Int
    public var webBatchMaxItems: Int
    public var webBatchMaxChars: Int

    public var alwaysOnTop: Bool
    public var maxHistoryCount: Int

    public var autoCheckUpdates: Bool
    public var updateCheckInterval: UpdateCheckInterval
    public var updateRepository: String
    public var ignoredUpdateVersion: String?
    public var lastUpdateCheckAt: Date?

    public init(
        profiles: [ProviderProfile] = [
            ProviderPreset.openAI.makeProfile(),
            ProviderPreset.deepSeek.makeProfile(),
            ProviderPreset.gemini.makeProfile()
        ],
        activeProfileID: UUID? = nil,
        visionProfileID: UUID? = nil,
        webProfileID: UUID? = nil,
        defaultTargetLanguage: TargetLanguage = .zhHans,
        autoChineseToEnglish: Bool = true,
        translationStyle: TranslationStyle = .natural,
        customSystemPrompt: String = "",
        screenshotMode: ScreenshotMode = .visionDirect,
        screenshotMaxDimension: Int = 1280,
        ocrLanguagePreset: OCRLanguagePreset = .englishAndChinese,
        ocrUseLanguageCorrection: Bool = false,
        toggleWindowHotkey: HotkeyCombo = .defaultToggleWindow,
        screenshotHotkey: HotkeyCombo = .defaultScreenshotTranslate,
        bridgeEnabled: Bool = true,
        bridgePort: UInt16 = 24680,
        bridgeToken: String = AppSettings.generateToken(),
        webBatchConcurrency: Int = 3,
        webBatchMaxItems: Int = 4,
        webBatchMaxChars: Int = 900,
        alwaysOnTop: Bool = true,
        maxHistoryCount: Int = 100,
        autoCheckUpdates: Bool = true,
        updateCheckInterval: UpdateCheckInterval = .daily,
        updateRepository: String = "Levi-Imkil/LingoMac",
        ignoredUpdateVersion: String? = nil,
        lastUpdateCheckAt: Date? = nil
    ) {
        self.profiles = profiles
        self.activeProfileID = activeProfileID ?? profiles.first?.id
        self.visionProfileID = visionProfileID
        self.webProfileID = webProfileID
        self.defaultTargetLanguage = defaultTargetLanguage
        self.autoChineseToEnglish = autoChineseToEnglish
        self.translationStyle = translationStyle
        self.customSystemPrompt = customSystemPrompt
        self.screenshotMode = screenshotMode
        self.screenshotMaxDimension = screenshotMaxDimension
        self.ocrLanguagePreset = ocrLanguagePreset
        self.ocrUseLanguageCorrection = ocrUseLanguageCorrection
        self.toggleWindowHotkey = toggleWindowHotkey
        self.screenshotHotkey = screenshotHotkey
        self.bridgeEnabled = bridgeEnabled
        self.bridgePort = bridgePort
        self.bridgeToken = bridgeToken
        self.webBatchConcurrency = min(max(1, webBatchConcurrency), 8)
        self.webBatchMaxItems = min(max(1, webBatchMaxItems), 12)
        self.webBatchMaxChars = min(max(300, webBatchMaxChars), 3000)
        self.alwaysOnTop = alwaysOnTop
        self.maxHistoryCount = maxHistoryCount
        self.autoCheckUpdates = autoCheckUpdates
        self.updateCheckInterval = updateCheckInterval
        self.updateRepository = updateRepository
        self.ignoredUpdateVersion = ignoredUpdateVersion
        self.lastUpdateCheckAt = lastUpdateCheckAt
    }

    private enum CodingKeys: String, CodingKey {
        case profiles, activeProfileID, visionProfileID, webProfileID
        case defaultTargetLanguage, autoChineseToEnglish, translationStyle, customSystemPrompt
        case screenshotMode, screenshotMaxDimension, ocrLanguagePreset, ocrUseLanguageCorrection
        case toggleWindowHotkey, screenshotHotkey
        case bridgeEnabled, bridgePort, bridgeToken
        case webBatchConcurrency, webBatchMaxItems, webBatchMaxChars
        case alwaysOnTop, maxHistoryCount
        case autoCheckUpdates, updateCheckInterval, updateRepository, ignoredUpdateVersion, lastUpdateCheckAt
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let defaultProfiles = [
            ProviderPreset.openAI.makeProfile(),
            ProviderPreset.deepSeek.makeProfile(),
            ProviderPreset.gemini.makeProfile()
        ]
        let decodedProfiles = try c.decodeIfPresent([ProviderProfile].self, forKey: .profiles) ?? defaultProfiles
        self.profiles = decodedProfiles
        self.activeProfileID = try c.decodeIfPresent(UUID.self, forKey: .activeProfileID) ?? decodedProfiles.first?.id
        self.visionProfileID = try c.decodeIfPresent(UUID.self, forKey: .visionProfileID)
        self.webProfileID = try c.decodeIfPresent(UUID.self, forKey: .webProfileID)
        self.defaultTargetLanguage = try c.decodeIfPresent(TargetLanguage.self, forKey: .defaultTargetLanguage) ?? .zhHans
        self.autoChineseToEnglish = try c.decodeIfPresent(Bool.self, forKey: .autoChineseToEnglish) ?? true
        self.translationStyle = try c.decodeIfPresent(TranslationStyle.self, forKey: .translationStyle) ?? .natural
        self.customSystemPrompt = try c.decodeIfPresent(String.self, forKey: .customSystemPrompt) ?? ""
        self.screenshotMode = try c.decodeIfPresent(ScreenshotMode.self, forKey: .screenshotMode) ?? .visionDirect
        self.screenshotMaxDimension = try c.decodeIfPresent(Int.self, forKey: .screenshotMaxDimension) ?? 1280
        self.ocrLanguagePreset = try c.decodeIfPresent(OCRLanguagePreset.self, forKey: .ocrLanguagePreset) ?? .englishAndChinese
        self.ocrUseLanguageCorrection = try c.decodeIfPresent(Bool.self, forKey: .ocrUseLanguageCorrection) ?? false
        self.toggleWindowHotkey = try c.decodeIfPresent(HotkeyCombo.self, forKey: .toggleWindowHotkey) ?? .defaultToggleWindow
        self.screenshotHotkey = try c.decodeIfPresent(HotkeyCombo.self, forKey: .screenshotHotkey) ?? .defaultScreenshotTranslate
        self.bridgeEnabled = try c.decodeIfPresent(Bool.self, forKey: .bridgeEnabled) ?? true
        self.bridgePort = try c.decodeIfPresent(UInt16.self, forKey: .bridgePort) ?? 24680
        self.bridgeToken = try c.decodeIfPresent(String.self, forKey: .bridgeToken) ?? AppSettings.generateToken()
        self.webBatchConcurrency = min(max(1, try c.decodeIfPresent(Int.self, forKey: .webBatchConcurrency) ?? 3), 8)
        self.webBatchMaxItems = min(max(1, try c.decodeIfPresent(Int.self, forKey: .webBatchMaxItems) ?? 4), 12)
        self.webBatchMaxChars = min(max(300, try c.decodeIfPresent(Int.self, forKey: .webBatchMaxChars) ?? 900), 3000)
        self.alwaysOnTop = try c.decodeIfPresent(Bool.self, forKey: .alwaysOnTop) ?? true
        self.maxHistoryCount = try c.decodeIfPresent(Int.self, forKey: .maxHistoryCount) ?? 100
        self.autoCheckUpdates = try c.decodeIfPresent(Bool.self, forKey: .autoCheckUpdates) ?? true
        self.updateCheckInterval = try c.decodeIfPresent(UpdateCheckInterval.self, forKey: .updateCheckInterval) ?? .daily
        self.updateRepository = try c.decodeIfPresent(String.self, forKey: .updateRepository) ?? "Levi-Imkil/LingoMac"
        self.ignoredUpdateVersion = try c.decodeIfPresent(String.self, forKey: .ignoredUpdateVersion)
        self.lastUpdateCheckAt = try c.decodeIfPresent(Date.self, forKey: .lastUpdateCheckAt)
    }

    public var activeProfile: ProviderProfile? {
        if let id = activeProfileID, let found = profiles.first(where: { $0.id == id }) {
            return found
        }
        return profiles.first
    }

    public var effectiveVisionProfile: ProviderProfile? {
        if let id = visionProfileID, let found = profiles.first(where: { $0.id == id }) {
            return found
        }
        if let active = activeProfile, active.supportsVision {
            return active
        }
        return profiles.first(where: { $0.supportsVision }) ?? activeProfile
    }

    public var effectiveWebProfile: ProviderProfile? {
        if let id = webProfileID, let found = profiles.first(where: { $0.id == id }) {
            return found
        }
        return activeProfile
    }

    public static func generateToken() -> String {
        let chars = Array("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789")
        var result = "lm_"
        for _ in 0..<28 {
            if let c = chars.randomElement() {
                result.append(c)
            }
        }
        return result
    }
}
