import AppKit
import Foundation
import LingoMacCore
import SwiftUI

public enum MainTab: String, CaseIterable {
    case translate = "翻译"
    case history = "历史"
}

@MainActor
public final class AppState: ObservableObject {
    public let settingsStore: SettingsStore
    public let engine: TranslationEngine
    public let captureService: ScreenCaptureService
    public let ocrService: VisionOCRService
    public let bridgeServer: LocalBridgeServer
    public let hotkeyManager: GlobalHotkeyManager
    public let updateService: GitHubUpdateService
    private let notificationHelper = UpdateNotificationHelper()

    @Published public var settings: AppSettings
    @Published public var history: [TranslationHistoryItem]
    @Published public var bridgeStatus: LocalBridgeStatus = .stopped
    @Published public var updateState: UpdateCheckState = .idle
    @Published public var isUpdateBannerDismissed: Bool = false

    @Published public var activeTab: MainTab = .translate
    @Published public var sourceText: String = ""
    @Published public var translatedText: String = ""
    @Published public var requestedTarget: TargetLanguage = .auto
    @Published public var detectedLangLabel: String = ""
    @Published public var effectiveTargetLabel: String = "简体中文"
    @Published public var activeModelLabel: String = ""
    @Published public var fromCache: Bool = false

    @Published public var isTranslating: Bool = false
    @Published public var isCapturing: Bool = false
    @Published public var errorMessage: String?
    @Published public var statusHint: String?
    @Published public var screenshotPreview: NSImage?
    @Published public var screenshotSourceKind: String?
    @Published public var needsScreenPermission: Bool = false

    public var onShowTranslatorWindow: (() -> Void)?
    public var onHideTranslatorWindow: (() -> Void)?
    public var onToggleTranslatorWindow: (() -> Void)?
    public var onOpenSettingsWindow: (() -> Void)?
    public var onShowUpdateWindow: (() -> Void)?
    public var onUpdateAlwaysOnTop: ((Bool) -> Void)?
    public var onUpdateBadgeChanged: ((UpdateReleaseInfo?) -> Void)?

    private var currentTask: Task<Void, Never>?
    private var updateSchedulerTask: Task<Void, Never>?
    private var updateActionTask: Task<Void, Never>?
    private var lastNotifiedVersion: String?

    public init() {
        let store = SettingsStore()
        let eng = TranslationEngine(settingsStore: store)
        let router = BridgeRouter(engine: eng)
        let server = LocalBridgeServer(router: router)

        self.settingsStore = store
        self.engine = eng
        self.captureService = ScreenCaptureService()
        self.ocrService = VisionOCRService()
        self.bridgeServer = server
        self.hotkeyManager = GlobalHotkeyManager()
        self.updateService = GitHubUpdateService()

        self.settings = store.settings
        self.history = store.history
        self.activeModelLabel = store.settings.activeProfile?.model ?? ""

        server.onStatusChange = { [weak self] status in
            Task { @MainActor in
                self?.bridgeStatus = status
            }
        }
    }

    public func bootstrap() {
        if settings.bridgeEnabled {
            bridgeServer.start(port: settings.bridgePort)
        }
        hotkeyManager.start(
            toggleCombo: settings.toggleWindowHotkey,
            screenshotCombo: settings.screenshotHotkey
        ) { [weak self] action in
            Task { @MainActor in
                guard let self else { return }
                switch action {
                case .toggleWindow:
                    self.onToggleTranslatorWindow?()
                case .screenshotTranslate:
                    self.triggerScreenshotTranslation()
                }
            }
        }
        needsScreenPermission = false
        // Pre-warm Apple Vision OCR neural model silently on background queue
        ocrService.warmup(preset: settings.ocrLanguagePreset)

        notificationHelper.configure { [weak self] in
            self?.onShowUpdateWindow?()
        }
        restartUpdateScheduler()
    }

    public func shutdown() {
        currentTask?.cancel()
        updateSchedulerTask?.cancel()
        updateActionTask?.cancel()
        hotkeyManager.unregisterAll()
        bridgeServer.stop()
    }

    public func persistSettings(_ updated: AppSettings) {
        let old = settings
        settings = updated
        settingsStore.saveSettings(updated)
        activeModelLabel = updated.activeProfile?.model ?? ""

        if old.bridgeEnabled != updated.bridgeEnabled || old.bridgePort != updated.bridgePort {
            if updated.bridgeEnabled {
                bridgeServer.start(port: updated.bridgePort)
            } else {
                bridgeServer.stop()
            }
        }

        if old.toggleWindowHotkey != updated.toggleWindowHotkey ||
            old.screenshotHotkey != updated.screenshotHotkey {
            hotkeyManager.update(
                toggleCombo: updated.toggleWindowHotkey,
                screenshotCombo: updated.screenshotHotkey
            )
        }

        if old.alwaysOnTop != updated.alwaysOnTop {
            onUpdateAlwaysOnTop?(updated.alwaysOnTop)
        }

        if old.ocrLanguagePreset != updated.ocrLanguagePreset {
            ocrService.warmup(preset: updated.ocrLanguagePreset)
        }

        if old.autoCheckUpdates != updated.autoCheckUpdates ||
            old.updateCheckInterval != updated.updateCheckInterval ||
            old.updateRepository != updated.updateRepository {
            restartUpdateScheduler()
        }
    }

