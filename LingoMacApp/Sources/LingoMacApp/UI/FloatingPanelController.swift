import AppKit
import SwiftUI

private final class KeyablePopoverPanel: NSPanel {
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { false }
}

@MainActor
public final class FloatingPanelController {
    private var translatorPanel: NSPanel?
    private var settingsWindow: NSWindow?
    private var settingsHostingController: NSHostingController<SettingsView>?
    private var updateWindow: NSWindow?
    private var screenshotPopoverPanel: NSPanel?
    private var outsideClickMonitor: Any?
    private var popoverResizeObserver: NSObjectProtocol?
    private let appState: AppState

    public init(appState: AppState) {
        self.appState = appState
    }

    public func showTranslator() {
        let panel = ensureTranslatorPanel()
        applyAlwaysOnTop(appState.settings.alwaysOnTop, to: panel)
        NSApp.activate(ignoringOtherApps: true)
        panel.makeKeyAndOrderFront(nil)
    }

    public func hideTranslator() {
        translatorPanel?.orderOut(nil)
    }

    public func toggleTranslator() {
        if let panel = translatorPanel, panel.isVisible {
            panel.orderOut(nil)
        } else {
            showTranslator()
        }
    }

    public func setAlwaysOnTop(_ enabled: Bool) {
        guard let panel = translatorPanel else { return }
        applyAlwaysOnTop(enabled, to: panel)
    }

    public func showSettings() {
        let window = ensureSettingsWindow()
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
    }

    public func showUpdateWindow() {
        let window = ensureUpdateWindow()
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
    }

    public func showScreenshotPopover(near cursorPoint: NSPoint) {
        let panel = ensureScreenshotPopoverPanel()
        positionPopover(panel, near: cursorPoint)
        panel.orderFrontRegardless()
        panel.makeKey()
        installOutsideClickMonitor()
    }

    public func hideScreenshotPopover() {
        removeOutsideClickMonitor()
        screenshotPopoverPanel?.orderOut(nil)
    }

    private func applyAlwaysOnTop(_ enabled: Bool, to panel: NSPanel) {
        if enabled {
            panel.isFloatingPanel = true
            panel.level = .floating
            panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        } else {
            panel.isFloatingPanel = false
            panel.level = .normal
            panel.collectionBehavior = [.moveToActiveSpace]
        }
    }

    private func ensureTranslatorPanel() -> NSPanel {
        if let existing = translatorPanel {
            return existing
        }

        let contentView = TranslatorView(appState: appState)
        let hosting = NSHostingController(rootView: contentView)
        hosting.sizingOptions = []

        let panel = NSPanel(
            contentRect: NSRect(x: 0, y: 0, width: 640, height: 560),
            styleMask: [.titled, .closable, .resizable, .fullSizeContentView],
            backing: .buffered,
            defer: false
        )
        panel.title = "LingoMac"
        panel.titleVisibility = .hidden
        panel.titlebarAppearsTransparent = true
        panel.isMovableByWindowBackground = true
        panel.hidesOnDeactivate = false
        panel.minSize = NSSize(width: 560, height: 460)
        applyAlwaysOnTop(appState.settings.alwaysOnTop, to: panel)
        panel.contentViewController = hosting
        panel.setContentSize(NSSize(width: 640, height: 560))

        positionNearActiveScreen(window: panel)
        translatorPanel = panel
        return panel
    }

