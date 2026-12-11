#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
OUT_DIR="$ROOT_DIR/build"
APP_BUNDLE="$OUT_DIR/LingoMac.app"
VERSION="${1:-1.0.1}"
DMG_NAME="LingoMac-${VERSION}.dmg"
DMG_PATH="$OUT_DIR/$DMG_NAME"
STAGING_DIR="$OUT_DIR/dmg_staging"

# 1. Ensure latest LingoMac.app is built & signed
"$ROOT_DIR/scripts/build_app.sh"

# 2. Prepare clean DMG staging folder
echo "==> Preparing DMG staging directory..."
rm -rf "$STAGING_DIR" "$DMG_PATH"
mkdir -p "$STAGING_DIR"

cp -R "$APP_BUNDLE" "$STAGING_DIR/LingoMac.app"
ln -s /Applications "$STAGING_DIR/Applications"

# Include ChromeExtension (without unit tests) for convenient installation
mkdir -p "$STAGING_DIR/ChromeExtension"
rsync -a --exclude 'tests' "$ROOT_DIR/ChromeExtension/" "$STAGING_DIR/ChromeExtension/"

cat > "$STAGING_DIR/安装说明.txt" <<'TXT'
LingoMac 安装说明
================

1. 将 LingoMac.app 拖拽到右侧 Applications 文件夹完成安装。
2. 首次打开若 macOS 提示来自未识别开发者，请在「系统设置 → 隐私与安全性」底部点击「仍要打开」。
3. 启动 LingoMac 后，点击窗口右上角齿轮图标进入「设置 → 模型 API」配置大模型 API Key。
4. 快捷键：
   - ⌥ + Space ：唤起 / 隐藏翻译窗口
   - ⌥ + ⇧ + A ：框选截图翻译（首次使用需在「系统设置 → 隐私与安全性 → 屏幕录制」中授权）
5. 安装 Chrome 插件：
   - 打开 Chrome 访问 chrome://extensions 并开启「开发者模式」
   - 点击「加载已解压的扩展程序」，选择本安装包中的 ChromeExtension 文件夹
   - 将 LingoMac「设置 → Chrome 插件」中的配对密钥粘贴到插件弹窗中即可连接使用
TXT

# 3. Create compressed UDZO DMG image
echo "==> Creating DMG image: $DMG_PATH..."
hdiutil create \
  -volname "LingoMac" \
  -srcfolder "$STAGING_DIR" \
  -ov \
  -format UDZO \
  -imagekey zlib-level=9 \
  "$DMG_PATH"

rm -rf "$STAGING_DIR"

echo "==> Verifying DMG..."
hdiutil verify "$DMG_PATH"

echo "==> DMG ready: $DMG_PATH"
ls -lh "$DMG_PATH"
