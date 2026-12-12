import AppKit
import LingoMacCore
import SwiftUI

public struct ScreenshotPopoverView: View {
    @ObservedObject var appState: AppState
    @State private var copiedSource = false
    @State private var copiedTranslation = false

    public init(appState: AppState) {
        self.appState = appState
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            // Header (left area + spacer acts as native drag handle)
            HStack(spacing: 8) {
                HStack(spacing: 6) {
                    Image(systemName: "viewfinder")
                        .foregroundStyle(.blue)
                        .font(.system(size: 13, weight: .semibold))

                    Text(appState.popoverSourceKind.isEmpty ? "截图翻译" : appState.popoverSourceKind)
                        .font(.system(size: 12, weight: .semibold))
                        .lineLimit(1)

                    if !appState.popoverModelLabel.isEmpty {
                        Text(appState.popoverModelLabel)
                            .font(.system(size: 10.5, design: .monospaced))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 1)
                            .background(Color.primary.opacity(0.06))
                            .clipShape(RoundedRectangle(cornerRadius: 4))
                            .lineLimit(1)
                    }

                    Spacer(minLength: 8)
                }
                .contentShape(Rectangle())
                .background(PopoverDragArea())

                Button {
                    appState.isScreenshotPopoverPinned.toggle()
                } label: {
                    Image(systemName: appState.isScreenshotPopoverPinned ? "pin.fill" : "pin")
                        .font(.system(size: 11.5))
                        .foregroundStyle(appState.isScreenshotPopoverPinned ? .blue : .secondary)
                }
                .buttonStyle(.borderless)
                .help(appState.isScreenshotPopoverPinned ? "取消固定（点击外部自动关闭）" : "固定浮窗（点击外部不关闭）")

                Button {
                    appState.openScreenshotResultInMainWindow()
                } label: {
                    Image(systemName: "arrow.up.left.and.arrow.down.right")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.borderless)
                .help("在主翻译窗口中打开")

                Button {
                    appState.closeScreenshotPopover()
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.borderless)
                .help("关闭 (Esc)")
            }

            Divider()

            // Error banner if any
            if let err = appState.popoverErrorMessage {
                HStack(spacing: 8) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(.orange)
                    Text(err)
                        .font(.system(size: 12))
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer()
                    if appState.needsScreenPermission {
                        Button("去授权") {
                            appState.openScreenRecordingSettings()
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.mini)
                    }
                }
                .padding(8)
                .background(Color.orange.opacity(0.12))
                .clipShape(RoundedRectangle(cornerRadius: 8))
            }

            // Source text (OCR) or compact thumbnail (Vision Direct)
            if !appState.popoverSourceText.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("原文")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.secondary)
                        if let hint = appState.popoverStatusHint {
                            Text(hint)
                                .font(.system(size: 10.5))
                                .foregroundStyle(.blue)
                        }
                        Spacer()
                        Button(copiedSource ? "已复制" : "复制原文") {
                            appState.copyTextToPasteboard(appState.popoverSourceText)
                            copiedSource = true
                            DispatchQueue.main.asyncAfter(deadline: .now() + 1.4) {
                                copiedSource = false
                            }
                        }
                        .buttonStyle(.borderless)
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                    }

                    ScrollView {
                        Text(appState.popoverSourceText)
                            .font(.system(size: 12.5))
                            .foregroundStyle(.secondary)
                            .lineSpacing(3)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(8)
                    }
                    .frame(minHeight: 42, maxHeight: 115)
                    .background(Color(nsColor: .textBackgroundColor).opacity(0.7))
                    .clipShape(RoundedRectangle(cornerRadius: 7))
                    .overlay(
                        RoundedRectangle(cornerRadius: 7)
                            .stroke(Color.primary.opacity(0.08), lineWidth: 1)
                    )
                }
            } else if let preview = appState.popoverPreviewImage {
                HStack(spacing: 8) {
                    Image(nsImage: preview)
                        .resizable()
                        .aspectRatio(contentMode: .fit)
                        .frame(maxWidth: 110, maxHeight: 54)
                        .clipShape(RoundedRectangle(cornerRadius: 5))
                        .overlay(RoundedRectangle(cornerRadius: 5).stroke(Color.primary.opacity(0.12)))
                    VStack(alignment: .leading, spacing: 2) {
                        Text("截图区域")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.secondary)
                        if let hint = appState.popoverStatusHint {
                            Text(hint)
                                .font(.system(size: 11))
                                .foregroundStyle(.blue)
                        }
                    }
                    Spacer()
                }
            }

            // Translation output
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    Text("译文 (\(appState.popoverTargetLabel))")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.secondary)

                    if appState.popoverIsTranslating {
                        ProgressView()
                            .scaleEffect(0.5)
                            .frame(width: 12, height: 12)
                    }

                    Spacer()

                    if appState.popoverIsTranslating {
                        Button("停止") {
                            appState.cancelPopoverTranslation()
                        }
                        .buttonStyle(.borderless)
                        .font(.system(size: 11))
                    }

                    Button {
                        appState.copyTextToPasteboard(appState.popoverTranslatedText)
                        copiedTranslation = true
                        DispatchQueue.main.asyncAfter(deadline: .now() + 1.4) {
                            copiedTranslation = false
                        }
                    } label: {
                        Label(copiedTranslation ? "已复制" : "复制译文", systemImage: "doc.on.doc")
                            .font(.system(size: 11))
                    }
                    .buttonStyle(.borderless)
                    .disabled(appState.popoverTranslatedText.isEmpty)
                }

                ScrollView {
                    if appState.popoverTranslatedText.isEmpty {
                        Text(appState.popoverIsTranslating ? "正在翻译..." : "暂无译文")
                            .font(.system(size: 13))
                            .foregroundStyle(.tertiary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(9)
                    } else {
                        Text(appState.popoverTranslatedText)
                            .font(.system(size: 13.5))
                            .lineSpacing(4)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(9)
                    }
                }
                .frame(minHeight: 72, maxHeight: 190)
                .background(Color(nsColor: .controlBackgroundColor))
                .clipShape(RoundedRectangle(cornerRadius: 7))
                .overlay(
                    RoundedRectangle(cornerRadius: 7)
                        .stroke(Color.primary.opacity(0.1), lineWidth: 1)
                )
            }
        }
        .padding(12)
        .frame(width: 410)
        .background(Color(nsColor: .windowBackgroundColor))
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .overlay(
            RoundedRectangle(cornerRadius: 12)
                .stroke(Color.primary.opacity(0.14), lineWidth: 1)
        )
        .onExitCommand {
            appState.closeScreenshotPopover()
        }
    }
}

private struct PopoverDragArea: NSViewRepresentable {
    func makeNSView(context: Context) -> NSView {
        DragHostingView()
    }

    func updateNSView(_ nsView: NSView, context: Context) {}

    private final class DragHostingView: NSView {
        override var mouseDownCanMoveWindow: Bool { true }

        override func mouseDown(with event: NSEvent) {
            window?.performDrag(with: event)
        }
    }
}
