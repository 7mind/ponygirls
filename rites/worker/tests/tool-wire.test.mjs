// Real broker ↔ pinned SDK runner in a fresh, credential-free bwrap per call.
import assert from "node:assert/strict";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";
import { createReadTool } from "@earendil-works/pi-coding-agent";
import { ToolBroker } from "../../target/worker/worker/broker.js";
import { loadRunEnvironment } from "../../target/worker/worker/run-env.js";
import { toolRunnerArgs } from "../../target/worker/worker/sandbox.js";
import {
  decodeToolRequest, decodeToolResult, encodeToolRequest, encodeToolResult,
  MAX_TOOL_PARAMS_BYTES, MAX_TOOL_RESULT_BYTES,
} from "../../target/worker/worker/tool-wire.js";
import { ensureRunEnvironment, runProcess, tempWorkspace } from "./helpers.mjs";

ensureRunEnvironment();
const environment = loadRunEnvironment(process.env);

function scene() {
  const workspace = tempWorkspace("rites-tool-wire-");
  const cancel = new AbortController();
  const broker = new ToolBroker({ environment, workspace, deadlineAt: Date.now() + 60_000, cancel: cancel.signal });
  const tools = new Map(broker.definitions().map(tool => [tool.name, tool]));
  const call = (name, args) => tools.get(`rites_${name}`).execute("fixture", args);
  return { workspace, broker, call, cancel };
}

test("write, edit and read preserve multiline content, precise replacements, metadata and ranges", async () => {
  const { workspace, call, broker } = scene();
  const path = "notes.txt";
  const before = "first\nsecond\nthird\n";
  const written = await call("write", { path, content: before });
  assert.equal(written.content[0].type, "text");
  assert.equal(readFileSync(join(workspace, path), "utf8"), before);
  const edited = await call("edit", { path, edits: [
    { oldText: "first", newText: "alpha" }, { oldText: "third", newText: "Δ🐎" },
  ] });
  assert.equal(edited.details.firstChangedLine, 1);
  assert.match(edited.details.diff, /alpha/);
  assert.match(edited.details.patch, /\+Δ🐎/);
  const read = await call("read", { path, offset: 2, limit: 1 });
  assert.match(read.content[0].text, /^second/);
  assert.equal(read.structuredContent, read.content[0].text);
  assert.equal(readFileSync(join(workspace, path), "utf8"), "alpha\nsecond\nΔ🐎\n");
  const missing = await call("read", { path: "missing.txt" });
  assert.equal(missing.isError, true);
  assert.match(missing.content[0].text, /missing\.txt/);
  assert.equal(broker.hadInfrastructureFailure(), false);
});

test("image and truncated text reads agree with the pinned SDK, including ordered content and structured output", async () => {
  const { workspace, call } = scene();
  const sdk = createReadTool(workspace);
  const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=", "base64");
  writeFileSync(join(workspace, "pixel.png"), png);
  writeFileSync(join(workspace, "long.txt"), "x".repeat(128 * 1024));
  const image = await call("read", { path: "pixel.png" });
  assert.deepEqual(image, await sdk.execute("fixture", { path: "pixel.png" }));
  assert.equal(image.content[0].type, "text");
  assert.equal(image.content[1].type, "image");
  assert.equal(image.content[1].mimeType, "image/png");
  assert.deepEqual(Buffer.from(image.content[1].data, "base64"), png);
  assert.equal(image.structuredContent.note, image.content[0].text);
  assert.equal(image.structuredContent.data, image.content[1].data);
  const text = await call("read", { path: "long.txt" });
  assert.deepEqual(text, await sdk.execute("fixture", { path: "long.txt" }));
  assert.equal(text.details.truncation.firstLineExceedsLimit, true);
  assert.equal(text.details.truncation.totalBytes, 128 * 1024);
});

test("grep, find and ls retain their distinct limit details", async () => {
  const { workspace, call } = scene();
  writeFileSync(join(workspace, "one.txt"), `a*b${"x".repeat(2000)}\na*b\n`);
  writeFileSync(join(workspace, "two.txt"), "other\n");
  const grep = await call("grep", {
    path: ".", glob: "*.txt", pattern: "A*B", ignoreCase: true, literal: true, limit: 1, context: 0,
  });
  assert.match(grep.content[0].text, /one\.txt/);
  assert.equal(grep.details.matchLimitReached, 1);
  assert.equal(grep.details.linesTruncated, true);
  const find = await call("find", { path: ".", pattern: "*.txt", limit: 1 });
  assert.match(find.content[0].text, /(?:one|two)\.txt/);
  assert.equal(find.details.resultLimitReached, 1);
  const ls = await call("ls", { limit: 1 });
  assert.match(ls.content[0].text, /one\.txt/);
  assert.equal(ls.details.entryLimitReached, 1);
});

