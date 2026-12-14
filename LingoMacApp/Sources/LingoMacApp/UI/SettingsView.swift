import AppKit
import LingoMacCore
import SwiftUI

private enum SettingsTab: String, CaseIterable, Identifiable {
    case general
    case models
    case translation
    case hotkeys
    case chrome
    case about

    var id: String { rawValue }

    var title: String {
        switch self {
        case .general: return "通用"
        case .models: return "模型 API"
        case .translation: return "翻译与截图"
        case .hotkeys: return "快捷键"
        case .chrome: return "Chrome 插件"
        case .about: return "关于"
        }
    }

    var systemImage: String {
        switch self {
        case .general: return "gearshape"
        case .models: return "cpu"
        case .translation: return "camera.viewfinder"
        case .hotkeys: return "command"
        case .chrome: return "globe"
        case .about: return "info.circle"
        }
    }
}

public struct SettingsView: View {
    @ObservedObject var appState: AppState
    @State private var selectedTab: SettingsTab = .general

    public init(appState: AppState) {
        self.appState = appState
    }

    public var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 6) {
                ForEach(SettingsTab.allCases) { tab in
                    let isSelected = selectedTab == tab
                    Button {
                        selectedTab = tab
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: tab.systemImage)
                                .font(.system(size: 12, weight: isSelected ? .semibold : .regular))
                            Text(tab.title)
                                .font(.system(size: 12.5, weight: isSelected ? .medium : .regular))
                                .lineLimit(1)
                                .fixedSize()
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .foregroundStyle(isSelected ? Color.accentColor : Color.secondary)
                        .background(isSelected ? Color.accentColor.opacity(0.16) : Color.clear)
                        .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)

            Divider()

            Group {
                switch selectedTab {
                case .general:
                    GeneralSettingsTab(appState: appState)
                case .models:
                    ModelsSettingsTab(appState: appState)
                case .translation:
                    TranslationScreenshotTab(appState: appState)
                case .hotkeys:
                    HotkeysSettingsTab(appState: appState)
                case .chrome:
                    ChromeBridgeTab(appState: appState)
                case .about:
                    AboutSettingsTab(appState: appState)
                }
            }
            .padding(16)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .frame(minWidth: 660, minHeight: 480)
    }
}

private struct GeneralSettingsTab: View {
    @ObservedObject var appState: AppState

    var body: some View {
        Form {
            Section("启动与窗口") {
                VStack(alignment: .leading, spacing: 4) {
                    Toggle("开机自动启动 LingoMac", isOn: Binding(
                        get: { appState.isLaunchAtLoginEnabled },
                        set: { appState.setLaunchAtLogin($0) }
                    ))
                    Text("登录 macOS 时静默启动并常驻菜单栏")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }

                if appState.launchAtLoginStatus == .requiresApproval {
                    HStack(spacing: 10) {
                        Text("需要在 macOS「系统设置 → 通用 → 登录项」中允许 LingoMac")
                            .font(.system(size: 11.5))
                            .foregroundStyle(.orange)
                        Spacer()
                        Button("打开登录项设置") {
                            appState.openLoginItemsSettings()
                        }
                        .controlSize(.small)
                    }
                } else if appState.launchAtLoginStatus == .unavailableOutsideAppBundle {
                    Text("当前以开发二进制运行，打包为 LingoMac.app 后即可启用开机启动。")
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                }

                if let error = appState.launchAtLoginError {
                    Text(error)
                        .font(.system(size: 11.5))
                        .foregroundStyle(.red)
                }

                Toggle("翻译窗口始终置顶", isOn: Binding(
                    get: { appState.settings.alwaysOnTop },
                    set: { enabled in
                        var copy = appState.settings
                        copy.alwaysOnTop = enabled
                        appState.persistSettings(copy)
                    }
                ))
            }
        }
        .formStyle(.grouped)
        .onAppear {
            appState.refreshLaunchAtLoginStatus()
        }
    }
}

