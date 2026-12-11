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
