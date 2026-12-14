import AppKit
import Carbon
import LingoMacCore

@MainActor
final class LingoMacDelegate: NSObject, NSApplicationDelegate {
    private var statusItem: NSStatusItem?
    private var launchAtLoginMenuItem: NSMenuItem?
    private var updateMenuItem: NSMenuItem?
    private var activeObserver: NSObjectProtocol?
    private let appState = AppState()
    private lazy var windowController = FloatingPanelController(appState: appState)

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        setupMainMenu()
        setupStatusBar()

        appState.onShowTranslatorWindow = { [weak self] in
            self?.windowController.showTranslator()
        }
        appState.onHideTranslatorWindow = { [weak self] in
            self?.windowController.hideTranslator()
        }
        appState.onToggleTranslatorWindow = { [weak self] in
            self?.windowController.toggleTranslator()
        }
        appState.onOpenSettingsWindow = { [weak self] in
            self?.windowController.showSettings()
        }
        appState.onShowUpdateWindow = { [weak self] in
            self?.windowController.showUpdateWindow()
        }
        appState.onShowScreenshotPopover = { [weak self] cursorPoint in
            self?.windowController.showScreenshotPopover(near: cursorPoint)
        }
        appState.onHideScreenshotPopover = { [weak self] in
            self?.windowController.hideScreenshotPopover()
        }
        appState.onUpdateAlwaysOnTop = { [weak self] enabled in
            self?.windowController.setAlwaysOnTop(enabled)
        }
        appState.onUpdateBadgeChanged = { [weak self] release in
            self?.refreshUpdateStatusItem(release: release)
        }
        appState.onLaunchAtLoginStatusChanged = { [weak self] enabled in
            self?.launchAtLoginMenuItem?.state = enabled ? .on : .off
        }

        appState.bootstrap()
        if !isLaunchedAsLoginItem() {
            // Show the main translator window on manual launch; stay silent in menu bar when launched at login
            windowController.showTranslator()
        }

        activeObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didBecomeActiveNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.appState.refreshLaunchAtLoginStatus()
            }
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        if let activeObserver {
            NotificationCenter.default.removeObserver(activeObserver)
            self.activeObserver = nil
        }
        appState.shutdown()
    }

    private func setupStatusBar() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        if let button = item.button {
            button.image = LingoMacStatusIcon.makeMenuBarImage(hasUpdate: false)
            button.toolTip = "LingoMac 翻译"
        }

        let menu = NSMenu()
        let openItem = NSMenuItem(
            title: "打开翻译窗口",
            action: #selector(openTranslator),
            keyEquivalent: ""
        )
        openItem.target = self
        menu.addItem(openItem)

        let captureItem = NSMenuItem(
            title: "截图翻译",
            action: #selector(triggerScreenshot),
            keyEquivalent: ""
        )
        captureItem.target = self
        menu.addItem(captureItem)

        menu.addItem(.separator())

        let settingsItem = NSMenuItem(
            title: "设置...",
            action: #selector(openSettings),
            keyEquivalent: ","
        )
        settingsItem.target = self
        menu.addItem(settingsItem)

        let launchAtLoginItem = NSMenuItem(
            title: "开机自动启动",
            action: #selector(toggleLaunchAtLoginMenuAction),
            keyEquivalent: ""
        )
        launchAtLoginItem.target = self
        launchAtLoginItem.state = appState.isLaunchAtLoginEnabled ? .on : .off
        menu.addItem(launchAtLoginItem)
        launchAtLoginMenuItem = launchAtLoginItem

        let checkUpdateItem = NSMenuItem(
            title: "检查更新...",
            action: #selector(checkUpdatesMenuAction),
            keyEquivalent: ""
        )
        checkUpdateItem.target = self
        menu.addItem(checkUpdateItem)
        updateMenuItem = checkUpdateItem

        menu.addItem(.separator())

        let quitItem = NSMenuItem(
            title: "退出 LingoMac",
            action: #selector(quitApp),
            keyEquivalent: "q"
        )
        quitItem.target = self
        menu.addItem(quitItem)

        item.menu = menu
        statusItem = item
    }

    /// Standard Edit menu ensures Cmd+C / Cmd+V / Cmd+X / Cmd+A / Cmd+Z work inside SwiftUI TextEditors.
    private func setupMainMenu() {
        let mainMenu = NSMenu()

        let appMenuItem = NSMenuItem()
        mainMenu.addItem(appMenuItem)
        let appMenu = NSMenu()
        appMenu.addItem(withTitle: "退出 LingoMac", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        appMenuItem.submenu = appMenu

        let editMenuItem = NSMenuItem()
        mainMenu.addItem(editMenuItem)
        let editMenu = NSMenu(title: "编辑")
        editMenu.addItem(withTitle: "撤销", action: Selector(("undo:")), keyEquivalent: "z")
        editMenu.addItem(withTitle: "重做", action: Selector(("redo:")), keyEquivalent: "Z")
        editMenu.addItem(.separator())
        editMenu.addItem(withTitle: "剪切", action: #selector(NSText.cut(_:)), keyEquivalent: "x")
        editMenu.addItem(withTitle: "拷贝", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        editMenu.addItem(withTitle: "粘贴", action: #selector(NSText.paste(_:)), keyEquivalent: "v")
        editMenu.addItem(withTitle: "全选", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
        editMenuItem.submenu = editMenu

        NSApp.mainMenu = mainMenu
    }

    @objc private func openTranslator() {
        windowController.showTranslator()
    }

    @objc private func triggerScreenshot() {
        appState.triggerScreenshotTranslation()
    }

    @objc private func openSettings() {
        windowController.showSettings()
    }

    @objc private func toggleLaunchAtLoginMenuAction() {
        appState.setLaunchAtLogin(!appState.isLaunchAtLoginEnabled)
    }

    private func isLaunchedAsLoginItem() -> Bool {
        guard let event = NSAppleEventManager.shared().currentAppleEvent else {
            return false
        }
        return event.eventID == AEEventID(kAEOpenApplication)
            && event.paramDescriptor(forKeyword: AEKeyword(keyAEPropData))?.enumCodeValue == DescType(keyAELaunchedAsLogInItem)
    }

    @objc private func checkUpdatesMenuAction() {
        if appState.updateState.availableRelease != nil {
            windowController.showUpdateWindow()
        } else {
            windowController.showUpdateWindow()
            appState.checkForUpdates(manual: true)
        }
    }

    private func refreshUpdateStatusItem(release: UpdateReleaseInfo?) {
        if let release {
            updateMenuItem?.title = "✨ 发现新版本 \(release.tagName)..."
            if let button = statusItem?.button {
                button.image = LingoMacStatusIcon.makeMenuBarImage(hasUpdate: true)
                button.toolTip = "LingoMac 发现新版本 \(release.tagName)"
            }
        } else {
            updateMenuItem?.title = "检查更新..."
            if let button = statusItem?.button {
                button.image = LingoMacStatusIcon.makeMenuBarImage(hasUpdate: false)
                button.toolTip = "LingoMac 翻译"
            }
        }
    }

    @objc private func quitApp() {
        NSApp.terminate(nil)
    }
}

@main
struct LingoMacMain {
    static func main() {
        let app = NSApplication.shared
        let delegate = LingoMacDelegate()
        app.delegate = delegate
        app.run()
    }
}
