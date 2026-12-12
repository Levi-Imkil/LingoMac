import AppKit
import SwiftUI

public struct LingoMacLogoBadge: View {
    public let size: CGFloat

    public init(size: CGFloat = 24) {
        self.size = size
    }

    public var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.24, style: .continuous)
                .fill(
                    LinearGradient(
                        colors: [
                            Color(red: 0.145, green: 0.388, blue: 0.922), // #2563EB
                            Color(red: 0.310, green: 0.275, blue: 0.898)  // #4F46E5
                        ],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    )
                )
            Text("译")
                .font(.system(size: size * 0.56, weight: .bold))
                .foregroundStyle(.white)
        }
        .frame(width: size, height: size)
    }
}

public enum LingoMacStatusIcon {
    @MainActor
    public static func makeMenuBarImage(hasUpdate: Bool) -> NSImage {
        let size = NSSize(width: 18, height: 18)
        let image = NSImage(size: size, flipped: false) { _ in
            let rect = NSRect(x: 1.5, y: 1.5, width: 15, height: 15)
            let path = NSBezierPath(roundedRect: rect, xRadius: 4, yRadius: 4)
            path.lineWidth = 1.25
            NSColor.labelColor.setStroke()
            path.stroke()

            let attrs: [NSAttributedString.Key: Any] = [
                .font: NSFont.systemFont(ofSize: 11.5, weight: .semibold),
                .foregroundColor: NSColor.labelColor
            ]
            let glyph = NSString(string: "译")
            let textSize = glyph.size(withAttributes: attrs)
            let textOrigin = NSPoint(
                x: (size.width - textSize.width) / 2,
                y: (size.height - textSize.height) / 2 - 0.5
            )
            glyph.draw(at: textOrigin, withAttributes: attrs)

            if hasUpdate {
                let dotRect = NSRect(x: 13.0, y: 13.0, width: 4.5, height: 4.5)
                NSColor.labelColor.setFill()
                NSBezierPath(ovalIn: dotRect).fill()
            }

            return true
        }
        image.isTemplate = true
        return image
    }
}