private struct ModelsSettingsTab: View {
    @ObservedObject var appState: AppState
    @State private var selectedProfileID: UUID?
    @State private var editingAPIKey: String = ""
    @State private var testResult: String?
    @State private var isTesting: Bool = false

    private var selectedProfileIndex: Int? {
        guard let id = selectedProfileID else { return nil }
        return appState.settings.profiles.firstIndex { $0.id == id }
    }

    var body: some View {
        HStack(spacing: 14) {
            // Left profile list
            VStack(spacing: 8) {
                List(appState.settings.profiles, selection: $selectedProfileID) { profile in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(profile.name)
                                .font(.system(size: 13, weight: .medium))
                            Text(profile.model)
                                .font(.system(size: 11, design: .monospaced))
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if profile.id == appState.settings.activeProfileID {
                            Image(systemName: "checkmark.circle.fill")
                                .foregroundStyle(.blue)
                                .font(.system(size: 12))
                        }
                    }
                    .tag(profile.id)
                }
                .listStyle(.bordered)

                HStack {
                    Menu("添加预设") {
                        ForEach(ProviderPreset.allCases) { preset in
                            Button(preset.displayName) {
                                addPreset(preset)
                            }
                        }
                    }
                    .menuStyle(.borderedButton)

                    Spacer()

                    Button(role: .destructive) {
                        if let idx = selectedProfileIndex {
                            let toDelete = appState.settings.profiles[idx]
                            appState.deleteProfile(toDelete)
                            selectedProfileID = appState.settings.profiles.first?.id
                            loadSelectedAPIKey()
                        }
                    } label: {
                        Image(systemName: "trash")
                    }
                    .disabled(appState.settings.profiles.count <= 1 || selectedProfileIndex == nil)
                }
            }
            .frame(width: 215)

            // Right detail editor
            if let idx = selectedProfileIndex {
                let profileBinding = Binding<ProviderProfile>(
                    get: { appState.settings.profiles[idx] },
                    set: { newVal in
                        var copy = appState.settings
                        copy.profiles[idx] = newVal
                        appState.persistSettings(copy)
                    }
                )

                Form {
                    TextField("配置名称", text: profileBinding.name)

                    Picker("接口协议", selection: profileBinding.providerType) {
                        ForEach(ProviderType.allCases) { type in
                            Text(type.displayName).tag(type)
                        }
                    }

                    TextField("Base URL", text: profileBinding.baseURL)
                        .font(.system(size: 12, design: .monospaced))

                    TextField("模型名称 (Model)", text: profileBinding.model)
                        .font(.system(size: 12, design: .monospaced))

                    SecureField("API Key (安全保存于 macOS Keychain)", text: $editingAPIKey)
                        .onChange(of: editingAPIKey) { _, newValue in
                            if let id = selectedProfileID {
                                appState.saveAPIKey(newValue, for: id)
                            }
                        }

                    Toggle("支持多模态识图 (Vision)", isOn: profileBinding.supportsVision)
                    Toggle("需要 API Key 鉴权", isOn: profileBinding.requiresAPIKey)
                    VStack(alignment: .leading, spacing: 2) {
                        Toggle("开启深度思考 (Thinking / Reasoning)", isOn: profileBinding.enableThinking)
                        Text("关闭可显著提升翻译响应速度")
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                    }

                    HStack {
                        Text("Temperature: \(String(format: "%.2f", profileBinding.wrappedValue.temperature))")
                        Slider(value: profileBinding.temperature, in: 0...1, step: 0.05)
                    }

                    Divider()

                    HStack(spacing: 10) {
                        Button("设为默认模型") {
                            appState.selectActiveProfile(profileBinding.wrappedValue.id)
                        }
                        .disabled(appState.settings.activeProfileID == profileBinding.wrappedValue.id)

                        Button {
                            runConnectionTest(profile: profileBinding.wrappedValue)
                        } label: {
                            if isTesting {
                                ProgressView().scaleEffect(0.6)
                            } else {
                                Text("测试连接")
                            }
                        }
                        .disabled(isTesting)
                    }

                    if let result = testResult {
                        Text(result)
                            .font(.system(size: 11.5))
                            .foregroundStyle(result.hasPrefix("✓") ? .green : .red)
                            .textSelection(.enabled)
                    }
                }
                .formStyle(.grouped)
            } else {
                Text("请在左侧选择一个模型配置")
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .onAppear {
            selectedProfileID = appState.settings.activeProfileID ?? appState.settings.profiles.first?.id
            loadSelectedAPIKey()
        }
        .onChange(of: selectedProfileID) { _, _ in
            testResult = nil
            loadSelectedAPIKey()
        }
    }

    private func addPreset(_ preset: ProviderPreset) {
        let created = preset.makeProfile()
        var copy = appState.settings
        copy.profiles.append(created)
        appState.persistSettings(copy)
        selectedProfileID = created.id
        loadSelectedAPIKey()
    }

    private func loadSelectedAPIKey() {
        if let id = selectedProfileID {
            editingAPIKey = appState.apiKey(for: id)
        } else {
            editingAPIKey = ""
        }
    }

    private func runConnectionTest(profile: ProviderProfile) {
        isTesting = true
        testResult = nil
        let key = editingAPIKey
        Task {
            do {
                let reply = try await appState.engine.testConnection(profile: profile, apiKey: key)
                await MainActor.run {
                    isTesting = false
                    testResult = "✓ 连接成功，模型返回：\(reply)"
                }
            } catch {
                await MainActor.run {
                    isTesting = false
                    testResult = "✗ \(error.localizedDescription)"
                }
            }
        }
    }
}

private struct TranslationScreenshotTab: View {
    @ObservedObject var appState: AppState

