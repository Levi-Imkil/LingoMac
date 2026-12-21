# Security & Privacy Policy

## Credential & Data Handling
- **API Keys**: Stored locally in the macOS Keychain (`com.lingomac.app.apikeys`). Keys are never written to `settings.json`, `history.json`, or exposed over the local HTTP Bridge.
- **No Telemetry**: LingoMac sends translation inputs only to the LLM endpoints explicitly configured by the user.
- **Local History**: Translation history is stored locally under `~/Library/Application Support/LingoMac/history.json` and can be cleared anytime from the History tab.

## Local HTTP Bridge (`127.0.0.1`)
- Binds strictly to the IPv4 loopback address (`127.0.0.1`) and is not exposed to the LAN.
- Enforces **Bearer Pair Token** authentication (constant-time comparison) on all translation and configuration endpoints.
- Validates both `Origin` (only `chrome-extension://` and `moz-extension://` are allowed for browser requests) and `Host` (`127.0.0.1` / `localhost` / `[::1]`) to mitigate CSRF and DNS rebinding attacks.
- Chrome extension stores the Pair Token in `chrome.storage.local` (never synced to cloud accounts) and renders all translated output via `.textContent` inside isolated DOM / Shadow DOM nodes.

## App Transport Security (`NSAllowsArbitraryLoads`)
- `LingoMacApp/Resources/Info.plist` enables `NSAllowsArbitraryLoads` specifically so users can connect to self-hosted HTTP LLM gateways (such as Ollama, LM Studio, or vLLM over localhost, LAN, or Tailscale `100.64.0.0/10`).
- Cloud provider presets default to `https://`. Users should prefer HTTPS whenever connecting over untrusted networks.

## Android (`LingoAndroid`) Security & Privacy
- **API Keys (No Plaintext Fallback)**: Stored exclusively via **Android Keystore AES-256-GCM** (`setRandomizedEncryptionRequired(true)`) inside `MODE_PRIVATE` preferences. `KeystoreSecretStore` never falls back to plaintext Base64 on encryption failure (it rotates an invalidated key once and throws otherwise). Legacy entries without an IV delimiter are transparently migrated to AES-GCM on read.
- **No Automatic Cloud/D2D Backups**: `android:allowBackup="false"` and `res/xml/data_extraction_rules.xml` exclude `root`, `file`, and `sharedpref` domains from cloud backups and device-to-device transfers so `settings.json`, `history.json`, and encrypted key prefs are never exported automatically.
- **One-Time Capture Handoff & Immediate Wipe**: Screen captures handed from `ScreenCaptureService` to `MainActivity` or `QuickTranslateActivity` use an in-process single-use UUID token (`CaptureHandoffStore`) verified against canonical path boundaries (`cacheDir/captures/`) and image extensions (`.png`/`.jpg`/`.jpeg`), blocking arbitrary file reads from external intents and replay attacks. Temporary capture files are deleted immediately after reading into memory.
- **Minimal `FileProvider` & Receiver Hardening**: `res/xml/file_paths.xml` exposes only `cacheDir/updates/` for in-app APK installation (never `captures/`). `BootCompletedReceiver` requires `android.permission.RECEIVE_BOOT_COMPLETED`.
- **Trusted Update Downloads**: `GitHubUpdateService` enforces HTTPS and validates both initial and redirected URLs against official GitHub hosts (`github.com`, `api.github.com`, `codeload.github.com`, `*.githubusercontent.com`), sanitizing filenames against path traversal.
- **Cleartext Network Config (`network_security_config.xml`)**: Permits HTTP cleartext solely so users can connect to self-hosted Ollama / LAN / Tailscale (`100.64.0.0/10`) gateways. Cloud provider presets default to HTTPS/WSS.

## Reporting Vulnerabilities
If you discover a security issue, please avoid disclosing it publicly before a fix is available, and open a private security advisory on the repository.
