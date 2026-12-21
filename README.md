# LingoMac — macOS 原生大模型翻译软件 & Chrome 沉浸式翻译插件

LingoMac 是一款基于 **Swift / SwiftUI** 构建的轻量级 macOS 原生菜单栏大模型翻译软件，搭配零构建 **Chrome Manifest V3 插件**，提供统一配置与高效翻译体验。

## 核心功能

1. **多厂商大模型 API 接入**：内置 OpenAI、DeepSeek、Google Gemini（原生）、Anthropic Claude（原生）、OpenRouter、硅基流动、通义千问、Kimi、本地 Ollama 与自定义 OpenAI 兼容接口预设；API Key 安全存放于 macOS Keychain；支持多配置切换与一键连接测试。
2. **全局快捷键截图翻译**：任意应用中按下 `⌥ ⇧ A`（可自定义）框选屏幕区域，支持两种模式自由切换：
   - **多模态大模型直译（默认）**：自动压缩截图并直接调用视觉大模型（GPT-4o / Gemini / Claude 等）输出译文。
   - **系统 OCR + 文本模型翻译（备选）**：使用 Apple Vision 离线识别截图文字，再送入任意纯文本模型（如 DeepSeek / 本地模型）翻译。
3. **Chrome 沉浸式双语插件**：Mac 端内建仅监听 `127.0.0.1` 的本地 HTTP Bridge（带配对密钥 Token 与 Origin 白名单鉴权），插件无需重复配置 API Key：
   - **沉浸式双语对照**：智能过滤代码块与中文段落，结合 `IntersectionObserver` 视口优先批量翻译，支持 `⌥ + T` 一键切换/还原原文。
   - **划词翻译**：Shadow DOM 独立样式悬浮卡片 + 右键菜单翻译。
4. **直接输入文字翻译**：按下 `⌥ Space`（可自定义）呼出置顶悬浮窗，自动检测源语言，**默认将所有其他语言流式翻译为简体中文**（可选开启中文自动互译英文），内置本地 LRU 缓存与历史记录。

## 编译与打包 macOS 应用

环境要求：macOS 14+，已安装 Xcode Command Line Tools（无需完整 Xcode）。

```bash
chmod +x scripts/*.sh
# （可选，推荐执行一次）在本机创建固定自签名证书，后续覆盖更新不再重复询问屏幕录制与钥匙串权限
./scripts/setup_local_signing.sh

./scripts/build_app.sh
open build/LingoMac.app

# 打包为 DMG 安装镜像（仅包含 LingoMac.app）
./scripts/build_dmg.sh

# 单独打包 Chrome 扩展插件 ZIP（用于独立分发或上传 GitHub Release）
./scripts/build_chrome_zip.sh
```

> 首次使用快捷键截图翻译时，请在「系统设置 → 隐私与安全性 → 屏幕录制」中允许 `LingoMac`。

## 安装 Chrome 插件

1. 启动 `LingoMac.app`，打开 **设置 → Chrome 插件**，复制 **配对密钥 (Pair Token)**。
2. 在 Chrome 浏览器打开 `chrome://extensions`，开启右上角 **开发者模式**。
3. 点击 **加载已解压的扩展程序**，选择本项目的 `ChromeExtension/` 目录。
4. 点击浏览器工具栏中的 LingoMac 图标，粘贴配对密钥并点击 **保存并检测连接**。

## 运行单元测试

```bash
# Swift 核心引擎与本地 Bridge 测试
cd LingoMacApp && swift run LingoMacSelfTest

# Chrome 插件 DOM 提取与分批测试
cd ChromeExtension && node --test tests/extractor.test.mjs
```

## Android 客户端（`LingoAndroid/`）

同仓包含基于 **Kotlin / Jetpack Compose** 的 Android 原生翻译客户端（`:core` 核心引擎 + `:app` 界面与系统集成，`minSdk=26` / `targetSdk=35`）：

- **多厂商模型与源外文指定**：复用 OpenAI / Anthropic / Gemini 原生协议与 Tailscale/LAN 代理绕过；顶部支持 `自动检测外文 → 中文` 及 7 种具体源外文（如 `日本語 → 中文` 防纯汉字误判），右侧支持自定义 `中文 → 目标外文`。
- **多模态整图直译 & 分界线 OCR 分块连线**：多模态模式默认流式整图翻译（支持双指缩放与全屏看图），可一键切换「连线对照」；离线 OCR 引入横/竖视觉分界线检测、段落聚合与孤立数字/单字去噪，默认「仅选中连线」并在选中后平滑放大居中定位。
- **耳机同声传译 & 系统级集成**：支持 Gemini Live / OpenAI Realtime 双协议、耳机/扬声器自动路由、悬浮球一键无损截屏跳回翻译、下拉快捷磁贴、划词与分享翻译、折叠屏/宽屏自适应分栏及应用内 GitHub 更新检测。

```bash
cd LingoAndroid
# 运行核心引擎单元测试与 Debug 编译校验
./gradlew :core:test :app:compileDebugKotlin --no-daemon

# 构建 Debug 测试 APK
./gradlew :app:assembleDebug --no-daemon
```

## 安全与许可

- 安全与隐私架构说明请参见 [SECURITY.md](SECURITY.md)。
- 本项目基于 [MIT License](LICENSE) 开源，零第三方依赖（仅使用 macOS 系统原生框架与标准 Chrome Extension Manifest V3 API）。