    var body: some View {
        let settingsBinding = Binding<AppSettings>(
            get: { appState.settings },
            set: { appState.persistSettings($0) }
        )

        Form {
            Section("文本翻译策略") {
                Picker("默认目标语言", selection: settingsBinding.defaultTargetLanguage) {
                    ForEach(TargetLanguage.selectableTargets) { lang in
                        Text(lang.displayName).tag(lang)
                    }
                }

                Toggle("输入中文时自动互译为 English", isOn: settingsBinding.autoChineseToEnglish)

                Picker("翻译风格", selection: settingsBinding.translationStyle) {
                    ForEach(TranslationStyle.allCases) { style in
                        Text(style.displayName).tag(style)
                    }
                }

                if appState.settings.translationStyle == .custom {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("自定义 System Prompt（可用 {{target_language}} 占位符）")
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                        TextEditor(text: settingsBinding.customSystemPrompt)
                            .font(.system(size: 12, design: .monospaced))
                            .frame(height: 70)
                    }
                }
            }

            Section("快捷键截图翻译") {
                Picker("截图识别与翻译模式", selection: settingsBinding.screenshotMode) {
                    ForEach(ScreenshotMode.allCases) { mode in
                        Text(mode.displayName).tag(mode)
                    }
                }

                Picker("系统 OCR 识别语种与速度", selection: settingsBinding.ocrLanguagePreset) {
                    ForEach(OCRLanguagePreset.allCases) { preset in
                        Text(preset.displayName).tag(preset)
                    }
                }

                Toggle("启用 OCR 词典纠错（屏幕截图建议关闭以提速）", isOn: settingsBinding.ocrUseLanguageCorrection)

                Picker("截图最大边长（多模态直译）", selection: settingsBinding.screenshotMaxDimension) {
                    Text("1024 px（最快）").tag(1024)
                    Text("1280 px（推荐）").tag(1280)
                    Text("1600 px（高清）").tag(1600)
                    Text("2048 px（超清）").tag(2048)
                }

                Picker("多模态截图专用模型", selection: settingsBinding.visionProfileID) {
                    Text("跟随默认/首个支持 Vision 的模型").tag(UUID?.none)
                    ForEach(appState.settings.profiles) { profile in
                        Text("\(profile.name) (\(profile.model))").tag(Optional(profile.id))
                    }
                }

                Picker("Chrome 网页批量翻译模型", selection: settingsBinding.webProfileID) {
                    Text("跟随默认模型").tag(UUID?.none)
                    ForEach(appState.settings.profiles) { profile in
                        Text("\(profile.name) (\(profile.model))").tag(Optional(profile.id))
                    }
                }

                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("屏幕录制权限")
                        Text("使用系统原生 screencapture 框选截图；若更新后截图异常，请在系统设置中移除并重新勾选 LingoMac。")
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("打开系统设置") {
                        appState.openScreenRecordingSettings()
                    }
                    .controlSize(.small)
                }
            }
        }
        .formStyle(.grouped)
    }
}