    private func ensureScreenshotPopoverPanel() -> NSPanel {
        if let existing = screenshotPopoverPanel {
            return existing
        }

        let hosting = NSHostingController(rootView: ScreenshotPopoverView(appState: appState))
        hosting.sizingOptions = [.preferredContentSize]

        let panel = KeyablePopoverPanel(
            contentRect: NSRect(x: 0, y: 0, width: 410, height: 320),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.isMovable = true
        panel.isMovableByWindowBackground = true
        panel.hidesOnDeactivate = false
        panel.isFloatingPanel = true
        panel.level = .floating
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.contentViewController = hosting

        popoverResizeObserver = NotificationCenter.default.addObserver(
            forName: NSWindow.didResizeNotification,
            object: panel,
            queue: .main
        ) { [weak self, weak panel] _ in
            Task { @MainActor [weak self, weak panel] in
                guard let self, let panel, panel.isVisible else { return }
                self.clampPanelToVisibleScreen(panel)
            }
        }

        screenshotPopoverPanel = panel
        return panel
    }

    private func positionPopover(_ panel: NSPanel, near point: NSPoint) {
        panel.layoutIfNeeded()
        let size = panel.frame.size
        let width = max(410, size.width)
        let height = max(320, min(460, size.height))
        panel.setContentSize(NSSize(width: width, height: height))

        let screen = NSScreen.screens.first { NSMouseInRect(point, $0.frame, false) } ?? NSScreen.main
        guard let visible = screen?.visibleFrame else {
            panel.setFrameOrigin(NSPoint(x: point.x + 12, y: point.y - height - 12))
            return
        }

        let margin: CGFloat = 12
        var x = point.x + 14
        var y = point.y - height - 14

        if x + width > visible.maxX - margin {
            x = point.x - width - 14
        }
        x = max(visible.minX + margin, min(x, visible.maxX - width - margin))

        if y < visible.minY + margin {
            y = point.y + 14
        }
        y = max(visible.minY + margin, min(y, visible.maxY - height - margin))

        panel.setFrameOrigin(NSPoint(x: x, y: y))
        clampPanelToVisibleScreen(panel)
    }

    private func clampPanelToVisibleScreen(_ panel: NSPanel) {
        let frame = panel.frame
        let center = NSPoint(x: frame.midX, y: frame.midY)
        let screen = NSScreen.screens.first { NSMouseInRect(center, $0.frame, false) }
            ?? NSScreen.screens.first { $0.frame.intersects(frame) }
            ?? NSScreen.main
        guard let visible = screen?.visibleFrame else { return }

        let margin: CGFloat = 12
        let minX = visible.minX + margin
        let maxX = max(minX, visible.maxX - frame.width - margin)
        let minY = visible.minY + margin
        let maxY = max(minY, visible.maxY - frame.height - margin)

        let clampedX = min(max(frame.origin.x, minX), maxX)
        let clampedY = min(max(frame.origin.y, minY), maxY)

        if abs(clampedX - frame.origin.x) > 0.5 || abs(clampedY - frame.origin.y) > 0.5 {
            panel.setFrameOrigin(NSPoint(x: clampedX, y: clampedY))
        }
    }

    private func installOutsideClickMonitor() {
        removeOutsideClickMonitor()
        outsideClickMonitor = NSEvent.addGlobalMonitorForEvents(matching: [.leftMouseDown, .rightMouseDown]) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self,
                      let panel = self.screenshotPopoverPanel,
                      panel.isVisible,
                      !self.appState.isScreenshotPopoverPinned else { return }
                let clickLoc = NSEvent.mouseLocation
                if !panel.frame.contains(clickLoc) {
                    self.appState.closeScreenshotPopover()
                }
            }
        }
    }

    private func removeOutsideClickMonitor() {
        if let monitor = outsideClickMonitor {
            NSEvent.removeMonitor(monitor)
            outsideClickMonitor = nil
        }
    }

    private func ensureSettingsWindow() -> NSWindow {
        if let existing = settingsWindow {
            return existing
        }

        let hosting = NSHostingController(rootView: SettingsView(appState: appState))
        hosting.sizingOptions = []

        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 700, height: 520),
            styleMask: [.titled, .closable, .resizable],
            backing: .buffered,
            defer: false
        )
        window.title = "LingoMac 设置"
        window.titleVisibility = .visible
        window.titlebarAppearsTransparent = false
        window.minSize = NSSize(width: 660, height: 480)
        window.isReleasedWhenClosed = false

        let container = NSView(frame: window.contentRect(forFrameRect: window.frame))
        window.contentView = container
        hosting.view.translatesAutoresizingMaskIntoConstraints = false
        container.addSubview(hosting.view)

        if let layoutGuide = window.contentLayoutGuide as? NSLayoutGuide {
            NSLayoutConstraint.activate([
                hosting.view.topAnchor.constraint(equalTo: layoutGuide.topAnchor),
                hosting.view.bottomAnchor.constraint(equalTo: layoutGuide.bottomAnchor),
                hosting.view.leadingAnchor.constraint(equalTo: layoutGuide.leadingAnchor),
                hosting.view.trailingAnchor.constraint(equalTo: layoutGuide.trailingAnchor)
            ])
        } else {
            NSLayoutConstraint.activate([
                hosting.view.topAnchor.constraint(equalTo: container.topAnchor),
                hosting.view.bottomAnchor.constraint(equalTo: container.bottomAnchor),
                hosting.view.leadingAnchor.constraint(equalTo: container.leadingAnchor),
                hosting.view.trailingAnchor.constraint(equalTo: container.trailingAnchor)
            ])
        }

        window.setContentSize(NSSize(width: 700, height: 520))
        window.center()

        settingsHostingController = hosting
        settingsWindow = window
        return window
    }

    private func ensureUpdateWindow() -> NSWindow {
        if let existing = updateWindow {
            return existing
        }

        let hosting = NSHostingController(rootView: UpdateWindowView(appState: appState))
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 500, height: 390),
            styleMask: [.titled, .closable, .resizable],
            backing: .buffered,
            defer: false
        )
        window.title = "LingoMac 软件更新"
        window.minSize = NSSize(width: 440, height: 320)
        window.isReleasedWhenClosed = false
        window.contentViewController = hosting
        window.center()

        updateWindow = window
        return window
    }

    private func positionNearActiveScreen(window: NSWindow) {
        let mouseLocation = NSEvent.mouseLocation
        let screen = NSScreen.screens.first { NSMouseInRect(mouseLocation, $0.frame, false) } ?? NSScreen.main
        if let visible = screen?.visibleFrame {
            let x = visible.midX - window.frame.width / 2
            let y = visible.midY - window.frame.height / 2 + 40
            window.setFrameOrigin(NSPoint(x: x, y: y))
        } else {
            window.center()
        }
    }
}
