import AppKit
import LingoMacCore
import SwiftUI

public struct TranslatorView: View {
    @ObservedObject var appState: AppState
    @FocusState private var isInputFocused: Bool

    public init(appState: AppState) {
        self.appState = appState
    }

    public var body: some View {
        VStack(spacing: 0) {
            headerBar
            Divider()

            if !appState.isUpdateBannerDismissed, let release = appState.updateState.availableRelease {
                updateBanner(release: release)
                Divider()
            }

            if appState.activeTab == .translate {
                translateContent
            } else {
                HistoryView(appState: appState)
            }
        }
        .frame(minWidth: 580, idealWidth: 640, minHeight: 500, idealHeight: 560)
        .background(Color(nsColor: .windowBackgroundColor))
        .onAppear {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.08) {
                isInputFocused = true
            }
        }
    }

    private var headerBar: some View {
        HStack(spacing: 10) {
            HStack(spacing: 6) {
                Image(systemName: "character.bubble.fill")
                    .foregroundStyle(.blue)
                    .font(.system(size: 16, weight: .semibold))
                Text("LingoMac")
                    .font(.system(size: 14, weight: .semibold))
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
            }
            .fixedSize(horizontal: true, vertical: false)
            .layoutPriority(1)

            Picker("", selection: $appState.activeTab) {
                ForEach(MainTab.allCases, id: \.self) { tab in
                    Text(tab.rawValue).tag(tab)
                }
            }
            .pickerStyle(.segmented)
            .frame(width: 112)

            Spacer()

            // Quick model switcher
            Menu {
                ForEach(appState.settings.profiles) { profile in
                    Button {
                        appState.selectActiveProfile(profile.id)
                    } label: {
                        HStack {
                            Text("\(profile.name) (\(profile.model))")
                            if profile.id == appState.settings.activeProfileID {
                                Image(systemName: "checkmark")
                            }
                        }
                    }
                }
                Divider()
                Button("管理模型配置...") {
                    appState.onOpenSettingsWindow?()
                }
            } label: {
                HStack(spacing: 4) {
                    Image(systemName: "cpu")
                        .font(.system(size: 11))
                    Text(appState.settings.activeProfile?.name ?? "选择模型")
                        .font(.system(size: 12))
                        .lineLimit(1)
                }
                .padding(.horizontal, 8)
                .padding(.vertical, 4)
                .background(Color.primary.opacity(0.06))
                .clipShape(RoundedRectangle(cornerRadius: 6))
            }
            .menuStyle(.borderlessButton)
            .fixedSize()

            Button {
                appState.triggerScreenshotTranslation()
            } label: {
                Image(systemName: "viewfinder")
                    .font(.system(size: 13, weight: .medium))
            }
            .buttonStyle(.borderless)
            .help("快捷键截图翻译 (\(appState.settings.screenshotHotkey.displayLabel))")

            Button {
                appState.toggleAlwaysOnTop()
            } label: {
                Image(systemName: appState.settings.alwaysOnTop ? "pin.fill" : "pin")
                    .font(.system(size: 13))
                    .foregroundStyle(appState.settings.alwaysOnTop ? .blue : .secondary)
            }
            .buttonStyle(.borderless)
            .help(appState.settings.alwaysOnTop ? "取消置顶" : "窗口置顶")

            Button {
                appState.onOpenSettingsWindow?()
            } label: {
                Image(systemName: "gearshape")
                    .font(.system(size: 13))
            }
            .buttonStyle(.borderless)
            .help("打开设置")
        }
        .padding(.horizontal, 14)
        .padding(.top, 26)
        .padding(.bottom, 10)
    }

    private var translateContent: some View {
        VStack(spacing: 12) {
            languageBar

            if let image = appState.screenshotPreview {
                screenshotPreviewBar(image: image)
            }

            // Input Area
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text("原文输入")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.secondary)
                    if !appState.detectedLangLabel.isEmpty {
                        Text("识别: \(appState.detectedLangLabel)")
                            .font(.system(size: 11))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(Color.blue.opacity(0.1))
                            .foregroundStyle(.blue)
                            .clipShape(Capsule())
                    }
                    Spacer()
                    if !appState.sourceText.isEmpty || appState.screenshotPreview != nil {
                        Button("清空") {
                            appState.clearInputAndResult()
                        }
                        .font(.system(size: 11))
                        .buttonStyle(.borderless)
                        .foregroundStyle(.secondary)
                    }
                }

                ZStack(alignment: .topLeading) {
                    TextEditor(text: $appState.sourceText)
                        .font(.system(size: 13.5))
                        .scrollContentBackground(.hidden)
                        .focused($isInputFocused)
                        .frame(minHeight: 110, maxHeight: 170)
                        .padding(6)

                    if appState.sourceText.isEmpty {
                        Text("输入或粘贴文字（默认其他语言自动译为简体中文，按 ⌘ + Enter 立即翻译）")
                            .font(.system(size: 13))
                            .foregroundStyle(.tertiary)
                            .padding(.horizontal, 11)
                            .padding(.vertical, 8)
                            .allowsHitTesting(false)
                    }
                }
                .background(Color(nsColor: .textBackgroundColor))
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .overlay(
                    RoundedRectangle(cornerRadius: 8)
                        .stroke(Color.primary.opacity(0.12), lineWidth: 1)
                )

                HStack {
                    Button {
                        appState.triggerScreenshotTranslation()
                    } label: {
                        Label("截图翻译", systemImage: "camera.viewfinder")
                            .font(.system(size: 12))
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)

                    Spacer()

                    if appState.isTranslating {
                        Button("停止") {
                            appState.cancelTranslation()
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }

                    Button {
                        appState.translateCurrentText()
                    } label: {
                        Label(appState.isTranslating ? "翻译中..." : "翻译 (⌘↵)", systemImage: "sparkles")
                            .font(.system(size: 12, weight: .medium))
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                    .keyboardShortcut(.return, modifiers: [.command])
                    .disabled(appState.sourceText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || appState.isTranslating)
                }
            }

            if let err = appState.errorMessage {
                errorBanner(err)
            }

            // Output Area
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 8) {
                    Text("译文 (\(appState.effectiveTargetLabel))")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.secondary)

                    if !appState.activeModelLabel.isEmpty {
                        Text(appState.activeModelLabel)
                            .font(.system(size: 10.5, design: .monospaced))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 1)
                            .background(Color.primary.opacity(0.06))
                            .clipShape(RoundedRectangle(cornerRadius: 4))
                    }

                    if appState.fromCache {
                        Text("缓存命中")
                            .font(.system(size: 10.5))
                            .foregroundStyle(.green)
                    }

                    if appState.isTranslating {
                        ProgressView()
                            .scaleEffect(0.55)
                            .frame(width: 14, height: 14)
                    }

                    Spacer()

                    if let hint = appState.statusHint {
                        Text(hint)
                            .font(.system(size: 11))
                            .foregroundStyle(.blue)
                    }

                    Button {
                        appState.copyTranslationToPasteboard()
                    } label: {
                        Label("复制", systemImage: "doc.on.doc")
                            .font(.system(size: 11.5))
                    }
                    .buttonStyle(.borderless)
                    .disabled(appState.translatedText.isEmpty)
                }

                ScrollView {
                    if appState.translatedText.isEmpty {
                        Text(appState.isTranslating ? "正在等待大模型响应..." : "译文将显示在这里")
                            .font(.system(size: 13.5))
                            .foregroundStyle(.tertiary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(10)
                    } else {
                        Text(appState.translatedText)
                            .font(.system(size: 14))
                            .lineSpacing(4)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(10)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Color(nsColor: .controlBackgroundColor))
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .overlay(
                    RoundedRectangle(cornerRadius: 8)
                        .stroke(Color.primary.opacity(0.1), lineWidth: 1)
                )
            }

            footerStatusBar
        }
        .padding(14)
    }

    private var languageBar: some View {
        HStack(spacing: 8) {
            Text("自动识别")
                .font(.system(size: 12, weight: .medium))
                .padding(.horizontal, 10)
                .padding(.vertical, 4)
                .background(Color.primary.opacity(0.05))
                .clipShape(RoundedRectangle(cornerRadius: 6))

            Image(systemName: "arrow.right")
                .font(.system(size: 11))
                .foregroundStyle(.secondary)

            Picker("目标语言", selection: $appState.requestedTarget) {
                Text("自动（默认译为\(appState.settings.defaultTargetLanguage.displayName)）")
                    .tag(TargetLanguage.auto)
                Divider()
                ForEach(TargetLanguage.selectableTargets) { lang in
                    Text(lang.displayName).tag(lang)
                }
            }
            .labelsHidden()
            .frame(maxWidth: 230)

            Spacer()
        }
    }

    private func screenshotPreviewBar(image: NSImage) -> some View {
        HStack(spacing: 10) {
            Image(nsImage: image)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .frame(width: 72, height: 48)
                .clipShape(RoundedRectangle(cornerRadius: 6))
                .overlay(RoundedRectangle(cornerRadius: 6).stroke(Color.primary.opacity(0.15)))

            VStack(alignment: .leading, spacing: 2) {
                Text(appState.screenshotSourceKind ?? "截图翻译")
                    .font(.system(size: 12, weight: .semibold))
                Text("尺寸: \(Int(image.size.width)) × \(Int(image.size.height))")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Button {
                appState.screenshotPreview = nil
                appState.screenshotSourceKind = nil
            } label: {
                Image(systemName: "xmark.circle.fill")
                    .foregroundStyle(.secondary)
            }
            .buttonStyle(.borderless)
        }
        .padding(8)
        .background(Color.blue.opacity(0.06))
        .clipShape(RoundedRectangle(cornerRadius: 8))
    }

    private func errorBanner(_ message: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(.orange)
            Text(message)
                .font(.system(size: 12))
                .foregroundStyle(.primary)
                .lineLimit(3)
            Spacer()
            if appState.needsScreenPermission {
                Button("去授权") {
                    appState.openScreenRecordingSettings()
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)
            }
            Button {
                appState.errorMessage = nil
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 10))
            }
            .buttonStyle(.borderless)
        }
        .padding(8)
        .background(Color.orange.opacity(0.12))
        .clipShape(RoundedRectangle(cornerRadius: 8))
    }

    private func updateBanner(release: UpdateReleaseInfo) -> some View {
        HStack(spacing: 8) {
            Image(systemName: "arrow.down.circle.fill")
                .foregroundStyle(.blue)
                .font(.system(size: 13))

            switch appState.updateState {
            case .downloading(_, let progress, _, let total):
                HStack(spacing: 6) {
                    Text("正在下载 \(release.tagName)")
                        .font(.system(size: 11.5, weight: .medium))
                    ProgressView(value: total > 0 ? progress : nil)
                        .frame(width: 80)
                    if total > 0 {
                        Text("\(Int((progress * 100).rounded()))%")
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Button("取消") {
                    appState.cancelUpdateDownload()
                }
                .buttonStyle(.borderless)
                .font(.system(size: 11))

            case .downloaded(_, let localURL):
                Text("新版本 \(release.tagName) 已下载完成")
                    .font(.system(size: 11.5, weight: .medium))
                Spacer()
                Button("打开 DMG 安装") {
                    appState.openDownloadedDMG(localURL)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.mini)

            default:
                Text("发现新版本 \(release.tagName)")
                    .font(.system(size: 11.5, weight: .medium))
                Spacer()
                Button("查看详情") {
                    appState.onShowUpdateWindow?()
                }
                .buttonStyle(.bordered)
                .controlSize(.mini)

                if release.dmgAsset != nil {
                    Button("下载 DMG") {
                        appState.downloadUpdate(release)
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.mini)
                } else {
                    Button("前往 GitHub") {
                        appState.openReleasePage(release)
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.mini)
                }

                Button {
                    appState.isUpdateBannerDismissed = true
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 10))
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.borderless)
                .help("暂时隐藏本次提示")
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 6)
        .background(Color.blue.opacity(0.08))
    }

    private var footerStatusBar: some View {
        HStack(spacing: 10) {
            HStack(spacing: 5) {
                Circle()
                    .fill(bridgeDotColor)
                    .frame(width: 7, height: 7)
                Text("Chrome 桥接: \(appState.bridgeStatus.displayText)")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
            }
            Spacer()
            Text("截图 \(appState.settings.screenshotHotkey.displayLabel)")
                .font(.system(size: 11))
                .foregroundStyle(.tertiary)
        }
    }

    private var bridgeDotColor: Color {
        switch appState.bridgeStatus {
        case .running: return .green
        case .starting: return .yellow
        case .failed: return .red
        case .stopped: return .gray
        }
    }
}