private struct HotkeysSettingsTab: View {
    @ObservedObject var appState: AppState

    var body: some View {
        Form {
            Section("全局快捷键（在任意 macOS 应用中生效）") {
                HStack {
                    Text("唤起 / 隐藏翻译窗口")
                    Spacer()
                    HotkeyRecorderButton(combo: Binding(
                        get: { appState.settings.toggleWindowHotkey },
                        set: { newCombo in
                            var copy = appState.settings
                            copy.toggleWindowHotkey = newCombo
                            appState.persistSettings(copy)
                        }
                    ))
                }

                HStack {
                    Text("框选截图并翻译")
                    Spacer()
                    HotkeyRecorderButton(combo: Binding(
                        get: { appState.settings.screenshotHotkey },
                        set: { newCombo in
                            var copy = appState.settings
                            copy.screenshotHotkey = newCombo
                            appState.persistSettings(copy)
                        }
                    ))
                }
            }

            Section {
                Button("恢复默认快捷键 (⌥ Space / ⌥ ⇧ A)") {
                    var copy = appState.settings
                    copy.toggleWindowHotkey = .defaultToggleWindow
                    copy.screenshotHotkey = .defaultScreenshotTranslate
                    appState.persistSettings(copy)
                }
            }
        }
        .formStyle(.grouped)
    }
}

private struct HotkeyRecorderButton: View {
    @Binding var combo: HotkeyCombo
    @State private var isRecording = false
    @State private var monitor: Any?

    var body: some View {
        Button {
            if isRecording {
                stopRecording()
            } else {
                startRecording()
            }
        } label: {
            Text(isRecording ? "请按下组合键 (Esc 取消)..." : combo.displayLabel)
                .font(.system(size: 12.5, weight: .medium, design: .monospaced))
                .frame(minWidth: 130)
        }
        .buttonStyle(.bordered)
        .onDisappear {
            stopRecording()
        }
    }

    private func startRecording() {
        isRecording = true
        monitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
            if event.keyCode == 53 { // Escape
                stopRecording()
                return nil
            }
            let flags = event.modifierFlags.intersection([.command, .option, .shift, .control])
            guard !flags.isEmpty else {
                NSSound.beep()
                return nil
            }
            let carbonMods = GlobalHotkeyManager.carbonModifiers(from: flags)
            let label = GlobalHotkeyManager.displayLabel(keyCode: event.keyCode, modifiers: flags)
            combo = HotkeyCombo(keyCode: UInt32(event.keyCode), modifiers: carbonMods, displayLabel: label)
            stopRecording()
            return nil
        }
    }

    private func stopRecording() {
        isRecording = false
        if let monitor {
            NSEvent.removeMonitor(monitor)
            self.monitor = nil
        }
    }
}

private struct ChromeBridgeTab: View {
    @ObservedObject var appState: AppState
    @State private var portText: String = ""
    @State private var copiedToken: Bool = false
    @State private var copiedDownloadURL: Bool = false

