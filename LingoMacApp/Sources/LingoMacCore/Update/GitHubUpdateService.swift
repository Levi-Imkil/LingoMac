import Foundation

public final class GitHubUpdateService: Sendable {
    private let session: URLSession

    public init(session: URLSession = .shared) {
        self.session = session
    }

    /// Pure scheduling decision helper for periodic auto-checks.
    public static func shouldAutoCheck(
        autoEnabled: Bool,
        interval: UpdateCheckInterval,
        lastCheckedAt: Date?,
        now: Date = Date()
    ) -> Bool {
        guard autoEnabled, let seconds = interval.timeInterval else {
            return false
        }
        guard let lastCheckedAt else {
            return true
        }
        return now.timeIntervalSince(lastCheckedAt) >= seconds
    }

    public static func normalizedRepository(_ raw: String) throws -> String {
        let trimmed = raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "https://github.com/", with: "")
            .replacingOccurrences(of: "http://github.com/", with: "")
            .replacingOccurrences(of: "git@github.com:", with: "")
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            .replacingOccurrences(of: ".git", with: "")

        let parts = trimmed.split(separator: "/")
        guard parts.count == 2,
              !parts[0].isEmpty,
              !parts[1].isEmpty,
              parts.allSatisfy({ $0.allSatisfy { c in c.isLetter || c.isNumber || c == "-" || c == "_" || c == "." } }) else {
            throw UpdateError.invalidRepository(raw)
        }
        return "\(parts[0])/\(parts[1])"
    }

    public static func isTrustedGitHubURL(_ url: URL) -> Bool {
        guard url.scheme?.lowercased() == "https", let host = url.host?.lowercased() else {
            return false
        }
        if host == "github.com" || host == "api.github.com" || host == "codeload.github.com" {
            return true
        }
        if host.hasSuffix(".githubusercontent.com") {
            return true
        }
        return false
    }

    public static func chromeExtensionDownloadURL(
        repository: String,
        version: String = AppVersion.currentString
    ) -> URL? {
        guard let repo = try? normalizedRepository(repository) else { return nil }
        var ver = version.trimmingCharacters(in: .whitespacesAndNewlines)
        if ver.hasPrefix("v") || ver.hasPrefix("V") {
            ver.removeFirst()
        }
        guard !ver.isEmpty else { return nil }
        return URL(string: "https://github.com/\(repo)/releases/download/v\(ver)/LingoMac-ChromeExtension-\(ver).zip")
    }

    public static func releaseTagURL(
        repository: String,
        version: String = AppVersion.currentString
    ) -> URL? {
        guard let repo = try? normalizedRepository(repository) else { return nil }
        var ver = version.trimmingCharacters(in: .whitespacesAndNewlines)
        if ver.hasPrefix("v") || ver.hasPrefix("V") {
            ver.removeFirst()
        }
        guard !ver.isEmpty else { return nil }
        return URL(string: "https://github.com/\(repo)/releases/tag/v\(ver)")
    }

    public func checkLatestVersion(
        repository: String,
        currentVersion: SemanticVersion = AppVersion.current
    ) async throws -> UpdateCheckOutcome {
        let repo = try Self.normalizedRepository(repository)

        // 1. Prefer GitHub Releases API
        guard let releaseURL = URL(string: "https://api.github.com/repos/\(repo)/releases/latest") else {
            throw UpdateError.invalidRepository(repository)
        }

        let (releaseData, releaseHTTP) = try await fetchJSON(from: releaseURL)

        if releaseHTTP.statusCode == 200 {
            if let info = Self.parseReleaseJSON(releaseData, repository: repo) {
                if info.version > currentVersion {
                    return .updateAvailable(info)
                }
                return .upToDate(latestVersion: info.version)
            }
        } else if releaseHTTP.statusCode != 404 {
            try Self.throwForHTTPError(releaseHTTP, data: releaseData)
        }

        // 2. Fallback to GitHub Tags API when no published Release exists yet (404)
        guard let tagsURL = URL(string: "https://api.github.com/repos/\(repo)/tags?per_page=20") else {
            throw UpdateError.invalidRepository(repository)
        }

        let (tagsData, tagsHTTP) = try await fetchJSON(from: tagsURL)
        if tagsHTTP.statusCode == 200 {
            if let info = Self.parseHighestTagJSON(tagsData, repository: repo) {
                if info.version > currentVersion {
                    return .updateAvailable(info)
                }
                return .upToDate(latestVersion: info.version)
            }
            return .upToDate(latestVersion: nil)
        }

        if tagsHTTP.statusCode == 404 {
            return .upToDate(latestVersion: nil)
        }
        try Self.throwForHTTPError(tagsHTTP, data: tagsData)
        return .upToDate(latestVersion: nil)
    }

    public static func parseReleaseJSON(_ data: Data, repository: String) -> UpdateReleaseInfo? {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tagName = json["tag_name"] as? String,
              let version = SemanticVersion(parsing: tagName) else {
            return nil
        }

        let htmlStr = (json["html_url"] as? String) ?? "https://github.com/\(repository)/releases/tag/\(tagName)"
        guard let htmlURL = URL(string: htmlStr), isTrustedGitHubURL(htmlURL) else {
            return nil
        }

        let title = (json["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let effectiveTitle = (title?.isEmpty == false) ? title! : "LingoMac \(tagName)"
        let body = (json["body"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""

        var publishedAt: Date?
        if let publishedStr = json["published_at"] as? String {
            publishedAt = ISO8601DateFormatter().date(from: publishedStr)
        }

        var dmgAssets: [ReleaseAsset] = []
        if let rawAssets = json["assets"] as? [[String: Any]] {
            for asset in rawAssets {
                guard let name = asset["name"] as? String,
                      name.lowercased().hasSuffix(".dmg"),
                      let urlStr = asset["browser_download_url"] as? String,
                      let url = URL(string: urlStr),
                      isTrustedGitHubURL(url) else {
                    continue
                }
                let size = (asset["size"] as? NSNumber)?.int64Value ?? 0
                dmgAssets.append(ReleaseAsset(name: name, downloadURL: url, sizeBytes: size))
            }
        }

        // Prefer arm64/universal DMG if multiple DMG assets are attached
        let preferredDMG = dmgAssets.first(where: {
            let lower = $0.name.lowercased()
            return lower.contains("arm64") || lower.contains("universal")
        }) ?? dmgAssets.first

        return UpdateReleaseInfo(
            tagName: tagName,
            version: version,
            title: effectiveTitle,
            releaseNotes: body.isEmpty ? "暂无详细更新日志，可点击下方按钮前往 GitHub Release 页面查看。" : body,
            htmlURL: htmlURL,
            publishedAt: publishedAt,
            dmgAsset: preferredDMG,
            source: .release
        )
    }

    public static func parseHighestTagJSON(_ data: Data, repository: String) -> UpdateReleaseInfo? {
        guard let list = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
            return nil
        }

        var best: (tag: String, version: SemanticVersion)?
        for entry in list {
            guard let name = entry["name"] as? String,
                  let version = SemanticVersion(parsing: name) else {
                continue
            }
            if best == nil || version > best!.version {
                best = (name, version)
            }
        }

        guard let winner = best,
              let htmlURL = URL(string: "https://github.com/\(repository)/releases/tag/\(winner.tag)"),
              isTrustedGitHubURL(htmlURL) else {
            return nil
        }

        return UpdateReleaseInfo(
            tagName: winner.tag,
            version: winner.version,
            title: "LingoMac \(winner.tag)",
            releaseNotes: "检测到新的 Git Tag（\(winner.tag)）。该版本暂未上传预编译 DMG 附件，请点击前往 GitHub 页面查看或拉取最新源码。",
            htmlURL: htmlURL,
            publishedAt: nil,
            dmgAsset: nil,
            source: .tag
        )
    }

    /// Downloads a verified GitHub `.dmg` asset into ~/Downloads with real-time progress reporting.
    public func downloadDMG(
        asset: ReleaseAsset,
        destinationDirectory: URL? = nil,
        onProgress: @escaping @Sendable (Double, Int64, Int64) -> Void
    ) async throws -> URL {
        guard Self.isTrustedGitHubURL(asset.downloadURL) else {
            throw UpdateError.untrustedDownloadURL(asset.downloadURL.absoluteString)
        }

        var request = URLRequest(url: asset.downloadURL)
        request.timeoutInterval = 300
        request.setValue("LingoMac/\(AppVersion.currentString)", forHTTPHeaderField: "User-Agent")

        let (bytes, response): (URLSession.AsyncBytes, URLResponse)
        do {
            (bytes, response) = try await session.bytes(for: request)
        } catch is CancellationError {
            throw UpdateError.cancelled
        } catch {
            throw UpdateError.networkError(error.localizedDescription)
        }

        guard let http = response as? HTTPURLResponse else {
            throw UpdateError.networkError("无效的下载响应")
        }
        guard (200...299).contains(http.statusCode) else {
            throw UpdateError.httpError(http.statusCode, "下载安装包失败")
        }
        if let finalURL = http.url, !Self.isTrustedGitHubURL(finalURL) {
            throw UpdateError.untrustedDownloadURL(finalURL.absoluteString)
        }

        let downloadsDir = destinationDirectory
            ?? FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory

        try? FileManager.default.createDirectory(at: downloadsDir, withIntermediateDirectories: true)

        let safeFileName = Self.sanitizedFilename(asset.name)
        let finalURL = Self.uniqueDestinationURL(in: downloadsDir, filename: safeFileName)
        let partURL = downloadsDir.appendingPathComponent(".\(safeFileName).\(UUID().uuidString).part")

        guard FileManager.default.createFile(atPath: partURL.path, contents: nil) else {
            throw UpdateError.fileWriteError("无法在下载目录创建临时文件")
        }

        let handle: FileHandle
        do {
            handle = try FileHandle(forWritingTo: partURL)
        } catch {
            try? FileManager.default.removeItem(at: partURL)
            throw UpdateError.fileWriteError(error.localizedDescription)
        }

        let expectedTotal = max(http.expectedContentLength, asset.sizeBytes)
        var downloaded: Int64 = 0
        var buffer = Data()
        buffer.reserveCapacity(65_536)
        var lastReportBytes: Int64 = 0

        do {
            for try await byte in bytes {
                try Task.checkCancellation()
                buffer.append(byte)
                downloaded += 1

                if buffer.count >= 65_536 {
                    try handle.write(contentsOf: buffer)
                    buffer.removeAll(keepingCapacity: true)
                    if downloaded - lastReportBytes >= 65_536 {
                        lastReportBytes = downloaded
                        let progress = expectedTotal > 0 ? min(1.0, Double(downloaded) / Double(expectedTotal)) : 0
                        onProgress(progress, downloaded, expectedTotal)
                    }
                }
            }
            if !buffer.isEmpty {
                try handle.write(contentsOf: buffer)
                buffer.removeAll()
            }
            try handle.close()

            try FileManager.default.moveItem(at: partURL, to: finalURL)
            onProgress(1.0, downloaded, max(expectedTotal, downloaded))
            return finalURL
        } catch is CancellationError {
            try? handle.close()
            try? FileManager.default.removeItem(at: partURL)
            throw UpdateError.cancelled
        } catch {
            try? handle.close()
            try? FileManager.default.removeItem(at: partURL)
            throw UpdateError.fileWriteError(error.localizedDescription)
        }
    }

    private func fetchJSON(from url: URL) async throws -> (Data, HTTPURLResponse) {
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.timeoutInterval = 20
        req.cachePolicy = .reloadIgnoringLocalCacheData
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("2022-11-28", forHTTPHeaderField: "X-GitHub-Api-Version")
        req.setValue("LingoMac/\(AppVersion.currentString)", forHTTPHeaderField: "User-Agent")

        let (data, response): (Data, URLResponse)
        do {
            (data, response) = try await session.data(for: req)
        } catch is CancellationError {
            throw UpdateError.cancelled
        } catch {
            throw UpdateError.networkError(error.localizedDescription)
        }

        guard let http = response as? HTTPURLResponse else {
            throw UpdateError.networkError("无效的 HTTP 响应")
        }
        return (data, http)
    }

    private static func throwForHTTPError(_ http: HTTPURLResponse, data: Data) throws {
        if http.statusCode == 403,
           http.value(forHTTPHeaderField: "X-RateLimit-Remaining") == "0" {
            throw UpdateError.rateLimited
        }
        let msg = extractAPIErrorMessage(from: data)
        throw UpdateError.httpError(http.statusCode, msg)
    }

    private static func sanitizedFilename(_ name: String) -> String {
        let base = URL(fileURLWithPath: name).lastPathComponent
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: ".-_"))
        let cleaned = base.unicodeScalars.map { allowed.contains($0) ? Character($0) : "_" }
        let result = String(cleaned)
        if result.isEmpty || result == "." || result == ".." {
            return "LingoMac-Update.dmg"
        }
        return result.lowercased().hasSuffix(".dmg") ? result : "\(result).dmg"
    }

    private static func uniqueDestinationURL(in dir: URL, filename: String) -> URL {
        let fm = FileManager.default
        let candidate = dir.appendingPathComponent(filename)
        if !fm.fileExists(atPath: candidate.path) {
            return candidate
        }
        let stem = candidate.deletingPathExtension().lastPathComponent
        let ext = candidate.pathExtension
        for index in 1...99 {
            let alt = dir.appendingPathComponent("\(stem)-\(index).\(ext)")
            if !fm.fileExists(atPath: alt.path) {
                return alt
            }
        }
        return dir.appendingPathComponent("\(stem)-\(UUID().uuidString.prefix(6)).\(ext)")
    }
}
