import Foundation
import Security

public protocol SecretStoring: Sendable {
    func saveSecret(_ secret: String, forKey key: String) throws
    func loadSecret(forKey key: String) -> String?
    func deleteSecret(forKey key: String) throws
}

public enum KeychainError: LocalizedError {
    case unexpectedStatus(OSStatus)

    public var errorDescription: String? {
        switch self {
        case .unexpectedStatus(let status):
            return "Keychain 操作失败 (OSStatus: \(status))"
        }
    }
}

public final class KeychainStore: SecretStoring, @unchecked Sendable {
    private let service: String
    private let fallbackDirectory: URL?
    private let lock = NSLock()

    public init(service: String = "com.lingomac.app.apikeys", fallbackDirectory: URL? = nil) {
        self.service = service
        self.fallbackDirectory = fallbackDirectory
    }

    public func saveSecret(_ secret: String, forKey key: String) throws {
        lock.lock()
        defer { lock.unlock() }

        let trimmed = secret.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            try deleteSecretUnlocked(forKey: key)
            return
        }

        guard let data = trimmed.data(using: .utf8) else { return }

        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key
        ]

        let attributes: [String: Any] = [
            kSecValueData as String: data
        ]

        let updateStatus = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if updateStatus == errSecSuccess {
            return
        }

        if updateStatus == errSecItemNotFound {
            var addQuery = query
            addQuery[kSecValueData as String] = data
            let addStatus = SecItemAdd(addQuery as CFDictionary, nil)
            if addStatus == errSecSuccess {
                return
            }
            // Fallback for headless/unsigned test environments where Keychain is restricted
            if saveFallback(trimmed, forKey: key) {
                return
            }
            throw KeychainError.unexpectedStatus(addStatus)
        }

        if saveFallback(trimmed, forKey: key) {
            return
        }
        throw KeychainError.unexpectedStatus(updateStatus)
    }

    public func loadSecret(forKey key: String) -> String? {
        lock.lock()
        defer { lock.unlock() }

        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]

        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecSuccess, let data = item as? Data, let value = String(data: data, encoding: .utf8) {
            return value
        }
        return loadFallback(forKey: key)
    }

    public func deleteSecret(forKey key: String) throws {
        lock.lock()
        defer { lock.unlock() }
        try deleteSecretUnlocked(forKey: key)
    }

    private func deleteSecretUnlocked(forKey key: String) throws {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key
        ]
        let status = SecItemDelete(query as CFDictionary)
        deleteFallback(forKey: key)
        if status != errSecSuccess && status != errSecItemNotFound {
            // Do not fail loudly if fallback succeeded or item wasn't in keychain
            if fallbackDirectory == nil {
                throw KeychainError.unexpectedStatus(status)
            }
        }
    }

    private func fallbackURL(forKey key: String) -> URL? {
        guard let dir = fallbackDirectory else { return nil }
        let safe = key.replacingOccurrences(of: "/", with: "_")
        return dir.appendingPathComponent(".secret_\(safe)")
    }

    private func saveFallback(_ secret: String, forKey key: String) -> Bool {
        guard let url = fallbackURL(forKey: key) else { return false }
        do {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try secret.write(to: url, atomically: true, encoding: .utf8)
            try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: url.path)
            return true
        } catch {
            return false
        }
    }

    private func loadFallback(forKey key: String) -> String? {
        guard let url = fallbackURL(forKey: key) else { return nil }
        return try? String(contentsOf: url, encoding: .utf8)
    }

    private func deleteFallback(forKey key: String) {
        guard let url = fallbackURL(forKey: key) else { return }
        try? FileManager.default.removeItem(at: url)
    }
}

public final class InMemorySecretStore: SecretStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var storage: [String: String] = [:]

    public init(initial: [String: String] = [:]) {
        self.storage = initial
    }

    public func saveSecret(_ secret: String, forKey key: String) throws {
        lock.lock()
        defer { lock.unlock() }
        if secret.isEmpty {
            storage.removeValue(forKey: key)
        } else {
            storage[key] = secret
        }
    }

    public func loadSecret(forKey key: String) -> String? {
        lock.lock()
        defer { lock.unlock() }
        return storage[key]
    }

    public func deleteSecret(forKey key: String) throws {
        lock.lock()
        defer { lock.unlock() }
        storage.removeValue(forKey: key)
    }
}