    var body: some View {
        Form {
            Section("本地桥接服务（仅监听 127.0.0.1 回环地址）") {
                Toggle("启用 Chrome 插件本地翻译桥接", isOn: Binding(
                    get: { appState.settings.bridgeEnabled },
                    set: { enabled in
                        var copy = appState.settings
                        copy.bridgeEnabled = enabled
                        appState.persistSettings(copy)
                    }
                ))

                HStack {
                    Text("服务状态")
                    Spacer()
                    Text(appState.bridgeStatus.displayText)
                        .font(.system(size: 12, design: .monospaced))
                        .foregroundStyle(.secondary)
                }

                HStack {
                    Text("监听端口")
                    Spacer()
                    TextField("24680", text: $portText)
                        .frame(width: 90)
                        .multilineTextAlignment(.trailing)
                    Button("应用") {
                        if let port = UInt16(portText), port >= 1024 {
                            var copy = appState.settings
                            copy.bridgePort = port
                            appState.persistSettings(copy)
                        }
                    }
                    .controlSize(.small)
                }

                HStack {
                    Text("配对密钥 (Pair Token)")
                    Spacer()
                    Text(appState.settings.bridgeToken)
                        .font(.system(size: 11.5, design: .monospaced))
                        .textSelection(.enabled)
                        .lineLimit(1)
                    Button(copiedToken ? "已复制" : "复制") {
                        appState.copyTextToPasteboard(appState.settings.bridgeToken)
                        copiedToken = true
                        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
                            copiedToken = false
                        }
                    }
                    .controlSize(.small)

                    Button("重置") {
                        appState.regenerateBridgeToken()
                    }
                    .controlSize(.small)
                }
            }

            Section("网页翻译并发与分批性能（Chrome 插件自动同步）") {
                Stepper(
                    value: Binding(
                        get: { appState.settings.webBatchConcurrency },
                        set: { val in
                            var copy = appState.settings
                            copy.webBatchConcurrency = min(max(1, val), 8)
                            appState.persistSettings(copy)
                        }
                    ),
                    in: 1...8
                ) {
                    HStack {
                        Text("并发请求数")
                        Spacer()
                        Text("\(appState.settings.webBatchConcurrency) 路")
                            .font(.system(size: 12, design: .monospaced))
                            .foregroundStyle(.secondary)
                    }
                }

                Stepper(
                    value: Binding(
                        get: { appState.settings.webBatchMaxItems },
                        set: { val in
                            var copy = appState.settings
                            copy.webBatchMaxItems = min(max(1, val), 12)
                            appState.persistSettings(copy)
                        }
                    ),
                    in: 1...12
                ) {
                    HStack {
                        Text("每批最大段落数")
                        Spacer()
                        Text(appState.settings.webBatchMaxItems == 1 ? "1 段（单段直译）" : "\(appState.settings.webBatchMaxItems) 段")
                            .font(.system(size: 12, design: .monospaced))
                            .foregroundStyle(.secondary)
                    }
                }

                Picker("每批最大字符数", selection: Binding(
                    get: { appState.settings.webBatchMaxChars },
                    set: { val in
                        var copy = appState.settings
                        copy.webBatchMaxChars = val
                        appState.persistSettings(copy)
                    }
                )) {
                    Text("400 字（本地模型极速首屏）").tag(400)
                    Text("600 字（本地模型推荐）").tag(600)
                    Text("900 字（均衡默认）").tag(900)
                    Text("1400 字（云端高速推荐）").tag(1400)
                    Text("2000 字（大批量省 Token）").tag(2000)
                }

                HStack(spacing: 8) {
                    Text("快捷预设")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button("本地 Ollama") {
                        applyWebPreset(concurrency: 2, maxItems: 3, maxChars: 600)
                    }
                    .controlSize(.small)
                    Button("云端高速") {
                        applyWebPreset(concurrency: 4, maxItems: 6, maxChars: 1400)
                    }
                    .controlSize(.small)
                    Button("逐段并发") {
                        applyWebPreset(concurrency: 6, maxItems: 1, maxChars: 900)
                    }
                    .controlSize(.small)
                }

                Text("提示：本地 Ollama 若单卡较慢，建议调小「每批最大段落数」（1～3 段）可更快出首屏；云端 API 可提高并发到 4～6 路加速整页翻译。")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
            }

            Section("下载同版本 Chrome 插件 (v\(AppVersion.currentString))") {
                if let downloadURL = GitHubUpdateService.chromeExtensionDownloadURL(
                    repository: appState.settings.updateRepository,
                    version: AppVersion.currentString
                ) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(downloadURL.absoluteString)
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundStyle(.secondary)
                            .textSelection(.enabled)
                            .lineLimit(2)

                        HStack(spacing: 8) {
                            Button {
                                NSWorkspace.shared.open(downloadURL)
                            } label: {
                                Label("下载同版本插件", systemImage: "arrow.down.circle.fill")
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.small)

                            Button(copiedDownloadURL ? "已复制" : "复制链接") {
                                appState.copyTextToPasteboard(downloadURL.absoluteString)
                                copiedDownloadURL = true
                                DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
                                    copiedDownloadURL = false
                                }
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)

                            if let tagURL = GitHubUpdateService.releaseTagURL(
                                repository: appState.settings.updateRepository,
                                version: AppVersion.currentString
                            ) {
                                Button("打开发布页") {
                                    NSWorkspace.shared.open(tagURL)
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            }
                        }
                    }
                    .padding(.vertical, 2)
                }
            }

            Section("如何连接 Chrome 插件") {
                VStack(alignment: .leading, spacing: 6) {
                    Text("1. 下载上方同版本插件压缩包并解压到本地文件夹。")
                    Text("2. 打开 Chrome 浏览器，访问 chrome://extensions，开启右上角「开发者模式」→ 点击「加载已解压的扩展程序」选择解压后的目录。")
                    Text("3. 点击浏览器右上角 LingoMac 图标，粘贴上方的配对密钥并保存即可开始沉浸式双语网页翻译与划词翻译。")
                }
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .onAppear {
            portText = String(appState.settings.bridgePort)
        }
    }

    private func applyWebPreset(concurrency: Int, maxItems: Int, maxChars: Int) {
        var copy = appState.settings
        copy.webBatchConcurrency = concurrency
        copy.webBatchMaxItems = maxItems
        copy.webBatchMaxChars = maxChars
        appState.persistSettings(copy)
    }
}

