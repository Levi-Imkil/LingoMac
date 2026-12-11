#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
OUT_DIR="$ROOT_DIR/build"
VERSION="${1:-1.0.4}"
ZIP_NAME="LingoMac-ChromeExtension-${VERSION}.zip"
ZIP_PATH="$OUT_DIR/$ZIP_NAME"
STAGE_DIR="$OUT_DIR/chrome_ext_staging"

echo "==> Packaging Chrome extension: $ZIP_PATH..."
rm -rf "$STAGE_DIR" "$ZIP_PATH"
mkdir -p "$STAGE_DIR/LingoMac-ChromeExtension"

rsync -a \
  --exclude 'tests' \
  --exclude '.DS_Store' \
  "$ROOT_DIR/ChromeExtension/" "$STAGE_DIR/LingoMac-ChromeExtension/"

(
  cd "$STAGE_DIR"
  zip -rq "$ZIP_PATH" "LingoMac-ChromeExtension"
)

rm -rf "$STAGE_DIR"

echo "==> Chrome extension archive ready: $ZIP_PATH"
ls -lh "$ZIP_PATH"