test("a nonzero bash exit keeps the structured output and remains a tool error", async () => {
  const { call, broker } = scene();
  const result = await call("bash", { command: "printf 'first\\nsecond\\n'; exit 7", timeout: 10.5 });
  assert.equal(result.isError, true);
  assert.equal(result.structuredContent.exit_code, 7);
  assert.equal(result.structuredContent.output, "first\nsecond\n");
  assert.equal(result.structuredContent.truncated, false);
  assert.ok(Number.isFinite(result.structuredContent.wall_time_seconds));
  assert.equal(broker.hadInfrastructureFailure(), false);
});

test("multi-MiB edit output is fully written; oversized output produces one bounded error", async () => {
  const { workspace, call, broker } = scene();
  const path = "large.txt";
  const edit = async size => {
    const content = `before-${"x".repeat(size)}-tail\n`;
    const written = await call("write", { path, content });
    assert.ok(!written.isError);
    assert.equal(readFileSync(join(workspace, path), "utf8").length, content.length);
    return call("edit", { path, edits: [{ oldText: "before-", newText: "after-" }] });
  };
  const complete = await edit(1024 * 1024);
  assert.ok(!complete.isError);
  assert.ok(complete.details.patch.length > 2 * 1024 * 1024);
  assert.ok(complete.details.patch.includes("+after-") && complete.details.patch.endsWith("-tail\n"));
  const bounded = await edit(MAX_TOOL_RESULT_BYTES / 4 + 1024);
  assert.equal(bounded.isError, true);
  assert.ok(bounded.content[0].text.length < 1024);
  assert.ok(readFileSync(join(workspace, path), "utf8").startsWith("after-"));
  assert.equal(broker.hadInfrastructureFailure(), false);
});

test("legacy JSON, wrong tool, trailing and truncated requests fail before workspace effects", async () => {
  const { workspace } = scene();
  const args = { path: "should-not-exist", content: "synthetic-private-value" };
  const ok = encodeToolRequest("write", args);
  const wrong = encodeToolRequest("bash", { command: `touch ${args.path}` });
  for (const stdin of [Buffer.from(JSON.stringify(args)), wrong, ok.subarray(0, -1), Buffer.concat([ok, ok])]) {
    const result = await runProcess(environment.bwrap, toolRunnerArgs({ ...environment, workspace }, "write", 30_000), {
      stdin, timeoutMs: 60_000,
    });
    assert.equal(result.code, 0);
    const error = decodeToolResult("write", result.stdout);
    assert.equal(error.isError, true);
    assert.ok(!error.content[0].text.includes(args.content));
    assert.ok(!existsSync(join(workspace, args.path)));
  }
});

test("cancelled and oversized writes never reach the workspace", async () => {
  const { workspace, call, cancel } = scene();
  const path = "stop.txt";
  const large = await call("write", { path, content: "w".repeat(MAX_TOOL_PARAMS_BYTES) });
  assert.equal(large.isError, true);
  cancel.abort();
  assert.equal((await call("write", { path, content: "stop" })).isError, true);
  assert.ok(!existsSync(join(workspace, path)));
});

test("optional SDK fields preserve absence, false, zero, fractional values and null truncation cause", () => {
  const grep = { pattern: "text", literal: false, context: 0, limit: 1.5 };
  assert.deepEqual(decodeToolRequest("grep", encodeToolRequest("grep", grep)), grep);
  assert.deepEqual(decodeToolRequest("ls", encodeToolRequest("ls", {})), {});
  const result = {
    content: [{ type: "text", text: "note", textSignature: "sig" }],
    details: {
      truncation: { content: "note", truncated: false, truncatedBy: null, totalLines: 1, totalBytes: 4,
        outputLines: 1, outputBytes: 4, lastLinePartial: false, firstLineExceedsLimit: false, maxLines: 8, maxBytes: 32 },
      fullOutputError: "io-error",
    },
    structuredContent: { output: "note", truncated: true, exit_code: 0, wall_time_seconds: 1.25, full_output_error: "io-error" },
    isError: false, terminate: false,
    usage: { input: 1, output: 2, cacheRead: 3, cacheWrite: 4, cacheWrite1h: 0, reasoning: 1, imageOutput: 0, totalTokens: 10,
      cost: { input: 0.1, output: 0.2, cacheRead: 0.3, cacheWrite: 0.4, total: 1, totalFromProvider: false } },
  };
  const bytes = encodeToolResult("bash", result);
  assert.deepEqual(decodeToolResult("bash", bytes), result);
  assert.throws(() => decodeToolResult("read", bytes));
  assert.throws(() => decodeToolResult("bash", Buffer.from(JSON.stringify(result))));
  assert.throws(() => decodeToolResult("bash", Buffer.concat([bytes, bytes])));
  assert.throws(() => encodeToolRequest("bash", { command: "true", timeout: Infinity }));
  assert.throws(() => encodeToolResult("bash", { ...result, content: [...result.content, ...result.content] }));
});
