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

python3 - "$ICONSET_DIR/icon_512x512@2x.png" <<'PY'
import sys, struct, zlib

size = 1024
path = sys.argv[1]
raw = bytearray()
r_rad = size * 0.22
for y in range(size):
    raw.append(0)
    ny = y / size
    for x in range(size):
        dx = max(r_rad - x, 0, x - (size - 1 - r_rad))
        dy = max(r_rad - y, 0, y - (size - 1 - r_rad))
        if (dx*dx + dy*dy) > (r_rad*r_rad + 0.5):
            raw.extend((0, 0, 0, 0))
            continue
        nx = x / size
        t = (nx + ny) * 0.5
        r = int(37 + (79 - 37) * t)
        g = int(99 + (70 - 99) * t)
        b = int(235 + (229 - 235) * t)
        # Clean geometric "L" + translation bars glyph
        is_white = (
            (0.22 <= nx <= 0.34 and 0.22 <= ny <= 0.78) or
            (0.22 <= nx <= 0.62 and 0.66 <= ny <= 0.78) or
            (0.45 <= nx <= 0.78 and 0.26 <= ny <= 0.35) or
            (0.45 <= nx <= 0.72 and 0.44 <= ny <= 0.53)
        )
        if is_white:
            raw.extend((255, 255, 255, 255))
        else:
            raw.extend((r, g, b, 255))

def chunk(tag, data):
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff)

ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 6)) + chunk(b"IEND", b"")
with open(path, "wb") as f:
    f.write(png)
PY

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
