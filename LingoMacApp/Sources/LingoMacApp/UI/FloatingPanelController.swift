import AppKit
import SwiftUI

@MainActor
public final class FloatingPanelController {
    private var translatorPanel: NSPanel?
    private var settingsWindow: NSWindow?
    private var updateWindow: NSWindow?
    private let appState: AppState

    public init(appState: AppState) {
        self.appState = appState
    }

    public func showTranslator() {
        let panel = ensureTranslatorPanel()
        panel.level = appState.settings.alwaysOnTop ? .floating : .normal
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
        translatorPanel?.level = enabled ? .floating : .normal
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
        panel.isFloatingPanel = true
        panel.hidesOnDeactivate = false
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.minSize = NSSize(width: 560, height: 460)
        panel.level = appState.settings.alwaysOnTop ? .floating : .normal
        panel.contentViewController = hosting
        panel.setContentSize(NSSize(width: 640, height: 560))

        positionNearActiveScreen(window: panel)
        translatorPanel = panel
        return panel
    }

    private func ensureSettingsWindow() -> NSWindow {
        if let existing = settingsWindow {
            return existing
        }

        let hosting = NSHostingController(rootView: SettingsView(appState: appState))
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 680, height: 520),
            styleMask: [.titled, .closable, .resizable],
            backing: .buffered,
            defer: false
        )
        window.title = "LingoMac 设置"
        window.minSize = NSSize(width: 620, height: 460)
        window.isReleasedWhenClosed = false
        window.contentViewController = hosting
        window.center()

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
