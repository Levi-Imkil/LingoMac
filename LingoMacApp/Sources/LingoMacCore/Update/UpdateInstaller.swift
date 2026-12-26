import Foundation

public enum UpdateInstallError: LocalizedError, Equatable, Sendable {
    case invalidDMG(String)
    case helperLaunchFailed(String)

    public var errorDescription: String? {
        switch self {
        case .invalidDMG(let path):
            return "未找到有效的 DMG 安装包：\(path)"
        case .helperLaunchFailed(let detail):
            return "启动自动安装进程失败：\(detail)"
        }
    }
}

public enum UpdateInstaller {
    /// Resolves the target `.app` installation path.
    /// Replaces in-place when currently running inside `/Applications`, otherwise defaults to `/Applications/LingoMac.app`.
    public static func resolveTargetAppURL(currentBundleURL: URL = Bundle.main.bundleURL) -> URL {
        let stdPath = currentBundleURL.standardizedFileURL.path
        if stdPath.hasPrefix("/Applications/") && stdPath.hasSuffix(".app") {
            return currentBundleURL.standardizedFileURL
        }
        return URL(fileURLWithPath: "/Applications/LingoMac.app")
    }

    /// The launcher supplies all four positional arguments. Only a validated bundle ID
    /// may appear in the script as the default for standalone use.
    public static func buildInstallScript(expectedBundleIdentifier: String = "com.lingomac.app") -> String {
        guard expectedBundleIdentifier.wholeMatch(of: /[A-Za-z0-9.-]+/) != nil else {
            return "#!/bin/sh\nexit 1"
        }
        return """
        #!/bin/sh
        set -e
        DMG_PATH="$1"
        TARGET_APP="$2"
        OLD_PID="$3"
        EXPECTED_BUNDLE_ID="${4:-\(expectedBundleIdentifier)}"
        STAGE_APP="${TARGET_APP}.staging.$$"
        BACKUP_APP="${TARGET_APP}.backup.$$"
        STAGE_CREATED=0
        BACKED_UP=0
        SWAPPED=0
        MOUNT_DIR=""

        unmount() {
          if [ -d "$MOUNT_DIR" ]; then
            /usr/bin/hdiutil detach "$MOUNT_DIR" -force >/dev/null 2>&1 || true
            /bin/rmdir "$MOUNT_DIR" >/dev/null 2>&1 || true
          fi
        }

        cleanup() {
          if [ "$SWAPPED" -ne 1 ]; then
            if [ "$BACKED_UP" -eq 1 ] && [ -d "$BACKUP_APP" ] && [ ! -d "$TARGET_APP" ]; then
              /bin/mv "$BACKUP_APP" "$TARGET_APP" || true
            fi
            if [ "$STAGE_CREATED" -eq 1 ]; then
              /bin/rm -rf "$STAGE_APP" || true
            fi
          fi
          unmount
          /bin/rm -f "$0" || true
        }
        trap cleanup EXIT

        WAITED=0
        while /bin/kill -0 "$OLD_PID" >/dev/null 2>&1; do
          [ "$WAITED" -lt 75 ] || exit 1
          /bin/sleep 0.2
          WAITED=$((WAITED + 1))
        done

        MOUNT_DIR="$(/usr/bin/mktemp -d /tmp/lingomac_mount.XXXXXXXX)"
        /usr/bin/hdiutil attach "$DMG_PATH" -nobrowse -readonly -mountpoint "$MOUNT_DIR" >/dev/null
        SRC_APP="$MOUNT_DIR/LingoMac.app"
        [ -d "$SRC_APP" ] && [ ! -L "$SRC_APP" ] || exit 1
        [ -f "$SRC_APP/Contents/Info.plist" ] || exit 1
        BUNDLE_ID="$(/usr/libexec/PlistBuddy -c "Print :CFBundleIdentifier" "$SRC_APP/Contents/Info.plist")"
        [ "$BUNDLE_ID" = "$EXPECTED_BUNDLE_ID" ] || exit 1
        [ -x "$SRC_APP/Contents/MacOS/LingoMac" ] || exit 1
        /usr/bin/codesign --verify --deep --strict "$SRC_APP"

        /bin/mkdir "$STAGE_APP"
        STAGE_CREATED=1
        /usr/bin/ditto "$SRC_APP" "$STAGE_APP"
        /usr/bin/codesign --verify --deep --strict "$STAGE_APP"
        /usr/bin/xattr -dr com.apple.quarantine "$STAGE_APP" >/dev/null 2>&1 || true

        [ ! -L "$TARGET_APP" ] || exit 1
        if [ -e "$TARGET_APP" ]; then
          [ -d "$TARGET_APP" ] || exit 1
          [ ! -e "$BACKUP_APP" ] && [ ! -L "$BACKUP_APP" ] || exit 1
          /bin/mv "$TARGET_APP" "$BACKUP_APP"
          BACKED_UP=1
        fi
        /bin/mv "$STAGE_APP" "$TARGET_APP"
        SWAPPED=1

        if [ "$BACKED_UP" -eq 1 ]; then
          /bin/rm -rf "$BACKUP_APP" || true
        fi
        unmount
        /usr/bin/open "$TARGET_APP"
        """
    }

    /// Spawns a detached shell helper that waits for the current LingoMac PID to exit,
    /// verifies and stages the new bundle, swaps it into place,
    /// unmounts the DMG, and relaunches the updated application.
    public static func launchDMGInstallerAndRelaunch(
        dmgURL: URL,
        currentPID: Int32 = ProcessInfo.processInfo.processIdentifier,
        currentBundleURL: URL = Bundle.main.bundleURL
    ) throws {
        let dmgPath = dmgURL.standardizedFileURL.path
        guard FileManager.default.fileExists(atPath: dmgPath),
              dmgPath.lowercased().hasSuffix(".dmg") else {
            throw UpdateInstallError.invalidDMG(dmgPath)
        }

        let targetAppURL = resolveTargetAppURL(currentBundleURL: currentBundleURL)
        let scriptURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("lingomac_updater_\(UUID().uuidString).sh")

        let expectedBundleIdentifier = "com.lingomac.app"
        let scriptContent = buildInstallScript(expectedBundleIdentifier: expectedBundleIdentifier)

        do {
            try scriptContent.write(to: scriptURL, atomically: true, encoding: .utf8)
            try FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: scriptURL.path)

            let process = Process()
            process.executableURL = URL(fileURLWithPath: "/bin/sh")
            process.arguments = [
                scriptURL.path,
                dmgPath,
                targetAppURL.path,
                String(currentPID),
                expectedBundleIdentifier
            ]
            process.standardInput = nil
            process.standardOutput = FileHandle.nullDevice
            process.standardError = FileHandle.nullDevice
            try process.run()
        } catch {
            try? FileManager.default.removeItem(at: scriptURL)
            throw UpdateInstallError.helperLaunchFailed(error.localizedDescription)
        }
    }
}
