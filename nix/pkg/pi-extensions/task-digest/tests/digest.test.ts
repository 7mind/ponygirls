import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, realpathSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test, type TestContext } from "node:test";
import { digestOf, list, MemoryExecutor, type DigestRequest } from "../index.ts";

const success = { stdout: "summary", stderr: "", code: 0, elapsedMs: 1 };

function fixture(t: TestContext) {
  const cwd = realpathSync(mkdtempSync(join(tmpdir(), "digest-")));
  t.after(() => rmSync(cwd, { recursive: true }));
  const directories = { project: join(cwd, ".pi/digests"), user: join(cwd, "user"), shipped: join(cwd, "shipped") };
  for (const root of Object.values(directories)) mkdirSync(root, { recursive: true });
  const logPath = join(cwd, "output");
  writeFileSync(logPath, "raw tail\n");
  const request: DigestRequest = {
    digester: "sample", tailBytes: 8192, tailLines: 40, logPath, cwd, exitCode: 0, signal: null, timedOut: false,
    label: "a task", startedAt: 123, endedAt: 456, directories, allowPath: () => false,
    node: "/caller/node", env: { EXTRA: "caller", BG_EXIT: "stale" },
  };
  return { request, ...directories, executor: new MemoryExecutor(success, new AbortController().signal) };
}

test("tail drops split lines, terminal controls and excess lines but keeps unterminated EOF", async t => {
  const { request, executor } = fixture(t);
  request.digester = null;
  writeFileSync(request.logPath, "é".repeat(5000) + "\n\x1b[34mblue\x1b[0m\r\n\x1b]0;title\x07end");
  assert.deepEqual(await digestOf(request, executor), { source: "tail", text: "blue\nend" });
  writeFileSync(request.logPath, "x\n" + "é".repeat(4096));
  assert.equal((await digestOf(request, executor)).text, "é".repeat(4096));
  for (const ending of ["", "\n"]) {
    writeFileSync(request.logPath, "x\n" + "é".repeat(4097) + ending);
    const omitted = await digestOf(request, executor);
    assert(omitted.text.length > 0);
    assert.doesNotMatch(omitted.text, /é/);
    assert.equal((await digestOf({ ...request, digester: "missing" }, executor)).text, omitted.text);
  }
  writeFileSync(request.logPath, "old\n" + "current\n".repeat(40));
  assert.equal((await digestOf(request, executor)).text, "current\n".repeat(40).trimEnd());
  assert.equal(executor.calls.length, 0);
});

test("lookup and listing agree on shadowing and absent roots", async t => {
  const { request, project, user, shipped, executor } = fixture(t);
  const projectFile = join(project, "sample");
  writeFileSync(projectFile, "#!/bin/sh\n# project description\n# more\n", { mode: 0o755 });
  writeFileSync(join(user, "sample"), "# user description", { mode: 0o755 });
  writeFileSync(join(shipped, "sample"), "#!/usr/bin/env node\n// node description");
  writeFileSync(join(user, "Bad.name"), "# wrong");
  for (const source of ["project", "user", "shipped"] as const) {
    const root = request.directories[source]!;
    const node = source === "shipped";
    assert.deepEqual(await list(request.directories), [{ name: "sample", source, description: `${node ? "node" : source} description` }]);
    const result = await digestOf(request, executor);
    assert.equal(result.source, "digester");
    const call = executor.calls.at(-1)!;
    assert.equal(call.file, node ? request.node : join(root, "sample"));
    assert.deepEqual(call.args, node ? [join(root, "sample")] : []);
    if (source !== "shipped") request.directories[source] = null;
  }
});

test("invalid names and unrunnable or escaping shadows never execute a farther file", async t => {
  const { request, project, user, executor } = fixture(t);
  for (const name of ["-bad", "BAD", "foo.bar", "missing", "plain", "dir", "broken", "escape"]) {
    if (name !== "missing") writeFileSync(join(user, name), "", { mode: 0o755 });
    request.digester = name;
    if (name === "plain") writeFileSync(join(project, name), "");
    if (name === "dir") mkdirSync(join(project, name));
    if (name === "broken") symlinkSync("nothing", join(project, name));
    if (name === "escape") symlinkSync(join(user, name), join(project, name));
    const result = await digestOf(request, executor);
    assert.equal(result.text, "raw tail");
    assert(result.note?.includes(name));
  }
  assert(!(await list(request.directories)).some(e => e.source === "user"));
  assert.equal(executor.calls.length, 0);
});

