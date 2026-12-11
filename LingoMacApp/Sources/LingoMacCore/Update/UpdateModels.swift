import Foundation

public enum UpdateCheckInterval: String, Codable, CaseIterable, Identifiable, Sendable {
    case every6Hours = "every_6_hours"
    case daily = "daily"
    case weekly = "weekly"
    case manualOnly = "manual_only"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .every6Hours: return "每 6 小时"
        case .daily: return "每天一次（推荐）"
        case .weekly: return "每周一次"
        case .manualOnly: return "仅手动检查"
        }
    }

    public var timeInterval: TimeInterval? {
        switch self {
        case .every6Hours: return 6 * 3600
        case .daily: return 24 * 3600
        case .weekly: return 7 * 24 * 3600
        case .manualOnly: return nil
        }
    }
}

public enum ReleaseSource: String, Equatable, Sendable {
    case release
    case tag

    public var displayName: String {
        switch self {
        case .release: return "GitHub Release"
        case .tag: return "Git Tag"
        }
    }
}

public struct ReleaseAsset: Equatable, Sendable {
    public var name: String
    public var downloadURL: URL
    public var sizeBytes: Int64

    public init(name: String, downloadURL: URL, sizeBytes: Int64) {
        self.name = name
        self.downloadURL = downloadURL
        self.sizeBytes = sizeBytes
    }
}

public struct UpdateReleaseInfo: Equatable, Sendable {
    public var tagName: String
    public var version: SemanticVersion
    public var title: String
    public var releaseNotes: String
    public var htmlURL: URL
    public var publishedAt: Date?
    public var dmgAsset: ReleaseAsset?
    public var source: ReleaseSource

    public init(
        tagName: String,
        version: SemanticVersion,
        title: String,
        releaseNotes: String,
        htmlURL: URL,
        publishedAt: Date? = nil,
        dmgAsset: ReleaseAsset? = nil,
        source: ReleaseSource = .release
    ) {
        self.tagName = tagName
        self.version = version
        self.title = title
        self.releaseNotes = releaseNotes
        self.htmlURL = htmlURL
        self.publishedAt = publishedAt
        self.dmgAsset = dmgAsset
        self.source = source
    }
}

public enum UpdateCheckOutcome: Equatable, Sendable {
    case upToDate(latestVersion: SemanticVersion?)
    case updateAvailable(UpdateReleaseInfo)
}

public enum UpdateCheckState: Equatable, Sendable {
    case idle
    case checking
    case upToDate(checkedAt: Date)
    case available(UpdateReleaseInfo)
    case downloading(UpdateReleaseInfo, progress: Double, downloadedBytes: Int64, totalBytes: Int64)
    case downloaded(UpdateReleaseInfo, localURL: URL)
    case failed(String)

    public var availableRelease: UpdateReleaseInfo? {
        switch self {
        case .available(let info),
             .downloading(let info, _, _, _),
             .downloaded(let info, _):
            return info
        default:
            return nil
        }
    }
}

public enum UpdateError: LocalizedError, Equatable, Sendable {
    case invalidRepository(String)
    case rateLimited
    case httpError(Int, String)
    case untrustedDownloadURL(String)
    case networkError(String)
    case fileWriteError(String)
    case cancelled

    public var errorDescription: String? {
        switch self {
        case .invalidRepository(let repo):
            return "GitHub 仓库格式无效：「\(repo)」，请使用 owner/repo 格式（例如 Levi-Imkil/LingoMac）。"
        case .rateLimited:
            return "GitHub API 匿名查询频率已达上限（每小时 60 次），请稍后再试。"
        case .httpError(let code, let detail):
            return "检查更新失败 (HTTP \(code))：\(detail)"
        case .untrustedDownloadURL(let url):
            return "出于安全限制，已阻止非 GitHub 官方域名的下载链接：\(url)"
        case .networkError(let detail):
            return "检查更新网络异常：\(detail)"
        case .fileWriteError(let detail):
            return "保存更新包失败：\(detail)"
        case .cancelled:
            return "已取消下载更新。"
        }
    }
}
