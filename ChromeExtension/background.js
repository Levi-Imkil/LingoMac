const DEFAULT_CONFIG = {
  port: 24680,
  token: "",
  targetLang: "zh-Hans",
  selectionEnabled: true
};

async function getConfig() {
  const stored = await chrome.storage.local.get(Object.keys(DEFAULT_CONFIG));
  return { ...DEFAULT_CONFIG, ...stored };
}

async function callBridge(path, options = {}) {
  const config = await getConfig();
  const url = `http://127.0.0.1:${config.port}${path}`;
  const headers = {
    "Content-Type": "application/json",
    ...(options.headers || {})
  };
  if (config.token) {
    headers["Authorization"] = `Bearer ${config.token}`;
  }

  const response = await fetch(url, {
    method: options.method || "GET",
    headers,
    body: options.body ? JSON.stringify(options.body) : undefined
  });

  const text = await response.text();
  let json = {};
  try {
    json = text ? JSON.parse(text) : {};
  } catch {
    json = { error: text };
  }

  if (!response.ok) {
    throw new Error(json.error || `HTTP ${response.status}`);
  }
  return json;
}

chrome.runtime.onInstalled.addListener(() => {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({
      id: "lingomac-translate-selection",
      title: "使用 LingoMac 翻译选中文本",
      contexts: ["selection"]
    });
    chrome.contextMenus.create({
      id: "lingomac-toggle-page",
      title: "使用 LingoMac 翻译/还原当前页面",
      contexts: ["page"]
    });
  });
});

chrome.contextMenus.onClicked.addListener((info, tab) => {
  if (!tab || !tab.id) return;
  if (info.menuItemId === "lingomac-translate-selection" && info.selectionText) {
    chrome.tabs.sendMessage(tab.id, {
      type: "SHOW_SELECTION_TRANSLATION",
      text: info.selectionText
    }).catch(() => {});
  } else if (info.menuItemId === "lingomac-toggle-page") {
    chrome.tabs.sendMessage(tab.id, {
      type: "TOGGLE_PAGE_TRANSLATION"
    }).catch(() => {});
  }
});

chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
  (async () => {
    try {
      switch (message.type) {
        case "CHECK_HEALTH": {
          const data = await callBridge("/v1/health", { method: "GET" });
          sendResponse({ ok: true, data });
          break;
        }
        case "GET_BRIDGE_CONFIG": {
          const data = await callBridge("/v1/config", { method: "GET" });
          sendResponse({ ok: true, data });
          break;
        }
        case "TRANSLATE_TEXT": {
          const config = await getConfig();
          const data = await callBridge("/v1/translate", {
            method: "POST",
            body: {
              text: message.text,
              targetLang: message.targetLang || config.targetLang,
              kind: message.kind || "selection"
            }
          });
          sendResponse({ ok: true, data });
          break;
        }
        case "TRANSLATE_BATCH": {
          const config = await getConfig();
          const data = await callBridge("/v1/translate/batch", {
            method: "POST",
            body: {
              items: message.items,
              targetLang: message.targetLang || config.targetLang
            }
          });
          sendResponse({ ok: true, data });
          break;
        }
        case "GET_CONFIG": {
          const config = await getConfig();
          sendResponse({ ok: true, data: config });
          break;
        }
        case "SAVE_CONFIG": {
          await chrome.storage.local.set(message.config);
          const updated = await getConfig();
          sendResponse({ ok: true, data: updated });
          break;
        }
        default:
          sendResponse({ ok: false, error: `未知消息类型: ${message.type}` });
      }
    } catch (err) {
      sendResponse({
        ok: false,
        error: err instanceof Error ? err.message : String(err)
      });
    }
  })();

  return true; // keep message channel open for async response
});