test("only the approved canonical path is run; denied resolution stays private", async t => {
  const { request, user, executor } = fixture(t);
  const file = join(user, "private");
  writeFileSync(file, "", { mode: 0o755 });
  request.digester = "./alias";
  const missing = await digestOf(request, executor);
  symlinkSync(file, join(request.cwd, "alias"));
  const seen: string[] = [];
  request.allowPath = path => { seen.push(path); return false; };
  const result = await digestOf(request, executor);
  assert.deepEqual(seen, [file]);
  assert.deepEqual(result, missing);
  assert(!JSON.stringify(result).includes(file));
  assert.equal(executor.calls.length, 0);
  request.allowPath = path => path === file;
  await digestOf(request, executor);
  assert.equal(executor.calls[0].file, file);
});

test("contract overlays only observed evidence on caller env; output cannot alter it", async t => {
  const { request, shipped, executor } = fixture(t);
  writeFileSync(join(shipped, "sample"), "");
  for (const evidence of [
    { exitCode: 0, signal: null, timedOut: false }, { exitCode: null, signal: "SIGINT", timedOut: true },
    { exitCode: null, signal: null, timedOut: false }, { exitCode: 137, signal: null, timedOut: false },
  ]) {
    Object.assign(request, evidence);
    const before = { ...request, env: { ...request.env } };
    const digest = await digestOf(request, executor);
    assert.deepEqual(request, before);
    assert.deepEqual(digest, { source: "digester", text: "summary", digester: "sample" });
    const call = executor.calls.at(-1)!;
    assert.equal(call.cwd, request.cwd);
    assert.equal(call.timeoutMs, 10000);
    assert.deepEqual(call.env, {
      EXTRA: "caller", BG_CWD: request.cwd, BG_LABEL: "a task", BG_LOG: request.logPath,
      BG_STARTED_AT: "123", BG_ENDED_AT: "456", BG_EXIT: String(evidence.exitCode ?? ""),
      BG_SIGNAL: evidence.signal ?? "", BG_TIMED_OUT: evidence.timedOut ? "1" : "",
    });
  }
});

test("errors, empty output, timeout and failed exit preserve the tail and limit stderr", async t => {
  const { request, shipped } = fixture(t);
  writeFileSync(join(shipped, "sample"), "");
  for (const response of [new Error("private"), { ...success, stdout: " \n" }, { ...success, elapsedMs: 10001 },
    { ...success, code: null }, { ...success, code: 1, stderr: "one\ntwo\nprivate" },
    { ...success, code: 2, stderr: "é".repeat(1000) }]) {
    const result = await digestOf(request, new MemoryExecutor(response, new AbortController().signal));
    assert.equal(result.text, "raw tail");
    assert.equal(result.source, "tail");
    assert(result.note?.includes("sample"));
    assert(!/private|\n|�/.test(result.note!));
    assert(Buffer.byteLength(result.note!) <= 512);
    if ("code" in response && response.code === 1) assert.match(result.note!, /one.*two/);
  }
});

test("successful overflow cuts UTF-8 before the marker instead of falling back", async t => {
  const { request, shipped } = fixture(t);
  writeFileSync(join(shipped, "sample"), "");
  const result = await digestOf(request, new MemoryExecutor({ ...success, stdout: "a" + "é".repeat(10000) }, new AbortController().signal));
  assert.equal(result.source, "digester");
  assert.match(result.text, /^aé+\n\[.*\]$/);
  assert(Buffer.byteLength(result.text) <= 12288);
});

test("callers choose both tail bounds, including on digester failure", async t => {
  const { request, executor } = fixture(t);
  writeFileSync(request.logPath, "discarded\nsecond\nlast\n");
  for (const digester of [null, "missing"]) {
    const bounded = { ...request, digester, tailBytes: 32, tailLines: 2 };
    assert.equal((await digestOf(bounded, executor)).text, "second\nlast");
    assert.equal((await digestOf({ ...bounded, tailBytes: 10 }, executor)).text, "last");
  }
});

test("one empty line after an oversized line does not hide the omission", async t => {
  const { request, executor } = fixture(t);
  for (const newline of ["\n", "\r\n"]) {
    writeFileSync(request.logPath, "x".repeat(9000));
    const omitted = await digestOf(request, executor);
    writeFileSync(request.logPath, "x".repeat(9000) + newline.repeat(2));
    assert.equal((await digestOf(request, executor)).text, omitted.text);
  }
});
