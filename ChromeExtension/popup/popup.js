const statusDot = document.getElementById("status-dot");
const statusText = document.getElementById("status-text");
const togglePageBtn = document.getElementById("toggle-page-btn");
const targetLangSelect = document.getElementById("target-lang");
const selectionCheckbox = document.getElementById("selection-enabled");
const portInput = document.getElementById("bridge-port");
const tokenInput = document.getElementById("bridge-token");
const saveBridgeBtn = document.getElementById("save-bridge-btn");
const feedbackEl = document.getElementById("feedback");
const batchInfoEl = document.getElementById("batch-info");

let currentTabID = null;
let pageTranslated = false;

function setFeedback(text, kind = "") {
  feedbackEl.textContent = text;
  feedbackEl.className = `feedback ${kind}`.trim();
}

function updateToggleButton() {
  if (pageTranslated) {
    togglePageBtn.textContent = "恢复原文（隐藏双语译文）";
    togglePageBtn.classList.add("active");
  } else {
    togglePageBtn.textContent = "翻译当前页面（沉浸式双语）";
    togglePageBtn.classList.remove("active");
  }
}

async function checkBridgeHealth() {
  statusDot.className = "dot";
  statusText.textContent = "检测中...";

  chrome.runtime.sendMessage({ type: "CHECK_HEALTH" }, (resp) => {
    if (resp && resp.ok && resp.data) {
      if (resp.data.authenticated) {
        statusDot.className = "dot ok";
        statusText.textContent = resp.data.activeModel || "已连接";
        setFeedback(`已连接本机 LingoMac (${resp.data.activeProfileName || resp.data.activeModel || "就绪"})`, "ok");
        if (batchInfoEl && resp.data.webBatchConcurrency) {
          const itemsLabel = resp.data.webBatchMaxItems === 1 ? "1 段直译" : `${resp.data.webBatchMaxItems} 段`;
          batchInfoEl.textContent = `并发 ${resp.data.webBatchConcurrency} 路 · 每批 ≤ ${itemsLabel} / ${resp.data.webBatchMaxChars} 字（可在 Mac 设置修改）`;
        }
      } else {
        statusDot.className = "dot warn";
        statusText.textContent = "需配对密钥";
        setFeedback("已检测到 LingoMac，请粘贴设置中的配对密钥 (Pair Token)。", "err");
      }
    } else {
      statusDot.className = "dot err";
      statusText.textContent = "未连接";
      setFeedback("未检测到本机 LingoMac，请先启动 Mac 应用并确认端口一致。", "err");
    }
  });
}

async function init() {
  chrome.runtime.sendMessage({ type: "GET_CONFIG" }, (resp) => {
    if (resp && resp.ok && resp.data) {
      targetLangSelect.value = resp.data.targetLang || "zh-Hans";
      selectionCheckbox.checked = resp.data.selectionEnabled !== false;
      portInput.value = resp.data.port || 24680;
      tokenInput.value = resp.data.token || "";
    }
    checkBridgeHealth();
  });

  const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  if (tab && tab.id) {
    currentTabID = tab.id;
    chrome.tabs.sendMessage(tab.id, { type: "GET_PAGE_STATUS" }, (resp) => {
      if (!chrome.runtime.lastError && resp) {
        pageTranslated = !!resp.isPageTranslated;
        updateToggleButton();
      }
    });
  }
}

togglePageBtn.addEventListener("click", () => {
  if (!currentTabID) return;
  chrome.tabs.sendMessage(
    currentTabID,
    {
      type: "TOGGLE_PAGE_TRANSLATION",
      targetLang: targetLangSelect.value
    },
    (resp) => {
      if (chrome.runtime.lastError) {
        setFeedback("当前页面不支持注入翻译（如 chrome:// 系统页面）。", "err");
        return;
      }
      if (resp) {
        pageTranslated = !!resp.isPageTranslated;
        updateToggleButton();
        if (pageTranslated) {
          setFeedback(`已开始双语翻译（检测到 ${resp.count || 0} 个段落）`, "ok");
        } else {
          setFeedback("已恢复网页原文", "");
        }
      }
    }
  );
});

targetLangSelect.addEventListener("change", () => {
  chrome.runtime.sendMessage({
    type: "SAVE_CONFIG",
    config: { targetLang: targetLangSelect.value }
  });
});

selectionCheckbox.addEventListener("change", () => {
  chrome.runtime.sendMessage({
    type: "SAVE_CONFIG",
    config: { selectionEnabled: selectionCheckbox.checked }
  });
});

saveBridgeBtn.addEventListener("click", () => {
  const port = parseInt(portInput.value, 10) || 24680;
  const token = tokenInput.value.trim();
  chrome.runtime.sendMessage(
    {
      type: "SAVE_CONFIG",
      config: { port, token }
    },
    () => {
      checkBridgeHealth();
    }
  );
});

init();
