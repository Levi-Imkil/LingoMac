import Foundation
import LingoMacCore
@preconcurrency import UserNotifications

@MainActor
public final class UpdateNotificationHelper: NSObject, UNUserNotificationCenterDelegate {
    private var isConfigured = false
    private var onClickUpdateNotification: (() -> Void)?

    public override init() {
        super.init()
    }

    private var canUseUserNotifications: Bool {
        Bundle.main.bundleIdentifier != nil && Bundle.main.bundleURL.pathExtension == "app"
    }

    public func configure(onOpenUpdate: @escaping () -> Void) {
        self.onClickUpdateNotification = onOpenUpdate
        guard canUseUserNotifications, !isConfigured else { return }
        isConfigured = true
        let center = UNUserNotificationCenter.current()
        center.delegate = self
    }

    public func notifyUpdateAvailable(_ info: UpdateReleaseInfo) {
        guard canUseUserNotifications else { return }
        let tagName = info.tagName
        let summary = info.releaseNotes
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let bodyText = summary.isEmpty
            ? "点击查看更新详情并下载安装最新 DMG。"
            : String(summary.prefix(120))

        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { granted, _ in
            guard granted else { return }
            let content = UNMutableNotificationContent()
            content.title = "LingoMac 发现新版本 \(tagName)"
            content.body = bodyText
            content.sound = .default

            let request = UNNotificationRequest(
                identifier: "lingomac.update.\(tagName)",
                content: content,
                trigger: nil
            )
            UNUserNotificationCenter.current().add(request)
        }
    }

    public nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        if response.notification.request.identifier.hasPrefix("lingomac.update.") {
            Task { @MainActor [weak self] in
                self?.onClickUpdateNotification?()
            }
        }
        completionHandler()
    }

    public nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .sound])
    }
}
