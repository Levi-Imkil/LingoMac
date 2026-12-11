import LingoMacCore
import SwiftUI

public struct HistoryView: View {
    @ObservedObject var appState: AppState

    public init(appState: AppState) {
        self.appState = appState
    }

    public var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("最近翻译记录 (\(appState.history.count))")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                Spacer()
                if !appState.history.isEmpty {
                    Button("清空历史", role: .destructive) {
                        appState.clearHistory()
                    }
                    .font(.system(size: 11.5))
                    .buttonStyle(.borderless)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)

            Divider()

            if appState.history.isEmpty {
                VStack(spacing: 8) {
                    Image(systemName: "clock.arrow.circlepath")
                        .font(.system(size: 28))
                        .foregroundStyle(.tertiary)
                    Text("暂无翻译记录")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                List(appState.history) { item in
                    VStack(alignment: .leading, spacing: 5) {
                        HStack {
                            Text(kindLabel(item.kind))
                                .font(.system(size: 10, weight: .medium))
                                .padding(.horizontal, 5)
                                .padding(.vertical, 1)
                                .background(Color.blue.opacity(0.1))
                                .foregroundStyle(.blue)
                                .clipShape(RoundedRectangle(cornerRadius: 4))

                            Text("→ \(item.targetLang.displayName)")
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)

                            Text(item.modelName)
                                .font(.system(size: 10.5, design: .monospaced))
                                .foregroundStyle(.tertiary)

                            Spacer()

                            Text(item.timestamp, style: .time)
                                .font(.system(size: 10.5))
                                .foregroundStyle(.tertiary)
                        }

                        Text(item.sourceText)
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                            .lineLimit(2)

                        Text(item.translatedText)
                            .font(.system(size: 13))
                            .lineLimit(3)

                        HStack {
                            Button("载入编辑") {
                                appState.loadHistoryItem(item)
                            }
                            .buttonStyle(.borderless)
                            .font(.system(size: 11))

                            Button("复制译文") {
                                appState.copyTextToPasteboard(item.translatedText)
                            }
                            .buttonStyle(.borderless)
                            .font(.system(size: 11))
                        }
                        .padding(.top, 2)
                    }
                    .padding(.vertical, 4)
                }
                .listStyle(.inset)
            }
        }
    }

    private func kindLabel(_ kind: TranslationEntryKind) -> String {
        switch kind {
        case .text: return "文本"
        case .screenshotVision: return "截图直译"
        case .screenshotOCR: return "截图OCR"
        case .chromePage: return "网页"
        case .chromeSelection: return "划词"
        }
    }
}
