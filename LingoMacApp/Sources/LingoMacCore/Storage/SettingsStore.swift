import Foundation

public final class SettingsStore: @unchecked Sendable {
    private let directory: URL
    private let settingsURL: URL
    private let historyURL: URL
    private let secrets: SecretStoring
    private let lock = NSLock()

    private var cachedSettings: AppSettings
    private var cachedHistory: [TranslationHistoryItem]

    public init(directory: URL? = nil, secrets: SecretStoring? = nil) {
        let baseDir: URL
        if let directory {
            baseDir = directory
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? URL(fileURLWithPath: NSTemporaryDirectory())
            baseDir = appSupport.appendingPathComponent("LingoMac", isDirectory: true)
        }
        self.directory = baseDir
        self.settingsURL = baseDir.appendingPathComponent("settings.json")
        self.historyURL = baseDir.appendingPathComponent("history.json")
        self.secrets = secrets ?? KeychainStore(fallbackDirectory: baseDir)

        try? FileManager.default.createDirectory(at: baseDir, withIntermediateDirectories: true)

        if let data = try? Data(contentsOf: settingsURL) {
            if let decoded = try? Self.decoder.decode(AppSettings.self, from: data) {
                self.cachedSettings = decoded
            } else if let fallbackDecoded = try? JSONDecoder().decode(AppSettings.self, from: data) {
                // Backward compatibility if an older file encoded dates as numeric timestamps
                self.cachedSettings = fallbackDecoded
                if let normalized = try? Self.encoder.encode(fallbackDecoded) {
                    try? normalized.write(to: settingsURL, options: .atomic)
                }
            } else {
                // Never silently destroy an unreadable settings.json: keep a timestamped backup first
                let stamp = Int(Date().timeIntervalSince1970)
                let backupURL = baseDir.appendingPathComponent("settings.backup-\(stamp).json")
                try? FileManager.default.copyItem(at: settingsURL, to: backupURL)

                self.cachedSettings = AppSettings()
                if let encoded = try? Self.encoder.encode(self.cachedSettings) {
                    try? encoded.write(to: settingsURL, options: .atomic)
                }
            }
        } else {
            self.cachedSettings = AppSettings()
            if let encoded = try? Self.encoder.encode(self.cachedSettings) {
                try? encoded.write(to: settingsURL, options: .atomic)
            }
        }

        if let data = try? Data(contentsOf: historyURL),
           let decoded = try? Self.decoder.decode([TranslationHistoryItem].self, from: data) {
            self.cachedHistory = decoded
        } else {
            self.cachedHistory = []
        }
    }

    private static var encoder: JSONEncoder {
        let enc = JSONEncoder()
        enc.outputFormatting = [.prettyPrinted, .sortedKeys]
        enc.dateEncodingStrategy = .iso8601
        return enc
    }

    private static var decoder: JSONDecoder {
        let dec = JSONDecoder()
        dec.dateDecodingStrategy = .iso8601
        return dec
    }

    public var settings: AppSettings {
        lock.lock()
        defer { lock.unlock() }
        return cachedSettings
    }

    public func updateSettings(_ mutate: (inout AppSettings) -> Void) {
        lock.lock()
        mutate(&cachedSettings)
        let snapshot = cachedSettings
        lock.unlock()

        if let data = try? Self.encoder.encode(snapshot) {
            try? data.write(to: settingsURL, options: .atomic)
        }
    }

    public func saveSettings(_ newSettings: AppSettings) {
        lock.lock()
        cachedSettings = newSettings
        lock.unlock()

        if let data = try? Self.encoder.encode(newSettings) {
            try? data.write(to: settingsURL, options: .atomic)
        }
    }

    public func apiKey(for profileID: UUID) -> String {
        secrets.loadSecret(forKey: "profile_\(profileID.uuidString)") ?? ""
    }

    public func setAPIKey(_ key: String, for profileID: UUID) throws {
        try secrets.saveSecret(key, forKey: "profile_\(profileID.uuidString)")
    }

    public func deleteAPIKey(for profileID: UUID) {
        try? secrets.deleteSecret(forKey: "profile_\(profileID.uuidString)")
    }

    public var history: [TranslationHistoryItem] {
        lock.lock()
        defer { lock.unlock() }
        return cachedHistory
    }

    public func appendHistory(_ item: TranslationHistoryItem) {
        lock.lock()
        let maxCount = max(10, cachedSettings.maxHistoryCount)
        cachedHistory.insert(item, at: 0)
        if cachedHistory.count > maxCount {
            cachedHistory = Array(cachedHistory.prefix(maxCount))
        }
        let snapshot = cachedHistory
        lock.unlock()

        if let data = try? Self.encoder.encode(snapshot) {
            try? data.write(to: historyURL, options: .atomic)
        }
    }

    public func clearHistory() {
        lock.lock()
        cachedHistory = []
        lock.unlock()
        try? FileManager.default.removeItem(at: historyURL)
    }
}