    public func selectActiveProfile(_ id: UUID) {
        var copy = settings
        copy.activeProfileID = id
        persistSettings(copy)
    }

    public func toggleAlwaysOnTop() {
        var copy = settings
        copy.alwaysOnTop.toggle()
        persistSettings(copy)
    }

    public func apiKey(for profileID: UUID) -> String {
        settingsStore.apiKey(for: profileID)
    }

    public func saveAPIKey(_ key: String, for profileID: UUID) {
        do {
            try settingsStore.setAPIKey(key, for: profileID)
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    public func deleteProfile(_ profile: ProviderProfile) {
        settingsStore.deleteAPIKey(for: profile.id)
        var copy = settings
        copy.profiles.removeAll { $0.id == profile.id }
        if copy.activeProfileID == profile.id {
            copy.activeProfileID = copy.profiles.first?.id
        }
        if copy.visionProfileID == profile.id {
            copy.visionProfileID = nil
        }
        if copy.webProfileID == profile.id {
            copy.webProfileID = nil
        }
        persistSettings(copy)
    }

    public func regenerateBridgeToken() {
        var copy = settings
        copy.bridgeToken = AppSettings.generateToken()
        persistSettings(copy)
    }

    public func clearInputAndResult() {
        cancelTranslation()
        sourceText = ""
        translatedText = ""
        screenshotPreview = nil
        screenshotSourceKind = nil
        detectedLangLabel = ""
        errorMessage = nil
        statusHint = nil
        fromCache = false
    }

    public func cancelTranslation() {
        currentTask?.cancel()
        currentTask = nil
        isTranslating = false
    }

    public func translateCurrentText() {
        let input = sourceText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !input.isEmpty else { return }

        cancelTranslation()
        activeTab = .translate
        errorMessage = nil
        statusHint = nil
        translatedText = ""
        fromCache = false
        isTranslating = true

        let target = requestedTarget

        currentTask = Task { [weak self] in
            guard let self else { return }
            do {
                let stream = engine.streamTranslateText(input, requestedTarget: target, recordKind: .text)
                for try await chunk in stream {
                    self.translatedText = chunk.accumulated
                    self.detectedLangLabel = chunk.detectedSourceLang?.displayName ?? "自动"
                    self.effectiveTargetLabel = chunk.effectiveTargetLang.displayName
                    self.activeModelLabel = chunk.modelName
                    self.fromCache = chunk.fromCache
                }
                self.isTranslating = false
                self.history = self.settingsStore.history
            } catch let ocrErr as VisionOCRError {
                self.isCapturing = false
                self.isTranslating = false
                self.statusHint = nil
                self.onShowTranslatorWindow?()
                if case .noTextDetected = ocrErr, !self.captureService.hasScreenRecordingPermission() {
                    self.needsScreenPermission = true
                    self.errorMessage = "截图中未识别到文字，且检测到「屏幕录制」权限记录可能因覆盖安装新版而失效（系统只会截到桌面壁纸）。请在「系统设置 → 隐私与安全性 → 屏幕录制」中选中 LingoMac 点左下角「-」移除，再点「+」重新添加并重启 LingoMac。"
                } else {
                    self.errorMessage = ocrErr.localizedDescription
                }
            } catch let err as LLMError where err == .cancelled {
                self.isTranslating = false
            } catch {
                self.isTranslating = false
                self.errorMessage = error.localizedDescription
            }
        }
    }

    public func triggerScreenshotTranslation() {
        guard !isCapturing else { return }

        // Invoke native `/usr/sbin/screencapture -i` directly rather than blocking on
        // `CGPreflightScreenCaptureAccess()`, which can return stale `false` for ad-hoc
        // rebuilt apps or before relaunch even when Screen Recording is already enabled.
        needsScreenPermission = false
        cancelTranslation()
        isCapturing = true
        errorMessage = nil
        statusHint = nil
        onHideTranslatorWindow?()

        currentTask = Task { [weak self] in
            guard let self else { return }
            // Brief yield so our floating window finishes hiding before crosshair appears
            try? await Task.sleep(nanoseconds: 140_000_000)

            do {
                let captureMaxDim = self.settings.screenshotMode == .ocrThenLLM
                    ? 2400
                    : self.settings.screenshotMaxDimension
                let captured = try await self.captureService.captureInteractiveRegion(
                    maxDimension: captureMaxDim
                )

                self.isCapturing = false
                self.activeTab = .translate
                self.screenshotPreview = captured.makePreviewNSImage()
                self.translatedText = ""
                self.fromCache = false
                self.onShowTranslatorWindow?()

                switch self.settings.screenshotMode {
                case .visionDirect:
                    self.screenshotSourceKind = "多模态识图直译"
                    self.sourceText = ""
                    self.isTranslating = true
                    let jpegData = try captured.encodeJPEG(maxDimension: self.settings.screenshotMaxDimension)
                    let stream = self.engine.streamTranslateImage(
                        imageData: jpegData,
                        mimeType: "image/jpeg",
                        requestedTarget: self.requestedTarget
                    )
                    for try await chunk in stream {
                        self.translatedText = chunk.accumulated
                        self.effectiveTargetLabel = chunk.effectiveTargetLang.displayName
                        self.activeModelLabel = chunk.modelName
                    }
                    self.isTranslating = false
                    self.history = self.settingsStore.history

                case .ocrThenLLM:
                    self.screenshotSourceKind = "Apple Vision OCR (\(self.settings.ocrLanguagePreset.displayName))"
                    self.statusHint = "正在使用系统 OCR 极速提取文字..."
                    self.isTranslating = true

                    let ocrResult = try await self.ocrService.recognizeText(
                        from: captured.cgImage,
                        preset: self.settings.ocrLanguagePreset,
                        usesLanguageCorrection: self.settings.ocrUseLanguageCorrection
                    )
                    self.sourceText = ocrResult.text
                    self.statusHint = "OCR 完成 (\(ocrResult.elapsedMs)ms)，正在调用大模型翻译..."

                    let stream = self.engine.streamTranslateText(
                        ocrResult.text,
                        requestedTarget: self.requestedTarget,
                        recordKind: .screenshotOCR
                    )
                    for try await chunk in stream {
                        self.translatedText = chunk.accumulated
                        self.detectedLangLabel = chunk.detectedSourceLang?.displayName ?? "自动"
                        self.effectiveTargetLabel = chunk.effectiveTargetLang.displayName
                        self.activeModelLabel = chunk.modelName
                        self.fromCache = chunk.fromCache
                    }
                    self.statusHint = "OCR 耗时 \(ocrResult.elapsedMs)ms"
                    self.isTranslating = false
                    self.history = self.settingsStore.history
                }
            } catch let capErr as ScreenCaptureError {
                self.isCapturing = false
                self.isTranslating = false
                if case .cancelled = capErr {
                    return
                }
                if case .permissionDenied = capErr {
                    self.needsScreenPermission = true
                }
                self.onShowTranslatorWindow?()
                self.errorMessage = capErr.localizedDescription
            } catch let ocrErr as VisionOCRError {
                self.isCapturing = false
                self.isTranslating = false
                self.statusHint = nil
                self.onShowTranslatorWindow?()
                if case .noTextDetected = ocrErr, !self.captureService.hasScreenRecordingPermission() {
                    self.needsScreenPermission = true
                    self.errorMessage = "截图中未识别到文字，且检测到「屏幕录制」权限记录可能因覆盖安装新版而失效（系统只会截到桌面壁纸）。请在「系统设置 → 隐私与安全性 → 屏幕录制」中选中 LingoMac 点左下角「-」移除，再点「+」重新添加并重启 LingoMac。"
                } else {
                    self.errorMessage = ocrErr.localizedDescription
                }
            } catch let err as LLMError where err == .cancelled {
                self.isCapturing = false
                self.isTranslating = false
            } catch {
                self.isCapturing = false
                self.isTranslating = false
                self.statusHint = nil
                self.onShowTranslatorWindow?()
                self.errorMessage = error.localizedDescription
            }
        }
    }

    public func copyTranslationToPasteboard() {
        let text = translatedText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
        statusHint = "已复制到剪贴板"
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 1_800_000_000)
            if self?.statusHint == "已复制到剪贴板" {
                self?.statusHint = nil
            }
        }
    }

