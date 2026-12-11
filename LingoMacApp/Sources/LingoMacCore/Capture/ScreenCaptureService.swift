import AppKit
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

public enum ScreenCaptureError: LocalizedError, Sendable {
    case permissionDenied
    case cancelled
    case captureFailed(String)
    case imageEncodingFailed

    public var errorDescription: String? {
        switch self {
        case .permissionDenied:
            return "无法截取屏幕内容。请在「系统设置 → 隐私与安全性 → 屏幕录制」中允许 LingoMac（若已勾选但覆盖更新过应用，请先选中 LingoMac 点「-」移除再重新添加）。"
        case .cancelled:
            return "已取消截图。"
        case .captureFailed(let detail):
            return "截图失败：\(detail)"
        case .imageEncodingFailed:
            return "截图图片压缩编码失败。"
        }
    }
}

public struct CapturedScreenshot: @unchecked Sendable {
    public var cgImage: CGImage
    public var width: Int
    public var height: Int

    public init(cgImage: CGImage) {
        self.cgImage = cgImage
        self.width = cgImage.width
        self.height = cgImage.height
    }

    public func makePreviewNSImage() -> NSImage {
        NSImage(cgImage: cgImage, size: NSSize(width: width, height: height))
    }

    /// Encodes to JPEG on demand via hardware-accelerated ImageIO, optionally downscaling to maxDimension.
    public func encodeJPEG(maxDimension: Int = 1280, quality: CGFloat = 0.82) throws -> Data {
        let targetImage: CGImage
        let maxSide = max(cgImage.width, cgImage.height)
        if maxDimension > 0 && maxSide > maxDimension {
            let scale = Double(maxDimension) / Double(maxSide)
            let newW = max(1, Int(Double(cgImage.width) * scale))
            let newH = max(1, Int(Double(cgImage.height) * scale))
            if let colorSpace = cgImage.colorSpace ?? CGColorSpace(name: CGColorSpace.sRGB),
               let ctx = CGContext(
                data: nil,
                width: newW,
                height: newH,
                bitsPerComponent: 8,
                bytesPerRow: 0,
                space: colorSpace,
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
               ) {
                ctx.interpolationQuality = .high
                ctx.draw(cgImage, in: CGRect(x: 0, y: 0, width: newW, height: newH))
                targetImage = ctx.makeImage() ?? cgImage
            } else {
                targetImage = cgImage
            }
        } else {
            targetImage = cgImage
        }

        let data = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(
            data as CFMutableData,
            UTType.jpeg.identifier as CFString,
            1,
            nil
        ) else {
            throw ScreenCaptureError.imageEncodingFailed
        }
        let options: [CFString: Any] = [
            kCGImageDestinationLossyCompressionQuality: quality
        ]
        CGImageDestinationAddImage(dest, targetImage, options as CFDictionary)
        guard CGImageDestinationFinalize(dest) else {
            throw ScreenCaptureError.imageEncodingFailed
        }
        return data as Data
    }
}

public final class ScreenCaptureService: Sendable {
    public init() {}

    public func hasScreenRecordingPermission() -> Bool {
        CGPreflightScreenCaptureAccess()
    }

    @discardableResult
    public func requestScreenRecordingPermission() -> Bool {
        CGRequestScreenCaptureAccess()
    }

    /// Launches native macOS interactive region capture (`screencapture -i -x`).
    public func captureInteractiveRegion(maxDimension: Int = 2400) async throws -> CapturedScreenshot {
        let tempURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("lingomac_capture_\(UUID().uuidString).png")

        defer {
            try? FileManager.default.removeItem(at: tempURL)
        }

        let (exitCode, stderrText): (Int32, String) = try await withCheckedThrowingContinuation { continuation in
            let process = Process()
            process.executableURL = URL(fileURLWithPath: "/usr/sbin/screencapture")
            // -i: interactive selection, -x: silent (no shutter sound)
            process.arguments = ["-i", "-x", tempURL.path]

            let stderrPipe = Pipe()
            process.standardError = stderrPipe

            process.terminationHandler = { proc in
                let errData = stderrPipe.fileHandleForReading.readDataToEndOfFile()
                let errStr = String(data: errData, encoding: .utf8)?
                    .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                continuation.resume(returning: (proc.terminationStatus, errStr))
            }

            do {
                try process.run()
            } catch {
                continuation.resume(throwing: ScreenCaptureError.captureFailed(error.localizedDescription))
            }
        }

        if exitCode != 0 {
            let lowerErr = stderrText.lowercased()
            if lowerErr.contains("could not create image") ||
                lowerErr.contains("not permitted") ||
                lowerErr.contains("permission") ||
                lowerErr.contains("denied") {
                throw ScreenCaptureError.permissionDenied
            }
            let detail = stderrText.isEmpty ? "screencapture 退出码 \(exitCode)" : stderrText
            throw ScreenCaptureError.captureFailed(detail)
        }

        guard FileManager.default.fileExists(atPath: tempURL.path),
              let rawData = try? Data(contentsOf: tempURL),
              !rawData.isEmpty else {
            throw ScreenCaptureError.cancelled
        }

        // Load from in-memory Data so the resulting CGImage never depends on the deleted temp file.
        return try Self.prepareImage(from: rawData, maxDimension: maxDimension)
    }

    public static func loadAndResizeImage(from fileURL: URL, maxDimension: Int = 1280) throws -> CapturedScreenshot {
        guard let source = CGImageSourceCreateWithURL(fileURL as CFURL, nil) else {
            throw ScreenCaptureError.cancelled
        }
        return try extractCGImage(from: source, maxDimension: maxDimension)
    }

    public static func prepareImage(from rawData: Data, maxDimension: Int = 1280) throws -> CapturedScreenshot {
        guard let source = CGImageSourceCreateWithData(rawData as CFData, nil) else {
            throw ScreenCaptureError.imageEncodingFailed
        }
        return try extractCGImage(from: source, maxDimension: maxDimension)
    }

    private static func extractCGImage(from source: CGImageSource, maxDimension: Int) throws -> CapturedScreenshot {
        let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any]
        let origWidth = (props?[kCGImagePropertyPixelWidth] as? Int) ?? 0
        let origHeight = (props?[kCGImagePropertyPixelHeight] as? Int) ?? 0
        let maxSide = max(origWidth, origHeight)

        let cgImage: CGImage?
        if maxDimension > 0 && maxSide > maxDimension {
            let options: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceShouldCacheImmediately: true,
                kCGImageSourceThumbnailMaxPixelSize: maxDimension
            ]
            cgImage = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
        } else {
            let options: [CFString: Any] = [
                kCGImageSourceShouldCacheImmediately: true
            ]
            cgImage = CGImageSourceCreateImageAtIndex(source, 0, options as CFDictionary)
        }

        guard let finalImage = cgImage else {
            throw ScreenCaptureError.imageEncodingFailed
        }
        return CapturedScreenshot(cgImage: finalImage)
    }
}
