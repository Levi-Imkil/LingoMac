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

## Reporting Vulnerabilities
If you discover a security issue, please avoid disclosing it publicly before a fix is available, and open a private security advisory on the repository.
