(function () {
  if (window.__lingoMacContentLoaded) return;
  window.__lingoMacContentLoaded = true;

  const extractor = globalThis.LingoMacExtractor;
  const SelectionCardController = globalThis.LingoMacSelectionCard;
  const selectionCard = new SelectionCardController();

  let isPageTranslated = false;
  let translatedRouteKey = "";
  let routeWatchTimer = null;
  let currentTargetLang = "zh-Hans";
  let selectionEnabled = true;
  let batchConfig = {
    concurrency: 3,
    maxItems: 4,
    maxChars: 900
  };
  let observer = null;
  let pendingQueue = [];
  let batchQueue = [];
  let activeWorkers = 0;
  let flushTimer = null;
  let translationSessionID = 0;
  let idCounter = 0;
  const elementRegistry = new Map(); // id -> { element, text, placeholderEl }

  // Load initial settings
  chrome.runtime.sendMessage({ type: "GET_CONFIG" }, (resp) => {
    if (resp && resp.ok && resp.data) {
      currentTargetLang = resp.data.targetLang || "zh-Hans";
      selectionEnabled = resp.data.selectionEnabled !== false;
    }
  });

  chrome.storage.onChanged.addListener((changes) => {
    if (changes.targetLang) {
      currentTargetLang = changes.targetLang.newValue || "zh-Hans";
    }
    if (changes.selectionEnabled) {
      selectionEnabled = changes.selectionEnabled.newValue !== false;
      if (!selectionEnabled) selectionCard.hideBadge();
    }
  });

  selectionCard.onRequestTranslate = (text, x, y) => {
    translateSelectionAndShowCard(text, x, y);
  };

  function translateSelectionAndShowCard(text, x, y) {
    selectionCard.showCardLoading(x, y);
    chrome.runtime.sendMessage(
      {
        type: "TRANSLATE_TEXT",
        text,
        targetLang: currentTargetLang,
        kind: "selection"
      },
      (resp) => {
        if (chrome.runtime.lastError) {
          selectionCard.showCardError("扩展通信失败，请刷新页面后重试。");
          return;
        }
        if (resp && resp.ok && resp.data) {
          selectionCard.showCardResult(
            resp.data.translation,
            resp.data.model,
            resp.data.fromCache
          );
        } else {
          selectionCard.showCardError(
            (resp && resp.error) || "无法连接本机 LingoMac，请确认应用已启动且配对密钥正确。"
          );
        }
      }
    );
  }

  // Selection popup listeners
  document.addEventListener("mouseup", (event) => {
    if (!selectionEnabled) return;
    if (selectionCard.containsEventTarget(event.target)) return;

    setTimeout(() => {
      const sel = window.getSelection();
      const text = sel ? sel.toString().trim() : "";
      if (!text || text.length < 2 || text.length > 4000) {
        selectionCard.hideBadge();
        return;
      }
      selectionCard.showBadge(text, event.clientX + 10, event.clientY + 12);
    }, 10);
  });

  document.addEventListener("mousedown", (event) => {
    if (!selectionCard.containsEventTarget(event.target)) {
      selectionCard.hideAll();
    }
  });

  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape") {
      selectionCard.hideAll();
    }
    // Alt + T toggles immersive bilingual page translation
    if (event.altKey && !event.metaKey && !event.ctrlKey && event.code === "KeyT") {
      event.preventDefault();
      togglePageTranslation();
    }
  });

  function syncBatchConfigFromBridge() {
    return new Promise((resolve) => {
      chrome.runtime.sendMessage({ type: "GET_BRIDGE_CONFIG" }, (resp) => {
        if (!chrome.runtime.lastError && resp && resp.ok && resp.data) {
          const d = resp.data;
          if (Number.isInteger(d.webBatchConcurrency) && d.webBatchConcurrency >= 1) {
            batchConfig.concurrency = Math.min(8, d.webBatchConcurrency);
          }
          if (Number.isInteger(d.webBatchMaxItems) && d.webBatchMaxItems >= 1) {
            batchConfig.maxItems = Math.min(12, d.webBatchMaxItems);
          }
          if (Number.isInteger(d.webBatchMaxChars) && d.webBatchMaxChars >= 200) {
            batchConfig.maxChars = Math.min(3000, d.webBatchMaxChars);
          }
        }
        resolve(batchConfig);
      });
    });
  }

  function currentRouteKey() {
    return extractor.getRouteKey(window.location.href);
  }

  function hasLiveTranslatedNodes() {
    if (document.querySelector(".lingomac-bilingual-block[data-lingomac='1']")) {
      return true;
    }
    for (const rec of elementRegistry.values()) {
      if (rec.element && rec.element.isConnected) {
        return true;
      }
    }
    return false;
  }

  /**
   * Reconciles translation state against SPA navigations (pushState/replaceState/popstate)
   * or full DOM replacements where the old page content has been swapped out.
   */
  function reconcilePageState() {
    if (!isPageTranslated) return false;
    if (translatedRouteKey && currentRouteKey() !== translatedRouteKey) {
      restoreOriginalPage();
      return false;
    }
    if (elementRegistry.size > 0 && !hasLiveTranslatedNodes()) {
      restoreOriginalPage();
      return false;
    }
    return true;
  }

  function startRouteWatcher() {
    stopRouteWatcher();
    routeWatchTimer = setInterval(() => {
      reconcilePageState();
    }, 800);
  }

  function stopRouteWatcher() {
    if (routeWatchTimer) {
      clearInterval(routeWatchTimer);
      routeWatchTimer = null;
    }
  }

  window.addEventListener("popstate", () => reconcilePageState());
  window.addEventListener("hashchange", () => reconcilePageState());

  // Immersive bilingual page translation
  function startPageTranslation(targetLangOverride) {
    if (targetLangOverride) {
      currentTargetLang = targetLangOverride;
    }
    restoreOriginalPage();

    isPageTranslated = true;
    translatedRouteKey = currentRouteKey();
    startRouteWatcher();
    translationSessionID += 1;
    const sessionID = translationSessionID;

    const candidates = extractor.collectTranslatableElements(document, currentTargetLang);
    if (candidates.length === 0) {
      return { started: true, count: 0 };
    }

    // Fetch latest concurrency & batch sizing from Mac app before kicking off viewport observer
    syncBatchConfigFromBridge().then(() => {
      if (sessionID !== translationSessionID) return;

      observer = new IntersectionObserver(
        (entries) => {
          if (sessionID !== translationSessionID) return;
          for (const entry of entries) {
            if (!entry.isIntersecting) continue;
            const el = entry.target;
            observer.unobserve(el);
            const itemID = el.dataset.lingomacId;
            if (!itemID) continue;
            const record = elementRegistry.get(itemID);
            if (!record || record.queued) continue;
            record.queued = true;
            pendingQueue.push(itemID);
          }
          scheduleFlush(sessionID);
        },
        {
          rootMargin: "320px 0px 320px 0px",
          threshold: 0.01
        }
      );

      for (const { element, text } of candidates) {
        const id = `lm_${++idCounter}`;
        element.dataset.lingomacId = id;
        element.dataset.lingomacTranslated = "1";
        elementRegistry.set(id, {
          id,
          element,
          text,
          queued: false,
          placeholderEl: null
        });
        observer.observe(element);
      }
    });

    return { started: true, count: candidates.length };
  }

  function scheduleFlush(sessionID) {
    if (flushTimer) return;
    flushTimer = setTimeout(() => {
      flushTimer = null;
      flushPendingQueue(sessionID);
    }, 100);
  }

  function flushPendingQueue(sessionID) {
    if (sessionID !== translationSessionID || pendingQueue.length === 0) return;

    const idsToProcess = pendingQueue.splice(0, pendingQueue.length);
    const items = [];
    for (const id of idsToProcess) {
      const rec = elementRegistry.get(id);
      if (!rec) continue;
      rec.placeholderEl = injectPlaceholder(rec.element);
      items.push({ id: rec.id, text: rec.text });
    }

    const batches = extractor.chunkBatchItems(
      items,
      batchConfig.maxItems,
      batchConfig.maxChars
    );
    for (const batch of batches) {
      batchQueue.push({ batch, sessionID });
    }
    pumpWorkerPool(sessionID);
  }

  function pumpWorkerPool(sessionID) {
    const maxConcurrency = Math.max(1, Math.min(8, batchConfig.concurrency || 3));
    while (activeWorkers < maxConcurrency && batchQueue.length > 0) {
      const job = batchQueue.shift();
      if (!job || job.sessionID !== translationSessionID) continue;
      activeWorkers += 1;
      executeBatch(job.batch, job.sessionID).finally(() => {
        activeWorkers = Math.max(0, activeWorkers - 1);
        if (sessionID === translationSessionID) {
          pumpWorkerPool(sessionID);
        }
      });
    }
  }

  function executeBatch(batch, sessionID) {
    return new Promise((resolve) => {
      chrome.runtime.sendMessage(
        {
          type: "TRANSLATE_BATCH",
          items: batch,
          targetLang: currentTargetLang
        },
        (resp) => {
          if (sessionID !== translationSessionID) {
            resolve();
            return;
          }

          if (chrome.runtime.lastError || !resp || !resp.ok) {
            const errMsg = (resp && resp.error) || "连接本机 LingoMac 失败";
            for (const item of batch) {
              const rec = elementRegistry.get(item.id);
              if (rec && rec.placeholderEl) {
                rec.placeholderEl.className = "lingomac-bilingual-block lingomac-error";
                rec.placeholderEl.textContent = `[翻译失败: ${errMsg}]`;
              }
            }
            resolve();
            return;
          }

          const map = new Map();
          for (const entry of (resp.data && resp.data.translations) || []) {
            map.set(entry.id, entry.translation);
          }

          for (const item of batch) {
            const rec = elementRegistry.get(item.id);
            if (!rec || !rec.placeholderEl) continue;
            const translated = map.get(item.id);
            if (translated) {
              rec.placeholderEl.className = "lingomac-bilingual-block";
              rec.placeholderEl.textContent = translated;
            } else {
              rec.placeholderEl.remove();
            }
          }
          resolve();
        }
      );
    });
  }

  function injectPlaceholder(element) {
    const existing = element.querySelector(":scope > .lingomac-bilingual-block");
    if (existing) return existing;

    const span = document.createElement("span");
    span.className = "lingomac-bilingual-block lingomac-loading";
    span.dataset.lingomac = "1";
    span.textContent = "正在翻译...";
    element.appendChild(span);
    return span;
  }

  function restoreOriginalPage() {
    translationSessionID += 1;
    isPageTranslated = false;
    translatedRouteKey = "";
    stopRouteWatcher();
    pendingQueue = [];
    batchQueue = [];
    if (flushTimer) {
      clearTimeout(flushTimer);
      flushTimer = null;
    }
    if (observer) {
      observer.disconnect();
      observer = null;
    }

    document.querySelectorAll(".lingomac-bilingual-block[data-lingomac='1']").forEach((el) => {
      el.remove();
    });
    document.querySelectorAll("[data-lingomac-translated='1']").forEach((el) => {
      delete el.dataset.lingomacTranslated;
      delete el.dataset.lingomacId;
    });
    elementRegistry.clear();
  }

  function togglePageTranslation(targetLang) {
    if (reconcilePageState()) {
      restoreOriginalPage();
      return { isPageTranslated: false };
    } else {
      const info = startPageTranslation(targetLang);
      return { isPageTranslated: true, count: info.count };
    }
  }

  chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
    switch (message.type) {
      case "GET_PAGE_STATUS":
        sendResponse({ isPageTranslated: reconcilePageState() });
        break;
      case "TOGGLE_PAGE_TRANSLATION":
        sendResponse(togglePageTranslation(message.targetLang));
        break;
      case "START_PAGE_TRANSLATION":
        sendResponse({
          isPageTranslated: true,
          ...startPageTranslation(message.targetLang)
        });
        break;
      case "RESTORE_PAGE":
        restoreOriginalPage();
        sendResponse({ isPageTranslated: false });
        break;
      case "SHOW_SELECTION_TRANSLATION": {
        const text = (message.text || "").trim();
        if (text) {
          translateSelectionAndShowCard(text, window.innerWidth / 2 - 180, 90);
        }
        sendResponse({ ok: true });
        break;
      }
      default:
        break;
    }
  });
})();