    public func copyTextToPasteboard(_ text: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
    }

    public func clearHistory() {
        settingsStore.clearHistory()
        history = []
    }

    public func loadHistoryItem(_ item: TranslationHistoryItem) {
        activeTab = .translate
        screenshotPreview = nil
        screenshotSourceKind = nil
        sourceText = item.sourceText
        translatedText = item.translatedText
        detectedLangLabel = item.detectedSourceLang ?? ""
        effectiveTargetLabel = item.targetLang.displayName
        activeModelLabel = item.modelName
        errorMessage = nil
    }

    public func openScreenRecordingSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture") {
            NSWorkspace.shared.open(url)
        }
    }

    // MARK: - Auto Update Checking & Downloading

    public func restartUpdateScheduler() {
        updateSchedulerTask?.cancel()
        updateSchedulerTask = nil

        guard settings.autoCheckUpdates, settings.updateCheckInterval != .manualOnly else {
            return
        }

        updateSchedulerTask = Task { [weak self] in
            // Short startup delay so launch feels instant
            try? await Task.sleep(nanoseconds: 5_000_000_000)

            while !Task.isCancelled {
                guard let self else { return }
                let due = GitHubUpdateService.shouldAutoCheck(
                    autoEnabled: self.settings.autoCheckUpdates,
                    interval: self.settings.updateCheckInterval,
                    lastCheckedAt: self.settings.lastUpdateCheckAt
                )
                if due {
                    await self.performUpdateCheck(manual: false)
                }
                // Wake up hourly to re-evaluate schedule (handles sleep/wake smoothly)
                try? await Task.sleep(nanoseconds: 3_600_000_000_000)
            }
        }
    }

    public func checkForUpdates(manual: Bool) {
        if case .downloading = updateState {
            if manual { onShowUpdateWindow?() }
            return
        }
        updateActionTask?.cancel()
        updateActionTask = Task { [weak self] in
            await self?.performUpdateCheck(manual: manual)
        }
    }

    private func performUpdateCheck(manual: Bool) async {
        if case .downloading = updateState { return }
        if manual {
            updateState = .checking
        }

        let repo = settings.updateRepository
        do {
            let outcome = try await updateService.checkLatestVersion(
                repository: repo,
                currentVersion: AppVersion.current
            )

            let now = Date()
            var copy = settings
            copy.lastUpdateCheckAt = now
            settings = copy
            settingsStore.saveSettings(copy)

            switch outcome {
            case .upToDate:
                updateState = .upToDate(checkedAt: now)
                onUpdateBadgeChanged?(nil)

            case .updateAvailable(let info):
                if !manual && settings.ignoredUpdateVersion == info.tagName {
                    updateState = .upToDate(checkedAt: now)
                    onUpdateBadgeChanged?(nil)
                    return
                }
                updateState = .available(info)
                isUpdateBannerDismissed = false
                onUpdateBadgeChanged?(info)

                if manual {
                    onShowUpdateWindow?()
                } else if lastNotifiedVersion != info.tagName {
                    lastNotifiedVersion = info.tagName
                    notificationHelper.notifyUpdateAvailable(info)
                }
            }
        } catch let err as UpdateError where err == .cancelled {
            if case .checking = updateState {
                updateState = .idle
            }
        } catch {
            if manual {
                updateState = .failed(error.localizedDescription)
            }
        }
    }

    public func downloadUpdate(_ info: UpdateReleaseInfo) {
        guard let asset = info.dmgAsset else {
            openReleasePage(info)
            return
        }

        updateActionTask?.cancel()
        updateState = .downloading(info, progress: 0, downloadedBytes: 0, totalBytes: asset.sizeBytes)

        updateActionTask = Task { [weak self] in
            guard let self else { return }
            do {
                let localURL = try await self.updateService.downloadDMG(asset: asset) { progress, downloaded, total in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        if case .downloading = self.updateState {
                            self.updateState = .downloading(
                                info,
                                progress: progress,
                                downloadedBytes: downloaded,
                                totalBytes: total
                            )
                        }
                    }
                }
                self.updateState = .downloaded(info, localURL: localURL)
                self.openDownloadedDMG(localURL)
            } catch let err as UpdateError where err == .cancelled {
                self.updateState = .available(info)
            } catch {
                self.updateState = .failed(error.localizedDescription)
            }
        }
    }

    public func cancelUpdateDownload() {
        let existingRelease = updateState.availableRelease
        updateActionTask?.cancel()
        updateActionTask = nil
        if let release = existingRelease {
            updateState = .available(release)
        } else {
            updateState = .idle
        }
    }

    public func openDownloadedDMG(_ url: URL) {
        NSWorkspace.shared.open(url)
    }

    public func revealInFinder(_ url: URL) {
        NSWorkspace.shared.activateFileViewerSelecting([url])
    }

    public func openReleasePage(_ info: UpdateReleaseInfo) {
        NSWorkspace.shared.open(info.htmlURL)
    }

    public func ignoreUpdate(_ info: UpdateReleaseInfo) {
        var copy = settings
        copy.ignoredUpdateVersion = info.tagName
        persistSettings(copy)
        updateState = .idle
        isUpdateBannerDismissed = true
        onUpdateBadgeChanged?(nil)
    }

    public func clearIgnoredUpdate() {
        var copy = settings
        copy.ignoredUpdateVersion = nil
        persistSettings(copy)
    }
}
