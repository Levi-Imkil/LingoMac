(function (root) {
  const SKIP_TAGS = new Set([
    "SCRIPT", "STYLE", "NOSCRIPT", "CODE", "PRE", "KBD", "SAMP", "VAR",
    "SVG", "MATH", "CANVAS", "VIDEO", "AUDIO", "IFRAME", "TEXTAREA",
    "INPUT", "SELECT", "OPTION", "BUTTON", "NAV"
  ]);

  const CANDIDATE_SELECTOR = "p, h1, h2, h3, h4, h5, h6, li, blockquote, td, th, dd, dt, figcaption";

  function normalizeText(text) {
    return String(text || "").replace(/\s+/g, " ").trim();
  }

  function chineseCharRatio(text) {
    const clean = text.replace(/\s+/g, "");
    if (!clean.length) return 0;
    const matches = clean.match(/[\u4E00-\u9FFF\u3400-\u4DBF]/g);
    return matches ? matches.length / clean.length : 0;
  }

  function hasKanaOrHangul(text) {
    return /[\u3040-\u30FF\uAC00-\uD7AF]/.test(text);
  }

  /**
   * Decides whether a block of text should be skipped for translation.
   */
  function shouldSkipText(rawText, targetLang = "zh-Hans") {
    const text = normalizeText(rawText);
    if (text.length < 2) return true;

    // Pure numbers, URLs, emails, or punctuation
    if (/^[\d\s.,:;!?@#$%^&*()\-_=+[\]{}|\\/<>~`'"]+$/.test(text)) return true;
    if (/^https?:\/\/\S+$/i.test(text)) return true;

    // Skip already-Chinese content when target is Chinese (unless mixed with Japanese kana/Korean hangul)
    if ((targetLang === "zh-Hans" || targetLang === "zh-Hant") && !hasKanaOrHangul(text)) {
      if (chineseCharRatio(text) >= 0.45) {
        return true;
      }
    }
    return false;
  }

  function hasSkippedAncestor(node) {
    let cur = node;
    while (cur && cur.nodeType === 1) {
      if (SKIP_TAGS.has(cur.tagName)) return true;
      if (cur.dataset && cur.dataset.lingomac === "1") return true;
      if (cur.getAttribute && cur.getAttribute("translate") === "no") return true;
      if (cur.isContentEditable) return true;
      cur = cur.parentElement;
    }
    return false;
  }

  function extractCleanText(element) {
    if (!element) return "";
    // Clone or traverse skipping our own injected translation nodes & code blocks
    const parts = [];
    const walk = (node) => {
      if (node.nodeType === 3) {
        parts.push(node.nodeValue || "");
        return;
      }
      if (node.nodeType !== 1) return;
      if (SKIP_TAGS.has(node.tagName)) return;
      if (node.dataset && node.dataset.lingomac === "1") return;
      for (const child of node.childNodes) {
        walk(child);
      }
    };
    walk(element);
    return normalizeText(parts.join(" "));
  }

  function collectTranslatableElements(doc, targetLang = "zh-Hans") {
    const rawNodes = Array.from(doc.querySelectorAll(CANDIDATE_SELECTOR));
    const accepted = [];
    const acceptedSet = new Set();

    for (const el of rawNodes) {
      if (hasSkippedAncestor(el)) continue;
      if (el.dataset && el.dataset.lingomacTranslated === "1") continue;

      // Skip if a nested child block inside this element is itself a rich block container
      const hasBlockChild = el.querySelector("p, h1, h2, h3, h4, h5, h6, blockquote, li");
      if (hasBlockChild && el.tagName !== "BLOCKQUOTE") {
        continue;
      }

      // Skip if an ancestor is already accepted
      let parent = el.parentElement;
      let parentAlreadyAccepted = false;
      while (parent) {
        if (acceptedSet.has(parent)) {
          parentAlreadyAccepted = true;
          break;
        }
        parent = parent.parentElement;
      }
      if (parentAlreadyAccepted) continue;

      // Visibility check (in browser)
      if (typeof el.getBoundingClientRect === "function") {
        const rect = el.getBoundingClientRect();
        if (rect.width === 0 && rect.height === 0) continue;
      }

      const text = extractCleanText(el);
      if (shouldSkipText(text, targetLang)) continue;

      acceptedSet.add(el);
      accepted.push({ element: el, text });
    }

    return accepted;
  }

  /**
   * Groups items into bounded batches to minimize LLM round trips without exceeding prompt length.
   */
  function chunkBatchItems(items, maxItems = 8, maxChars = 1800) {
    const batches = [];
    let current = [];
    let currentChars = 0;

    for (const item of items) {
      const len = (item.text || "").length;
      if (
        current.length > 0 &&
        (current.length >= maxItems || currentChars + len > maxChars)
      ) {
        batches.push(current);
        current = [];
        currentChars = 0;
      }
      current.push(item);
      currentChars += len;
    }

    if (current.length > 0) {
      batches.push(current);
    }
    return batches;
  }

  function createSessionWorkerPool({ getSessionID, getConcurrency, executeBatch }) {
    const queue = [];
    let activeWorkers = 0;

    function release() {
      activeWorkers -= 1;
      // A previous session may have occupied every slot when new work arrived.
      if (queue.length) pump();
    }

    function pump() {
      const limit = Math.max(1, Math.min(8, getConcurrency() || 3));
      while (activeWorkers < limit && queue.length) {
        const job = queue.shift();
        if (job.sessionID !== getSessionID()) continue;
        activeWorkers += 1;
        executeBatch(job.batch, job.sessionID).then(release, release);
      }
    }

    return {
      enqueue(batches, sessionID) {
        for (const batch of batches) queue.push({ batch, sessionID });
        pump();
      },
      clearPending() {
        queue.length = 0;
      }
    };
  }

  function getRouteKey(urlString) {
    try {
      const u = new URL(urlString);
      // Treat hash-router paths (e.g. "#/settings", "#!/post/1") as distinct routes,
      // while ignoring in-page anchor jumps (e.g. "#section-2").
      const hashRoute = /^#!?\/.*/.test(u.hash) ? u.hash : "";
      return `${u.origin}${u.pathname}${u.search}${hashRoute}`;
    } catch {
      return String(urlString || "");
    }
  }

  const api = {
    SKIP_TAGS,
    CANDIDATE_SELECTOR,
    normalizeText,
    chineseCharRatio,
    shouldSkipText,
    extractCleanText,
    collectTranslatableElements,
    chunkBatchItems,
    createSessionWorkerPool,
    getRouteKey
  };

  root.LingoMacExtractor = api;
  if (typeof module !== "undefined" && module.exports) {
    module.exports = api;
  }
})(typeof globalThis !== "undefined" ? globalThis : this);
