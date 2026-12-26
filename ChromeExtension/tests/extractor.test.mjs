import test from "node:test";
import assert from "node:assert/strict";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const extractor = require("../lib/dom_extractor.js");

test("shouldSkipText skips pure numbers, URLs, and predominantly Chinese text when targeting zh-Hans", () => {
  assert.equal(extractor.shouldSkipText("12345.67", "zh-Hans"), true);
  assert.equal(extractor.shouldSkipText("https://example.com/docs", "zh-Hans"), true);
  assert.equal(extractor.shouldSkipText("这是一段纯中文段落，不需要再翻译成简体中文。", "zh-Hans"), true);
  assert.equal(extractor.shouldSkipText("Hello world, this is an English sentence.", "zh-Hans"), false);
  // Japanese with kanji + kana should NOT be skipped even though it contains CJK characters
  assert.equal(extractor.shouldSkipText("これは日本語のテスト文章です。", "zh-Hans"), false);
  // Chinese text SHOULD be translated when target is English
  assert.equal(extractor.shouldSkipText("这是一段需要翻译成英文的中文。", "en"), false);
});

test("chunkBatchItems splits by maxItems and maxChars", () => {
  const items = Array.from({ length: 10 }, (_, i) => ({
    id: `id_${i}`,
    text: "A".repeat(400)
  }));

  const batches = extractor.chunkBatchItems(items, 8, 1000);
  // 400 + 400 = 800 <= 1000, third item pushes over 1000 -> 2 items per batch => 5 batches
  assert.equal(batches.length, 5);
  assert.equal(batches[0].length, 2);
  assert.equal(batches.flat().length, 10);
});

test("old workers wake the new session after restore and immediate retranslation", async () => {
  let sessionID = 1;
  const started = [];
  const workers = new Map();
  const pool = extractor.createSessionWorkerPool({
    getSessionID: () => sessionID,
    getConcurrency: () => 2,
    executeBatch(batch, id) {
      started.push([batch, id]);
      return new Promise((resolve, reject) => workers.set(batch, { resolve, reject }));
    }
  });

  pool.enqueue(["old1", "old2", "pending"], sessionID);
  sessionID += 1;
  pool.clearPending();
  sessionID += 1;
  pool.enqueue(["stale"], 1);
  pool.enqueue(["new1", "new2", "new3"], sessionID);
  assert.deepEqual(started, [["old1", 1], ["old2", 1]]);

  // No further enqueue or timer should be needed to start new work.
  workers.get("old2").resolve();
  await Promise.resolve();
  assert.deepEqual(started.slice(2), [["new1", 3]]);
  workers.get("old1").reject(new Error("request failed"));
  await Promise.resolve();
  assert.deepEqual(started.slice(2), [["new1", 3], ["new2", 3]]);
  workers.get("new1").resolve();
  await Promise.resolve();
  assert.deepEqual(started.slice(2), [["new1", 3], ["new2", 3], ["new3", 3]]);
  workers.get("new2").resolve();
  workers.get("new3").resolve();
});

test("getRouteKey distinguishes SPA routes while ignoring in-page anchor hashes", () => {
  const base = extractor.getRouteKey("https://github.com/org/repo/issues/1");
  const withAnchor = extractor.getRouteKey("https://github.com/org/repo/issues/1#issuecomment-123");
  const nextPage = extractor.getRouteKey("https://github.com/org/repo/issues/2");
  const hashRouteA = extractor.getRouteKey("https://app.example.com/#/dashboard");
  const hashRouteB = extractor.getRouteKey("https://app.example.com/#/settings");

  assert.equal(base, withAnchor);
  assert.notEqual(base, nextPage);
  assert.notEqual(hashRouteA, hashRouteB);
});
