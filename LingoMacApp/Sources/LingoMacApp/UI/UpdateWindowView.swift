import AppKit
import LingoMacCore
import SwiftUI

public struct UpdateWindowView: View {
    @ObservedObject var appState: AppState

    public init(appState: AppState) {
        self.appState = appState
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            switch appState.updateState {
            case .idle:
                statusPlaceholder(
                    icon: "arrow.triangle.2.circlepath",
                    iconColor: .blue,
                    title: "检查 LingoMac 更新",
                    subtitle: "当前版本：v\(AppVersion.currentString)（仓库：\(appState.settings.updateRepository)）",
                    showCheckButton: true
                )

            case .checking:
                VStack(spacing: 12) {
                    ProgressView()
                        .scaleEffect(0.95)
                    Text("正在检查 GitHub 最新版本...")
                        .font(.system(size: 13.5, weight: .medium))
                    Text(appState.settings.updateRepository)
                        .font(.system(size: 11.5, design: .monospaced))
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)

            case .upToDate(let checkedAt):
                statusPlaceholder(
                    icon: "checkmark.seal.fill",
                    iconColor: .green,
                    title: "当前已是最新版本 (v\(AppVersion.currentString))",
                    subtitle: "上次检查：\(formatDate(checkedAt))",
                    showCheckButton: true
                )

            case .failed(let message):
                statusPlaceholder(
                    icon: "exclamationmark.triangle.fill",
                    iconColor: .orange,
                    title: "检查更新失败",
                    subtitle: message,
                    showCheckButton: true
                )

            case .available(let info):
                releaseDetailContent(info: info, downloadProgress: nil, downloadedURL: nil)

            case .downloading(let info, let progress, let downloaded, let total):
                releaseDetailContent(
                    info: info,
                    downloadProgress: (progress, downloaded, total),
                    downloadedURL: nil
                )

            case .downloaded(let info, let localURL):
                releaseDetailContent(info: info, downloadProgress: nil, downloadedURL: localURL)
            }
        }
        .padding(18)
        .frame(minWidth: 460, minHeight: 340)
    }

    private func releaseDetailContent(
        info: UpdateReleaseInfo,
        downloadProgress: (progress: Double, downloaded: Int64, total: Int64)?,
        downloadedURL: URL?
    ) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: "sparkles.rectangle.stack.fill")
                    .font(.system(size: 30))
                    .foregroundStyle(.blue)

                VStack(alignment: .leading, spacing: 4) {
                    Text(info.title)
                        .font(.system(size: 16, weight: .semibold))

                    HStack(spacing: 8) {
                        Text("v\(AppVersion.currentString) → \(info.tagName)")
                            .font(.system(size: 12, weight: .medium, design: .monospaced))
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Color.blue.opacity(0.12))
                            .foregroundStyle(.blue)
                            .clipShape(Capsule())

                        Text(info.source.displayName)
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)

                        if let date = info.publishedAt {
                            Text(formatDate(date))
                                .font(.system(size: 11))
                                .foregroundStyle(.tertiary)
                        }
                    }
                }
                Spacer()
            }

            Divider()

            Text("更新说明")
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(.secondary)

            ScrollView {
                Text(info.releaseNotes)
                    .font(.system(size: 13))
                    .lineSpacing(4)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(10)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color(nsColor: .controlBackgroundColor))
            .clipShape(RoundedRectangle(cornerRadius: 8))
            .overlay(
                RoundedRectangle(cornerRadius: 8)
                    .stroke(Color.primary.opacity(0.1), lineWidth: 1)
            )

            if let dl = downloadProgress {
                VStack(alignment: .leading, spacing: 6) {
                    ProgressView(value: dl.total > 0 ? dl.progress : nil)
                    HStack {
                        Text(formatProgress(downloaded: dl.downloaded, total: dl.total, progress: dl.progress))
                            .font(.system(size: 11.5, design: .monospaced))
                            .foregroundStyle(.secondary)
                        Spacer()
                        Button("取消下载") {
                            appState.cancelUpdateDownload()
                        }
                        .controlSize(.small)
                    }
                }
            } else if let localURL = downloadedURL {
                HStack(spacing: 8) {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                    Text("已下载：\(localURL.lastPathComponent)")
                        .font(.system(size: 12))
                        .lineLimit(1)
                    Spacer()
                    Button("打开 DMG 并退出") {
                        appState.openDownloadedDMGAndQuit(localURL)
                    }
                    .buttonStyle(.bordered)
                    Button("一键安装并重启") {
                        appState.installDownloadedDMG(localURL)
                    }
                    .buttonStyle(.borderedProminent)
                }
            } else {
                HStack(spacing: 10) {
                    Button("忽略此版本") {
                        appState.ignoreUpdate(info)
                    }
                    .buttonStyle(.bordered)

                    Spacer()

                    Button("前往 GitHub 页面") {
                        appState.openReleasePage(info)
                    }
                    .buttonStyle(.bordered)

                    if let asset = info.dmgAsset {
                        Button {
                            appState.downloadUpdate(info)
                        } label: {
                            let sizeHint = asset.sizeBytes > 0 ? " (\(formatBytes(asset.sizeBytes)))" : ""
                            Label("下载更新包\(sizeHint)", systemImage: "arrow.down.circle.fill")
                        }
                        .buttonStyle(.borderedProminent)
                    }
                }
            }
        }
    }

    private func statusPlaceholder(
        icon: String,
        iconColor: Color,
        title: String,
        subtitle: String,
        showCheckButton: Bool
    ) -> some View {
        VStack(spacing: 12) {
            Image(systemName: icon)
                .font(.system(size: 36))
                .foregroundStyle(iconColor)
            Text(title)
                .font(.system(size: 15, weight: .semibold))
            Text(subtitle)
                .font(.system(size: 12.5))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .textSelection(.enabled)
                .padding(.horizontal, 16)

            if showCheckButton {
                Button("重新检查更新") {
                    appState.checkForUpdates(manual: true)
                }
                .buttonStyle(.borderedProminent)
                .padding(.top, 4)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func formatDate(_ date: Date) -> String {
        let fmt = DateFormatter()
        fmt.dateFormat = "yyyy-MM-dd HH:mm"
        return fmt.string(from: date)
    }

    private func formatBytes(_ bytes: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
    }

    private func formatProgress(downloaded: Int64, total: Int64, progress: Double) -> String {
        let dlStr = formatBytes(downloaded)
        if total > 0 {
            let pct = Int((progress * 100).rounded())
            return "正在下载 DMG：\(pct)%（\(dlStr) / \(formatBytes(total))）"
        }
        return "正在下载 DMG：已下载 \(dlStr)"
    }
}
