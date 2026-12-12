#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PKG_DIR="$ROOT_DIR/LingoMacApp"
OUT_DIR="$ROOT_DIR/build"
APP_BUNDLE="$OUT_DIR/LingoMac.app"

echo "==> Building LingoMac (release)..."
cd "$PKG_DIR"
swift build -c release

BIN_PATH="$PKG_DIR/.build/release/LingoMac"
if [[ ! -f "$BIN_PATH" ]]; then
  echo "Error: compiled binary not found at $BIN_PATH" >&2
  exit 1
fi

echo "==> Generating AppIcon.icns..."
ICONSET_DIR="$OUT_DIR/AppIcon.iconset"
rm -rf "$ICONSET_DIR"
mkdir -p "$ICONSET_DIR"

swift - "$ICONSET_DIR/icon_512x512@2x.png" <<'SWIFT'
import AppKit
import Foundation

let outPath = CommandLine.arguments[1]
let size: CGFloat = 1024
let rep = NSBitmapImageRep(
    bitmapDataPlanes: nil,
    pixelsWide: Int(size),
    pixelsHigh: Int(size),
    bitsPerSample: 8,
    samplesPerPixel: 4,
    hasAlpha: true,
    isPlanar: false,
    colorSpaceName: .deviceRGB,
    bytesPerRow: 0,
    bitsPerPixel: 0
)!
rep.size = NSSize(width: size, height: size)

NSGraphicsContext.saveGraphicsState()
let ctx = NSGraphicsContext(bitmapImageRep: rep)!
NSGraphicsContext.current = ctx

let rect = NSRect(x: 0, y: 0, width: size, height: size)
let path = NSBezierPath(roundedRect: rect, xRadius: 225, yRadius: 225)
path.addClip()

let gradient = NSGradient(
    starting: NSColor(calibratedRed: 0.145, green: 0.388, blue: 0.922, alpha: 1.0), // #2563EB
    ending: NSColor(calibratedRed: 0.310, green: 0.275, blue: 0.898, alpha: 1.0)    // #4F46E5
)!
gradient.draw(in: rect, angle: -45)

let font = NSFont(name: "PingFangSC-Semibold", size: 580)
    ?? NSFont.systemFont(ofSize: 580, weight: .bold)
let attrs: [NSAttributedString.Key: Any] = [
    .font: font,
    .foregroundColor: NSColor.white
]
let glyph = NSString(string: "译")
let textSize = glyph.size(withAttributes: attrs)
let textOrigin = NSPoint(
    x: (size - textSize.width) / 2,
    y: (size - textSize.height) / 2 - 14
)
glyph.draw(at: textOrigin, withAttributes: attrs)

NSGraphicsContext.restoreGraphicsState()

let pngData = rep.representation(using: .png, properties: [:])!
try pngData.write(to: URL(fileURLWithPath: outPath))
SWIFT

BASE_PNG="$ICONSET_DIR/icon_512x512@2x.png"
sips -z 16 16     "$BASE_PNG" --out "$ICONSET_DIR/icon_16x16.png"      >/dev/null
sips -z 32 32     "$BASE_PNG" --out "$ICONSET_DIR/icon_16x16@2x.png"   >/dev/null
sips -z 32 32     "$BASE_PNG" --out "$ICONSET_DIR/icon_32x32.png"      >/dev/null
sips -z 64 64     "$BASE_PNG" --out "$ICONSET_DIR/icon_32x32@2x.png"   >/dev/null
sips -z 128 128   "$BASE_PNG" --out "$ICONSET_DIR/icon_128x128.png"    >/dev/null
sips -z 256 256   "$BASE_PNG" --out "$ICONSET_DIR/icon_128x128@2x.png" >/dev/null
sips -z 256 256   "$BASE_PNG" --out "$ICONSET_DIR/icon_256x256.png"    >/dev/null
sips -z 512 512   "$BASE_PNG" --out "$ICONSET_DIR/icon_256x256@2x.png" >/dev/null
sips -z 512 512   "$BASE_PNG" --out "$ICONSET_DIR/icon_512x512.png"    >/dev/null

ICNS_PATH="$OUT_DIR/AppIcon.icns"
iconutil -c icns "$ICONSET_DIR" -o "$ICNS_PATH"
rm -rf "$ICONSET_DIR"

echo "==> Assembling $APP_BUNDLE..."
rm -rf "$APP_BUNDLE"
mkdir -p "$APP_BUNDLE/Contents/MacOS"
mkdir -p "$APP_BUNDLE/Contents/Resources"

cp "$BIN_PATH" "$APP_BUNDLE/Contents/MacOS/LingoMac"
cp "$PKG_DIR/Resources/Info.plist" "$APP_BUNDLE/Contents/Info.plist"
cp "$ICNS_PATH" "$APP_BUNDLE/Contents/Resources/AppIcon.icns"
rm -f "$ICNS_PATH"
chmod +x "$APP_BUNDLE/Contents/MacOS/LingoMac"

SIGN_IDENTITY="${LINGOMAC_SIGN_IDENTITY:-}"
if [[ -z "$SIGN_IDENTITY" ]]; then
  if security find-identity -v -p codesigning 2>/dev/null | grep -q '"LingoMac Local Signing"'; then
    SIGN_IDENTITY="LingoMac Local Signing"
  fi
fi

if [[ -n "$SIGN_IDENTITY" ]]; then
  echo "==> Code signing with certificate: $SIGN_IDENTITY..."
  codesign --force --deep --sign "$SIGN_IDENTITY" --identifier com.lingomac.app "$APP_BUNDLE"
else
  echo "==> Ad-hoc code signing (tip: run ./scripts/setup_local_signing.sh once to keep macOS Screen Recording & Keychain permissions across updates)..."
  codesign --force --deep --sign - --identifier com.lingomac.app "$APP_BUNDLE"
fi

echo "==> Build complete: $APP_BUNDLE"
echo "    Run with: open \"$APP_BUNDLE\""
