import Foundation

public actor TranslationCache {
    private struct Entry {
        let value: String
        let createdAt: Date
    }

    private let capacity: Int
    private var entries: [String: Entry] = [:]
    private var accessOrder: [String] = []

    public init(capacity: Int = 500) {
        self.capacity = max(16, capacity)
    }

    public static func makeKey(
        text: String,
        targetLang: TargetLanguage,
        model: String,
        styleKey: String
    ) -> String {
        "\(targetLang.rawValue)|\(model)|\(styleKey)|\(text)"
    }

    public func get(_ key: String) -> String? {
        guard let entry = entries[key] else { return nil }
        touch(key)
        return entry.value
    }

    public func set(_ value: String, forKey key: String) {
        entries[key] = Entry(value: value, createdAt: Date())
        touch(key)
        while accessOrder.count > capacity {
            let oldest = accessOrder.removeFirst()
            entries.removeValue(forKey: oldest)
        }
    }

    public func clear() {
        entries.removeAll()
        accessOrder.removeAll()
    }

    public var count: Int {
        entries.count
    }

    private func touch(_ key: String) {
        if let idx = accessOrder.firstIndex(of: key) {
            accessOrder.remove(at: idx)
        }
        accessOrder.append(key)
    }
}
