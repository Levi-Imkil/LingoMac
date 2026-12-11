(function (root) {
  class SelectionCardController {
    constructor() {
      this.host = null;
      this.shadow = null;
      this.badgeEl = null;
      this.cardEl = null;
      this.currentSelectionText = "";
      this.onRequestTranslate = null;
    }

    ensureHost() {
      if (this.host && document.documentElement.contains(this.host)) {
        return;
      }
      this.host = document.createElement("div");
      this.host.id = "lingomac-selection-host";
      this.host.dataset.lingomac = "1";
      this.shadow = this.host.attachShadow({ mode: "open" });
      this.shadow.innerHTML = `
        <style>
          :host {
            all: initial;
            position: fixed;
            z-index: 2147483647;
            top: 0;
            left: 0;
            pointer-events: none;
            font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", "Helvetica Neue", sans-serif;
          }
          .lm-badge {
            position: fixed;
            display: none;
            pointer-events: auto;
            align-items: center;
            gap: 4px;
            padding: 4px 9px;
            border-radius: 999px;
            background: #2563eb;
            color: #ffffff;
            font-size: 12px;
            font-weight: 600;
            box-shadow: 0 4px 14px rgba(15, 23, 42, 0.25);
            cursor: pointer;
            user-select: none;
            border: 1px solid rgba(255, 255, 255, 0.2);
          }
          .lm-badge:hover {
            background: #1d4ed8;
          }
          .lm-card {
            position: fixed;
            display: none;
            pointer-events: auto;
            width: 360px;
            max-width: calc(100vw - 24px);
            background: #ffffff;
            color: #0f172a;
            border-radius: 12px;
            box-shadow: 0 12px 36px rgba(15, 23, 42, 0.22);
            border: 1px solid rgba(15, 23, 42, 0.12);
            overflow: hidden;
            font-size: 13.5px;
            line-height: 1.55;
          }
          @media (prefers-color-scheme: dark) {
            .lm-card {
              background: #1e293b;
              color: #f1f5f9;
              border-color: rgba(148, 163, 184, 0.24);
            }
          }
          .lm-header {
            display: flex;
            align-items: center;
            justify-content: space-between;
            padding: 8px 12px;
            border-bottom: 1px solid rgba(148, 163, 184, 0.2);
            font-size: 12px;
            font-weight: 600;
          }
          .lm-title {
            display: flex;
            align-items: center;
            gap: 6px;
          }
          .lm-meta {
            font-size: 11px;
            font-weight: 400;
            opacity: 0.7;
          }
          .lm-actions {
            display: flex;
            align-items: center;
            gap: 6px;
          }
          .lm-btn {
            border: none;
            background: rgba(148, 163, 184, 0.18);
            color: inherit;
            border-radius: 6px;
            padding: 3px 8px;
            font-size: 11.5px;
            cursor: pointer;
          }
          .lm-btn:hover {
            background: rgba(148, 163, 184, 0.32);
          }
          .lm-body {
            padding: 12px;
            max-height: 280px;
            overflow-y: auto;
            white-space: pre-wrap;
            word-break: break-word;
          }
          .lm-error {
            color: #ef4444;
          }
          .lm-loading {
            opacity: 0.7;
          }
        </style>
        <div class="lm-badge" id="lm-badge">译 LingoMac</div>
        <div class="lm-card" id="lm-card">
          <div class="lm-header">
            <div class="lm-title">
              <span>LingoMac</span>
              <span class="lm-meta" id="lm-meta"></span>
            </div>
            <div class="lm-actions">
              <button class="lm-btn" id="lm-copy">复制</button>
              <button class="lm-btn" id="lm-close">✕</button>
            </div>
          </div>
          <div class="lm-body" id="lm-body"></div>
        </div>
      `;

      this.badgeEl = this.shadow.getElementById("lm-badge");
      this.cardEl = this.shadow.getElementById("lm-card");
      this.metaEl = this.shadow.getElementById("lm-meta");
      this.bodyEl = this.shadow.getElementById("lm-body");
      this.copyBtn = this.shadow.getElementById("lm-copy");
      this.closeBtn = this.shadow.getElementById("lm-close");

      this.badgeEl.addEventListener("mousedown", (e) => {
        e.preventDefault();
        e.stopPropagation();
      });

      this.badgeEl.addEventListener("click", (e) => {
        e.preventDefault();
        e.stopPropagation();
        const rect = this.badgeEl.getBoundingClientRect();
        this.hideBadge();
        if (this.onRequestTranslate && this.currentSelectionText) {
          this.onRequestTranslate(this.currentSelectionText, rect.left, rect.bottom + 6);
        }
      });

      this.copyBtn.addEventListener("click", async () => {
        const text = this.bodyEl.textContent || "";
        if (!text) return;
        try {
          await navigator.clipboard.writeText(text);
          this.copyBtn.textContent = "已复制";
          setTimeout(() => {
            this.copyBtn.textContent = "复制";
          }, 1400);
        } catch {}
      });

      this.closeBtn.addEventListener("click", () => this.hideAll());

      document.documentElement.appendChild(this.host);
    }

    showBadge(text, x, y) {
      this.ensureHost();
      this.currentSelectionText = text;
      const clampedX = Math.min(window.innerWidth - 110, Math.max(12, x));
      const clampedY = Math.min(window.innerHeight - 40, Math.max(12, y));
      this.badgeEl.style.left = `${clampedX}px`;
      this.badgeEl.style.top = `${clampedY}px`;
      this.badgeEl.style.display = "inline-flex";
    }

    hideBadge() {
      if (this.badgeEl) this.badgeEl.style.display = "none";
    }

    showCardLoading(x, y) {
      this.ensureHost();
      this.hideBadge();
      const clampedX = Math.min(window.innerWidth - 376, Math.max(12, x));
      const clampedY = Math.min(window.innerHeight - 180, Math.max(12, y));
      this.cardEl.style.left = `${clampedX}px`;
      this.cardEl.style.top = `${clampedY}px`;
      this.cardEl.style.display = "block";
      this.metaEl.textContent = "翻译中...";
      this.bodyEl.className = "lm-body lm-loading";
      this.bodyEl.textContent = "正在通过本机 LingoMac 翻译...";
    }

    showCardResult(translation, modelName, fromCache) {
      if (!this.cardEl) return;
      this.metaEl.textContent = [modelName, fromCache ? "缓存" : ""].filter(Boolean).join(" · ");
      this.bodyEl.className = "lm-body";
      this.bodyEl.textContent = translation;
    }

    showCardError(message) {
      if (!this.cardEl) return;
      this.metaEl.textContent = "错误";
      this.bodyEl.className = "lm-body lm-error";
      this.bodyEl.textContent = message;
    }

    hideAll() {
      this.hideBadge();
      if (this.cardEl) this.cardEl.style.display = "none";
    }

    containsEventTarget(target) {
      return this.host && (target === this.host || this.host.contains(target));
    }
  }

  root.LingoMacSelectionCard = SelectionCardController;
})(typeof globalThis !== "undefined" ? globalThis : this);
