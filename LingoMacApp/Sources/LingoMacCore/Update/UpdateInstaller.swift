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

    /// Spawns a detached shell helper that waits for the current LingoMac PID to exit,
    /// mounts the DMG silently, replaces the installed `.app` bundle via `ditto`,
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

        // All dynamic values are passed strictly via positional arguments ($1, $2, $3) — no interpolation.
        let scriptContent = """
        #!/bin/sh
        set -e
        DMG_PATH="$1"
        TARGET_APP="$2"
        OLD_PID="$3"
        MOUNT_DIR="/tmp/lingomac_mount_$$"

        cleanup() {
          if [ -d "$MOUNT_DIR" ]; then
            /usr/bin/hdiutil detach "$MOUNT_DIR" -force >/dev/null 2>&1 || true
            /bin/rmdir "$MOUNT_DIR" >/dev/null 2>&1 || true
          fi
          /bin/rm -f "$0" >/dev/null 2>&1 || true
        }
        trap cleanup EXIT

        # Wait up to 15 seconds for the running LingoMac process to terminate cleanly
        WAITED=0
        while /bin/kill -0 "$OLD_PID" >/dev/null 2>&1; do
          /bin/sleep 0.2
          WAITED=$((WAITED + 1))
          if [ "$WAITED" -ge 75 ]; then
            break
          fi
        done

        /bin/mkdir -p "$MOUNT_DIR"
        /usr/bin/hdiutil attach "$DMG_PATH" -nobrowse -readonly -mountpoint "$MOUNT_DIR" >/dev/null

        SRC_APP="$MOUNT_DIR/LingoMac.app"
        if [ ! -d "$SRC_APP" ]; then
          exit 1
        fi

        /bin/rm -rf "$TARGET_APP"
        /usr/bin/ditto "$SRC_APP" "$TARGET_APP"
        /usr/bin/xattr -dr com.apple.quarantine "$TARGET_APP" >/dev/null 2>&1 || true

        /usr/bin/hdiutil detach "$MOUNT_DIR" -force >/dev/null 2>&1 || true
        /bin/rmdir "$MOUNT_DIR" >/dev/null 2>&1 || true

        /usr/bin/open "$TARGET_APP"
        """

        do {
            try scriptContent.write(to: scriptURL, atomically: true, encoding: .utf8)
            try FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: scriptURL.path)

            let process = Process()
            process.executableURL = URL(fileURLWithPath: "/bin/sh")
            process.arguments = [
                scriptURL.path,
                dmgPath,
                targetAppURL.path,
                String(currentPID)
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
