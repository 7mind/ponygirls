import assert from "node:assert/strict";
import { test } from "node:test";
import { inlineParts, messageBlocks, textBlocks } from "../src/format.ts";

test("fenced code blocks keep their text and language; an unclosed fence is text", () => {
  assert.deepEqual(messageBlocks("before\n```ts\nconst x = 1;\n```\nafter"), [
    { kind: "text", text: "before\n" }, { kind: "code", text: "const x = 1;", language: "ts" }, { kind: "text", text: "after" },
  ]);
  assert.deepEqual(messageBlocks("```\nnever closed"), [{ kind: "text", text: "```\nnever closed" }]);
  assert.deepEqual(messageBlocks("```\n```"), [{ kind: "code", text: "", language: "" }]);
});

test("paragraphs keep their line breaks; lists are unordered or ordered with their start", () => {
  assert.deepEqual(textBlocks("one\ntwo\n\nthree"), [{ kind: "paragraph", lines: ["one", "two"] }, { kind: "paragraph", lines: ["three"] }]);
  assert.deepEqual(textBlocks("- a\n- b\n3. c\n4. d"), [
    { kind: "list", ordered: false, start: 1, items: ["a", "b"] }, { kind: "list", ordered: true, start: 3, items: ["c", "d"] },
  ]);
});

test("inline: code is opaque, emphasis and strong, links with their address; only http and https become links", () => {
  assert.deepEqual(inlineParts("`a *b*` and **bold** and *em*"), [
    { kind: "code", text: "a *b*" }, { kind: "text", text: " and " }, { kind: "strong", text: "bold" }, { kind: "text", text: " and " }, { kind: "emphasis", text: "em" },
  ]);
  assert.deepEqual(inlineParts("see [the docs](https://example.org/a_b) now"), [
    { kind: "text", text: "see " }, { kind: "link", text: "the docs", href: "https://example.org/a_b", bare: false }, { kind: "text", text: " now" },
  ]);
  assert.deepEqual(inlineParts("at https://example.org/x."), [
    { kind: "text", text: "at " }, { kind: "link", text: "https://example.org/x", href: "https://example.org/x", bare: true }, { kind: "text", text: "." },
  ]);
  for (const hostile of ["[x](javascript:alert(1))", "[x](data:text/html,1)", "javascript:alert(1)", "<img src=x onerror=1>", "<script>1</script>"]) {
    assert.ok(inlineParts(hostile).every((part) => part.kind !== "link"), "no link but http and https");
    assert.equal(inlineParts(hostile).map((part) => part.text).join(""), hostile, "the text stays as written: nothing is markup");
  }
});