private struct AboutSettingsTab: View {
    @ObservedObject var appState: AppState
    @State private var repoText: String = ""

    var body: some View {
        Form {
            Section("关于 LingoMac") {
                HStack(spacing: 12) {
                    LingoMacLogoBadge(size: 38)
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 8) {
                            Text("LingoMac")
                                .font(.system(size: 15, weight: .semibold))
                            Text("v\(AppVersion.currentString)")
                                .font(.system(size: 11.5, weight: .medium, design: .monospaced))
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(Color.blue.opacity(0.12))
                                .foregroundStyle(.blue)
                                .clipShape(Capsule())
                        }
                        Text("macOS 原生大模型翻译助手 · 支持快捷键截图翻译与 Chrome 沉浸式双语插件")
                            .font(.system(size: 11.5))
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                }
                .padding(.vertical, 4)

                HStack {
                    Text("开源协议")
                    Spacer()
                    Text("MIT License")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }

                HStack {
                    Text("GitHub 仓库")
                    Spacer()
                    TextField("owner/repo", text: $repoText)
                        .font(.system(size: 12, design: .monospaced))
                        .frame(width: 200)
                        .multilineTextAlignment(.trailing)
                    Button("保存") {
                        let cleaned = repoText.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !cleaned.isEmpty {
                            var copy = appState.settings
                            copy.updateRepository = cleaned
                            appState.persistSettings(copy)
                        }
                    }
                    .controlSize(.small)
                    Button("打开") {
                        if let normalized = try? GitHubUpdateService.normalizedRepository(appState.settings.updateRepository),
                           let url = URL(string: "https://github.com/\(normalized)") {
                            NSWorkspace.shared.open(url)
                        }
                    }
                    .controlSize(.small)
                }

                HStack {
                    Text("上次检查时间")
                    Spacer()
                    if let last = appState.settings.lastUpdateCheckAt {
                        Text(formatDate(last))
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    } else {
                        Text("尚未检查")
                            .font(.system(size: 12))
                            .foregroundStyle(.tertiary)
                    }
                }

                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 12) {
                        Button {
                            appState.checkForUpdates(manual: true)
                        } label: {
                            if case .checking = appState.updateState {
                                ProgressView().scaleEffect(0.6)
                            } else {
                                Label("立即检查更新", systemImage: "arrow.triangle.2.circlepath")
                            }
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled({
                            if case .checking = appState.updateState { return true }
                            return false
                        }())

                        if appState.updateState.availableRelease != nil {
                            Button("打开更新详情") {
                                appState.onShowUpdateWindow?()
                            }
                            .buttonStyle(.bordered)
                        }

                        Spacer()
                    }

                    updateStatusLine
                }
                .padding(.vertical, 2)
            }

