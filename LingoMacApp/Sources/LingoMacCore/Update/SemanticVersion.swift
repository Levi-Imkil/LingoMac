import Foundation

public struct SemanticVersion: Comparable, Equatable, Hashable, Codable, CustomStringConvertible, Sendable {
    public let major: Int
    public let minor: Int
    public let patch: Int
    public let preRelease: String?

    public init(major: Int, minor: Int, patch: Int = 0, preRelease: String? = nil) {
        self.major = max(0, major)
        self.minor = max(0, minor)
        self.patch = max(0, patch)
        let trimmedPre = preRelease?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.preRelease = (trimmedPre?.isEmpty == false) ? trimmedPre : nil
    }

    public init?(parsing raw: String) {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("v") || s.hasPrefix("V") {
            s.removeFirst()
        }
        // Strip build metadata (+...)
        if let plusIdx = s.firstIndex(of: "+") {
            s = String(s[..<plusIdx])
        }

        let corePart: String
        let prePart: String?
        if let dashIdx = s.firstIndex(of: "-") {
            corePart = String(s[..<dashIdx])
            let afterDash = String(s[s.index(after: dashIdx)...])
            prePart = afterDash.isEmpty ? nil : afterDash
        } else {
            corePart = s
            prePart = nil
        }

        let comps = corePart.split(separator: ".", omittingEmptySubsequences: false)
        guard comps.count >= 2 && comps.count <= 3 else { return nil }
        guard let maj = Int(comps[0]), maj >= 0,
              let min = Int(comps[1]), min >= 0 else {
            return nil
        }
        let pat: Int
        if comps.count == 3 {
            guard let p = Int(comps[2]), p >= 0 else { return nil }
            pat = p
        } else {
            pat = 0
        }

        self.init(major: maj, minor: min, patch: pat, preRelease: prePart)
    }

    public var description: String {
        if let pre = preRelease {
            return "\(major).\(minor).\(patch)-\(pre)"
        }
        return "\(major).\(minor).\(patch)"
    }

    public static func < (lhs: SemanticVersion, rhs: SemanticVersion) -> Bool {
        if lhs.major != rhs.major { return lhs.major < rhs.major }
        if lhs.minor != rhs.minor { return lhs.minor < rhs.minor }
        if lhs.patch != rhs.patch { return lhs.patch < rhs.patch }

        switch (lhs.preRelease, rhs.preRelease) {
        case (nil, nil):
            return false
        case (nil, .some):
            // Stable release > pre-release of the same version
            return false
        case (.some, nil):
            // Pre-release < stable release of the same version
            return true
        case (.some(let lPre), .some(let rPre)):
            return comparePreRelease(lPre, rPre)
        }
    }

    private static func comparePreRelease(_ lhs: String, _ rhs: String) -> Bool {
        let lParts = lhs.split(separator: ".").map(String.init)
        let rParts = rhs.split(separator: ".").map(String.init)
        let count = max(lParts.count, rParts.count)
        for i in 0..<count {
            if i >= lParts.count { return true }
            if i >= rParts.count { return false }
            let l = lParts[i]
            let r = rParts[i]
            if l == r { continue }
            if let li = Int(l), let ri = Int(r) {
                return li < ri
            }
            return l < r
        }
        return false
    }
}

public enum AppVersion {
    public static let fallbackVersionString = "1.0.4"

    public static var currentString: String {
        if let bundleVer = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String,
           !bundleVer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return bundleVer
        }
        return fallbackVersionString
    }

    public static var current: SemanticVersion {
        SemanticVersion(parsing: currentString) ?? SemanticVersion(major: 1, minor: 0, patch: 4)
    }
}
