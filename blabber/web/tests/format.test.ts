import assert from "node:assert/strict";
import { test } from "node:test";
import { isDeepStrictEqual } from "node:util";

/** Message text and input never appear in a failure: only the case's description does. */
function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }
import { inlineParts, messageBlocks, textBlocks } from "../src/format.ts";

test("fenced code blocks keep their text and language; an unclosed fence is text", () => {
  same(messageBlocks("before\n```ts\nconst x = 1;\n```\nafter"), [
    { kind: "text", text: "before\n" }, { kind: "code", text: "const x = 1;", language: "ts" }, { kind: "text", text: "after" },
  ], "text, a code block with its language, text");
  same(messageBlocks("```\nnever closed"), [{ kind: "text", text: "```\nnever closed" }], "an unclosed fence is text");
  same(messageBlocks("```\n```"), [{ kind: "code", text: "", language: "" }], "an empty code block");
});

test("paragraphs keep their line breaks; lists are unordered or ordered with their start", () => {
  same(textBlocks("one\ntwo\n\nthree"), [{ kind: "paragraph", lines: ["one", "two"] }, { kind: "paragraph", lines: ["three"] }], "two paragraphs");
  same(textBlocks("- a\n- b\n3. c\n4. d"), [
    { kind: "list", ordered: false, start: 1, items: ["a", "b"] }, { kind: "list", ordered: true, start: 3, items: ["c", "d"] },
  ], "an unordered and an ordered list");
});

test("inline: code is opaque, emphasis and strong, links with their address; only http and https become links", () => {
  same(inlineParts("`a *b*` and **bold** and *em*"), [
    { kind: "code", text: "a *b*" }, { kind: "text", text: " and " }, { kind: "strong", text: "bold" }, { kind: "text", text: " and " }, { kind: "emphasis", text: "em" },
  ], "code is opaque; strong and emphasis");
  same(inlineParts("see [the docs](https://example.org/a_b) now"), [
    { kind: "text", text: "see " }, { kind: "link", text: "the docs", href: "https://example.org/a_b", bare: false }, { kind: "text", text: " now" },
  ], "a link with its label");
  same(inlineParts("at https://example.org/x."), [
    { kind: "text", text: "at " }, { kind: "link", text: "https://example.org/x", href: "https://example.org/x", bare: true }, { kind: "text", text: "." },
  ], "a bare address without its trailing punctuation");
  const hostile = ["[x](javascript:alert(1))", "[x](data:text/html,1)", "javascript:alert(1)", "<img src=x onerror=1>", "<script>1</script>"];
  hostile.forEach((input, index) => {
    assert.ok(inlineParts(input).every((part) => part.kind !== "link"), `hostile input ${index}: no link but http and https`);
    assert.ok(inlineParts(input).map((part) => part.text).join("") === input, `hostile input ${index}: the text stays as written, nothing is markup`);
  });
});