            Section("定时检查策略") {
                Toggle("自动定时检查 GitHub 更新", isOn: Binding(
                    get: { appState.settings.autoCheckUpdates },
                    set: { enabled in
                        var copy = appState.settings
                        copy.autoCheckUpdates = enabled
                        appState.persistSettings(copy)
                    }
                ))

                Picker("检查频率", selection: Binding(
                    get: { appState.settings.updateCheckInterval },
                    set: { interval in
                        var copy = appState.settings
                        copy.updateCheckInterval = interval
                        appState.persistSettings(copy)
                    }
                )) {
                    ForEach(UpdateCheckInterval.allCases) { interval in
                        Text(interval.displayName).tag(interval)
                    }
                }
                .disabled(!appState.settings.autoCheckUpdates)

                if let ignored = appState.settings.ignoredUpdateVersion {
                    HStack {
                        Text("已忽略版本：\(ignored)")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                        Spacer()
                        Button("恢复提醒") {
                            appState.clearIgnoredUpdate()
                        }
                        .controlSize(.small)
                    }
                }
            }
        }
        .formStyle(.grouped)
        .onAppear {
            repoText = appState.settings.updateRepository
        }
    }

    @ViewBuilder
    private var updateStatusLine: some View {
        switch appState.updateState {
        case .idle:
            EmptyView()
        case .checking:
            Text("正在连接 GitHub API 检查最新版本...")
                .font(.system(size: 11.5))
                .foregroundStyle(.secondary)
        case .upToDate:
            Text("✓ 当前已是最新版本 (v\(AppVersion.currentString))")
                .font(.system(size: 12))
                .foregroundStyle(.green)
        case .available(let info):
            Text("✨ 发现新版本 \(info.tagName)（来源：\(info.source.displayName)）")
                .font(.system(size: 12))
                .foregroundStyle(.blue)
        case .downloading(let info, let progress, _, _):
            Text("正在下载 \(info.tagName)：\(Int((progress * 100).rounded()))%")
                .font(.system(size: 12))
                .foregroundStyle(.blue)
        case .downloaded(let info, let url):
            Text("✓ \(info.tagName) 已下载至 \(url.path)")
                .font(.system(size: 12))
                .foregroundStyle(.green)
        case .failed(let err):
            Text("✗ \(err)")
                .font(.system(size: 12))
                .foregroundStyle(.red)
        }
    }

    private func formatDate(_ date: Date) -> String {
        let fmt = DateFormatter()
        fmt.dateFormat = "yyyy-MM-dd HH:mm"
        return fmt.string(from: date)
    }
}
