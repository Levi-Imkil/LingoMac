import CoreGraphics
import Foundation
import ImageIO
import Vision

public enum VisionOCRError: LocalizedError, Sendable {
    case invalidImage
    case noTextDetected
    case recognitionFailed(String)

    public var errorDescription: String? {
        switch self {
        case .invalidImage:
            return "无法解析截图数据以进行 OCR 识别。"
        case .noTextDetected:
            return "截图中未识别到可读文字。"
        case .recognitionFailed(let detail):
            return "系统 OCR 识别失败：\(detail)"
        }
    }
}

public struct OCRResult: Equatable, Sendable {
    public var text: String
    public var elapsedMs: Int

    public init(text: String, elapsedMs: Int) {
        self.text = text
        self.elapsedMs = elapsedMs
    }
}

public final class VisionOCRService: Sendable {
    public init() {}

    /// Pre-warms Apple Vision's CoreML / Neural Engine OCR model on a background queue
    /// to eliminate the 1.5–3s cold-start delay on the first screenshot.
    public func warmup(preset: OCRLanguagePreset = .englishAndChinese) {
        DispatchQueue.global(qos: .utility).async {
            guard let colorSpace = CGColorSpace(name: CGColorSpace.sRGB),
                  let ctx = CGContext(
                    data: nil,
                    width: 64,
                    height: 32,
                    bitsPerComponent: 8,
                    bytesPerRow: 0,
                    space: colorSpace,
                    bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
                  ) else { return }
            ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
            ctx.fill(CGRect(x: 0, y: 0, width: 64, height: 32))
            guard let dummyImage = ctx.makeImage() else { return }

            let request = Self.makeRequest(preset: preset, usesLanguageCorrection: false) { _, _ in }
            let handler = VNImageRequestHandler(cgImage: dummyImage, options: [:])
            try? handler.perform([request])
        }
    }

    /// Directly recognizes text from a CGImage without any intermediate PNG/JPEG encode/decode overhead.
    public func recognizeText(
        from cgImage: CGImage,
        preset: OCRLanguagePreset = .englishAndChinese,
        usesLanguageCorrection: Bool = false
    ) async throws -> OCRResult {
        let start = DispatchTime.now()
        // Keep high resolution for OCR (up to 2400px) so small UI/code fonts remain crisp
        let targetImage = Self.downscaleForOCRIfNeeded(cgImage, maxDimension: 2400)

        let recognizedText: String = try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async {
                let request = Self.makeRequest(
                    preset: preset,
                    usesLanguageCorrection: usesLanguageCorrection
                ) { req, error in
                    if let error {
                        continuation.resume(throwing: VisionOCRError.recognitionFailed(error.localizedDescription))
                        return
                    }

                    guard let observations = req.results as? [VNRecognizedTextObservation], !observations.isEmpty else {
                        continuation.resume(throwing: VisionOCRError.noTextDetected)
                        return
                    }

                    let text = Self.assembleLines(from: observations)
                    if text.isEmpty {
                        continuation.resume(throwing: VisionOCRError.noTextDetected)
                    } else {
                        continuation.resume(returning: text)
                    }
                }

                let handler = VNImageRequestHandler(cgImage: targetImage, options: [:])
                do {
                    try handler.perform([request])
                } catch {
                    continuation.resume(throwing: VisionOCRError.recognitionFailed(error.localizedDescription))
                }
            }
        }

        let elapsedNs = DispatchTime.now().uptimeNanoseconds - start.uptimeNanoseconds
        let elapsedMs = max(1, Int(elapsedNs / 1_000_000))
        return OCRResult(text: recognizedText, elapsedMs: elapsedMs)
    }

    public func recognizeText(
        from imageData: Data,
        preset: OCRLanguagePreset = .englishAndChinese,
        usesLanguageCorrection: Bool = false
    ) async throws -> OCRResult {
        guard let source = CGImageSourceCreateWithData(imageData as CFData, nil),
              let cgImage = CGImageSourceCreateImageAtIndex(source, 0, nil) else {
            throw VisionOCRError.invalidImage
        }
        return try await recognizeText(
            from: cgImage,
            preset: preset,
            usesLanguageCorrection: usesLanguageCorrection
        )
    }

    private static func makeRequest(
        preset: OCRLanguagePreset,
        usesLanguageCorrection: Bool,
        completion: @escaping VNRequestCompletionHandler
    ) -> VNRecognizeTextRequest {
        let request = VNRecognizeTextRequest(completionHandler: completion)
        request.revision = VNRecognizeTextRequestRevision3
        request.recognitionLevel = preset.usesFastLevel ? .fast : .accurate
        request.usesLanguageCorrection = usesLanguageCorrection
        request.minimumTextHeight = 0.0
        request.automaticallyDetectsLanguage = preset.usesAutoDetect
        if !preset.usesAutoDetect {
            request.recognitionLanguages = preset.recognitionLanguages
        }
        return request
    }

    private static func assembleLines(from observations: [VNRecognizedTextObservation]) -> String {
        // Sort top-to-bottom (Vision origin is bottom-left, so descending Y), then left-to-right
        let sorted = observations.sorted { lhs, rhs in
            let yDiff = abs(lhs.boundingBox.midY - rhs.boundingBox.midY)
            let lineTolerance = max(0.015, min(lhs.boundingBox.height, rhs.boundingBox.height) * 0.5)
            if yDiff < lineTolerance {
                return lhs.boundingBox.minX < rhs.boundingBox.minX
            }
            return lhs.boundingBox.midY > rhs.boundingBox.midY
        }

        var outputLines: [String] = []
        var currentLine = ""
        var lastMidY: CGFloat?
        var lastHeight: CGFloat = 0.02

        for obs in sorted {
            guard let text = obs.topCandidates(1).first?.string.trimmingCharacters(in: .whitespaces),
                  !text.isEmpty else { continue }

            if let prevY = lastMidY {
                let tolerance = max(0.015, min(lastHeight, obs.boundingBox.height) * 0.5)
                if abs(obs.boundingBox.midY - prevY) < tolerance {
                    currentLine += currentLine.isEmpty ? text : " \(text)"
                } else {
                    if !currentLine.isEmpty { outputLines.append(currentLine) }
                    currentLine = text
                }
            } else {
                currentLine = text
            }
            lastMidY = obs.boundingBox.midY
            lastHeight = obs.boundingBox.height
        }
        if !currentLine.isEmpty {
            outputLines.append(currentLine)
        }
        return outputLines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func downscaleForOCRIfNeeded(_ image: CGImage, maxDimension: Int) -> CGImage {
        let maxSide = max(image.width, image.height)
        guard maxDimension > 0, maxSide > maxDimension else { return image }

        let scale = Double(maxDimension) / Double(maxSide)
        let newW = max(1, Int(Double(image.width) * scale))
        let newH = max(1, Int(Double(image.height) * scale))

        guard let colorSpace = image.colorSpace ?? CGColorSpace(name: CGColorSpace.sRGB),
              let ctx = CGContext(
                data: nil,
                width: newW,
                height: newH,
                bitsPerComponent: 8,
                bytesPerRow: 0,
                space: colorSpace,
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
              ) else {
            return image
        }
        ctx.interpolationQuality = .medium
        ctx.draw(image, in: CGRect(x: 0, y: 0, width: newW, height: newH))
        return ctx.makeImage() ?? image
    }
}
