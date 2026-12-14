import Foundation
import ServiceManagement

public enum LaunchAtLoginStatus: Equatable, Sendable {
    case enabled
    case notRegistered
    case requiresApproval
    case notFound
    case unavailableOutsideAppBundle

    public var isEffectivelyEnabled: Bool {
        self == .enabled || self == .requiresApproval
    }
}

public enum LaunchAtLoginError: LocalizedError, Sendable {
    case unavailableOutsideAppBundle
    case operationFailed(String)

    public var errorDescription: String? {
        switch self {
        case .unavailableOutsideAppBundle:
            return "当前以开发二进制运行，打包为 LingoMac.app 后才支持开机自动启动。"
        case .operationFailed(let detail):
            return "设置开机自动启动失败：\(detail)"
        }
    }
}

public protocol LaunchAtLoginBackend: Sendable {
    func status() -> LaunchAtLoginStatus
    func register() throws
    func unregister() throws
    func openSystemSettings()
}

public struct SMAppServiceLoginBackend: LaunchAtLoginBackend {
    public init() {}

    public func status() -> LaunchAtLoginStatus {
        switch SMAppService.mainApp.status {
        case .enabled:
            return .enabled
        case .notRegistered:
            return .notRegistered
        case .requiresApproval:
            return .requiresApproval
        case .notFound:
            return .notFound
        @unknown default:
            return .notFound
        }
    }

    public func register() throws {
        try SMAppService.mainApp.register()
    }

    public func unregister() throws {
        try SMAppService.mainApp.unregister()
    }

    public func openSystemSettings() {
        SMAppService.openSystemSettingsLoginItems()
    }
}

public struct LaunchAtLoginService: Sendable {
    private let backend: any LaunchAtLoginBackend
    private let isAppBundleProvider: @Sendable () -> Bool

    public init(
        backend: any LaunchAtLoginBackend = SMAppServiceLoginBackend(),
        isAppBundleProvider: @escaping @Sendable () -> Bool = {
            Bundle.main.bundleURL.pathExtension.lowercased() == "app"
        }
    ) {
        self.backend = backend
        self.isAppBundleProvider = isAppBundleProvider
    }

    public func currentStatus() -> LaunchAtLoginStatus {
        guard isAppBundleProvider() else {
            return .unavailableOutsideAppBundle
        }
        return backend.status()
    }

    @discardableResult
    public func setEnabled(_ enabled: Bool) throws -> LaunchAtLoginStatus {
        guard isAppBundleProvider() else {
            throw LaunchAtLoginError.unavailableOutsideAppBundle
        }

        do {
            if enabled {
                try backend.register()
            } else {
                try backend.unregister()
            }
        } catch let error as LaunchAtLoginError {
            throw error
        } catch {
            throw LaunchAtLoginError.operationFailed(error.localizedDescription)
        }

        return backend.status()
    }

    public func openLoginItemsSettings() {
        backend.openSystemSettings()
    }
}
