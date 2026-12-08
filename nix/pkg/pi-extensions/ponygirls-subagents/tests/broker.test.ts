import assert from "node:assert/strict";
import test from "node:test";
import { ToolBroker } from "../src/broker.ts";
import { DummyToolExecutor, type ToolExecutor } from "../src/sandbox.ts";
import { InMemoryRunStore, type RunStore } from "../src/store.ts";
import type { BrokerCaller } from "../src/broker.ts";
import { bothExecutors } from "./fake-worker.ts";

function caller(overrides: Partial<BrokerCaller> = {}): BrokerCaller {
  return {
    agentId: "agent-1",
    taskRunId: "task-1",
    generation: 1,
    grants: { tools: ["read", "grep", "find", "ls", "write", "edit", "bash"], externalTools: [], repos: [], shell: true, network: false, nesting: false, maxDepth: 1, isolation: "none" },
    workdir: "/tmp",
    writableRoot: null,
    sandbox: null,
    ...overrides,
  };
}

function mkBroker(exec: ToolExecutor, store: RunStore = new InMemoryRunStore("r")): ToolBroker {
  return new ToolBroker(bothExecutors(exec), store, [], {}, { PATH: process.env["PATH"] ?? "/usr/bin:/bin" });
}

test("denied tool never reaches the executor", async () => {
  const exec = new DummyToolExecutor();
  const broker = mkBroker(exec);
  const reader = caller({ grants: { tools: ["read"], externalTools: [], repos: [], shell: false, network: false, nesting: false, maxDepth: 1, isolation: "none" } });
  await assert.rejects(() => broker.execute(reader, { tool: "bash", args: { command: "id" } }), /POLICY_DENIED/);
  assert.equal(exec.specs.length, 0);
});

test("stale generation cannot start new side effects", async () => {
  const broker = mkBroker(new DummyToolExecutor());
  await assert.rejects(() => broker.execute(caller({ generation: null }), { tool: "read", args: { path: "." } }), /STALE_GENERATION/);
});

test("duplicate tool operation ids are rejected, not retried blindly", async () => {
  const broker = mkBroker(new DummyToolExecutor());
  await broker.execute(caller(), { operationId: "op-1", tool: "read", args: { path: "." } });
  await assert.rejects(() => broker.execute(caller(), { operationId: "op-1", tool: "read", args: { path: "." } }), /DUPLICATE_REQUEST/);
});

test("nested tool invocation is authorized identically (parentOperationId)", async () => {
  const exec = new DummyToolExecutor();
  const broker = mkBroker(exec);
  const res = await broker.execute(caller(), { tool: "read", args: { path: "." }, parentOperationId: "op-parent" });
  assert.equal(res.exitCode, 0);
  assert.equal(exec.specs.length, 1);
});

test("assertQuiescent blocks parking with active jobs", async () => {
  const exec = new DummyToolExecutor();
  let release!: () => void;
  const gate = new Promise<void>((r) => (release = r));
  exec.handler = () => gate.then(() => ({ exitCode: 0, signal: null, stdout: "", stderr: "", truncated: false, timedOut: false }));
  const broker = mkBroker(exec);
  const pending = broker.execute(caller(), { operationId: "op-hang", tool: "read", args: { path: "." } });
  await new Promise((r) => setTimeout(r, 50));
  assert.throws(() => broker.assertQuiescent("agent-1"), /cannot park/);
  release();
  await pending;
  broker.assertQuiescent("agent-1");
});

test("sandboxed callers run in a view on the sandbox executor; host callers run on the host", async () => {
  const sandboxed = new DummyToolExecutor();
  const host = new DummyToolExecutor();
  const broker = new ToolBroker({ sandbox: sandboxed, host }, new InMemoryRunStore("r"), ["/runtime"], { PATH: "/usr/bin" }, { PATH: process.env["PATH"] ?? "/usr/bin:/bin", HOME: "/home/someone" });
  await broker.execute(caller({ workdir: "/proj", writableRoot: "/proj" }), { tool: "bash", args: { command: "true" } });
  await broker.execute(caller({ workdir: "/wt", writableRoot: "/wt", sandbox: { readRoots: ["/repo"], tmpDir: "/scratch", hidePaths: ["/store"] } }), { tool: "bash", args: { command: "true" } });
  assert.deepEqual(host.specs.map((j) => ({ cwd: j.cwd, view: j.view, home: j.env["HOME"] })), [{ cwd: "/proj", view: null, home: "/home/someone" }]);
  assert.deepEqual(sandboxed.specs.map((j) => ({ cwd: j.cwd, view: j.view, home: j.env["HOME"] })), [{
    cwd: "/wt",
    view: { readRoots: ["/repo"], writableRoot: "/wt", tmpDir: "/scratch", hidePaths: ["/store"], runtimeRoots: ["/runtime"], network: false },
    home: "/scratch",
  }]);
});

for (const track of [false, true]) test(`[bwrap] brokered file tools follow pi's argument shapes inside the sandbox (${track ? "tracked" : "default"})`, async (t) => {
  const { BwrapToolExecutor } = await import("../src/sandbox.ts");
  const { mkdtempSync, mkdirSync, readFileSync, rmSync, statSync, writeFileSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { dirname, join } = await import("node:path");
  const exec = new BwrapToolExecutor();
  if (!exec.probe().ok) {
    t.diagnostic("NOT-EXECUTED: bwrap unavailable; tool semantics skipped, not passed");
    return;
  }
  const dir = mkdtempSync(join(tmpdir(), "subagents-tools-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const wt = join(dir, "wt");
  mkdirSync(join(wt, "src", "deep"), { recursive: true });
  mkdirSync(join(dir, "tmp"), { recursive: true });
  writeFileSync(join(wt, "src", "a.ts"), "export const a = 1;\nexport const b = 2;\n");
  writeFileSync(join(wt, "src", "deep", "c.ts"), "const needle = true;\n");
  writeFileSync(join(wt, "notes.md"), "needle in markdown\n");
  writeFileSync(join(wt, "src", "x_ts"), "not a ts file\n");
  const broker = new ToolBroker({ sandbox: exec, host: new DummyToolExecutor() }, new InMemoryRunStore("r"), [], { PATH: wt }, { PATH: wt });
  const writer = caller({ workdir: wt, writableRoot: wt, sandbox: { readRoots: [wt], tmpDir: join(dir, "tmp"), hidePaths: [] } });
  const run = async (tool: string, args: Record<string, unknown>) => {
    const request = { tool, args };
    const result = track ? await broker.execute(writer, request, true) : await broker.execute(writer, request);
    if (!track) assert.equal(result.accessDirectory, undefined);
    if (result.exitCode === 0) {
      if (track) {
        const target = join(wt, typeof args.path === "string" ? args.path : ".");
        assert.equal(result.accessDirectory?.path, statSync(target).isDirectory() ? target : dirname(target));
      }
      assert.equal(result.stderr, "");
    }
    return result;
  };

  const edit = await run("edit", { path: "src/a.ts", edits: [{ oldText: "const b = 2", newText: "const b = 3" }] });
  assert.equal(edit.exitCode, 0, edit.stderr);
  assert.equal(readFileSync(join(wt, "src", "a.ts"), "utf8"), "export const a = 1;\nexport const b = 3;\n");
  const ambiguous = await run("edit", { path: "src/a.ts", edits: [{ oldText: "export const", newText: "let" }] });
  assert.notEqual(ambiguous.exitCode, 0, "non-unique oldText must fail");
  await assert.rejects(() => run("edit", { path: "src/a.ts", old: "a", new: "b" }), /INVALID/);

  const found = await run("find", { pattern: "*.ts" });
  assert.deepEqual(found.stdout.split("\n").sort(), ["src/a.ts", "src/deep/c.ts"]);
  const grep = await run("grep", { pattern: "needle", glob: "*.ts" });
  assert.equal(grep.stdout.trim(), "src/deep/c.ts:1:const needle = true;");
  const read = await run("read", { path: "src/a.ts", offset: 2, limit: 1 });
  assert.ok(read.stdout.startsWith("export const b = 3;"), read.stdout);
  writeFileSync(join(wt, "src", "prex.ts"), "x\n");
  writeFileSync(join(wt, "src", "deep", "x.ts"), "x\n");
  writeFileSync(join(wt, "src", "y.tsx"), "x\n");
  writeFileSync(join(wt, "src", "z.c"), "x\n");
  const nested = await run("find", { pattern: "src/**/x.ts" });
  assert.deepEqual(nested.stdout.split("\n").sort(), ["src/deep/x.ts"], "** must not match inside a name");
  const braces = await run("find", { pattern: "*.{tsx,c}" });
  assert.deepEqual(braces.stdout.split("\n").sort(), ["src/y.tsx", "src/z.c"]);
  const brackets = await run("find", { pattern: "*.[ch]" });
  assert.deepEqual(brackets.stdout.split("\n"), ["src/z.c"]);
  const oneFile = await run("grep", { pattern: "needle", path: "src/deep/c.ts", glob: "*.ts" });
  assert.equal(oneFile.stdout.trim(), "src/deep/c.ts:1:const needle = true;");
  writeFileSync(join(wt, "big.txt"), `${"z".repeat(200)}\n`.repeat(2000));
  const big = await run("read", { path: "big.txt" });
  assert.ok(Buffer.byteLength(big.stdout) <= 60 * 1024, `read returned ${Buffer.byteLength(big.stdout)} bytes`);
  assert.match(big.stdout, /Use offset=\d+ to continue/);
  const empty = await run("write", { path: "empty.txt", content: "" });
  assert.equal(empty.exitCode, 0, empty.stderr);
  assert.equal(readFileSync(join(wt, "empty.txt"), "utf8"), "");
});

test("moving an opened file during read cannot report its destination as the accessed directory", async t => {
  const { HostToolExecutor } = await import("../src/sandbox.ts");
  const { directoryIdentity } = await import("../../child-context/filesystem.ts");
  const { existsSync, mkdtempSync, mkdirSync, renameSync, rmSync, writeFileSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const dir = mkdtempSync(join(tmpdir(), "file-receipt-")), from = join(dir, "from"), to = join(dir, "to");
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  mkdirSync(from); mkdirSync(to);
  const path = join(from, "file"), moved = join(to, "file"), hook = join(dir, "during-read.cjs");
  writeFileSync(path, "original bytes");
  writeFileSync(hook, `const fs = require("node:fs"), read = fs.readFileSync;
    fs.readFileSync = function(file, ...args) {
      const bytes = read.call(this, file, ...args);
      if (file === ${JSON.stringify(path)} || (typeof file === "number" && file > 3)) fs.renameSync(${JSON.stringify(path)}, ${JSON.stringify(moved)});
      return bytes;
    };`);
  const host = new HostToolExecutor(), broker = mkBroker(host);
  const read = (tracked: boolean) => broker.execute(caller({ workdir: dir }), { tool: "read", args: { path } }, tracked);
  const source = directoryIdentity(from), stable = await read(true);
  assert.deepEqual(stable.accessDirectory, { ...source, cwd: dir });
  assert.equal(stable.stdout, "original bytes");
  const exec = host.exec.bind(host);
  t.mock.method(host, "exec", (spec: Parameters<typeof exec>[0]) => exec({ ...spec, argv: [spec.argv[0], "--require", hook, ...spec.argv.slice(1)] }));
  for (const tracked of [false, true]) {
    const result = await read(tracked);
    assert.equal(result.exitCode, 0, result.stderr);
    assert.equal(result.stdout, stable.stdout);
    assert.ok(!existsSync(path) && existsSync(moved));
    assert.equal(result.accessDirectory, undefined);
    renameSync(moved, path);
  }
});

test("find reports a directory receipt only when it enumerated the search root", async t => {
  const { HostToolExecutor } = await import("../src/sandbox.ts");
  const { chmodSync, mkdtempSync, rmSync, writeFileSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const dir = mkdtempSync(join(tmpdir(), "find-receipt-"));
  t.after(() => { chmodSync(dir, 0o700); rmSync(dir, { recursive: true, force: true }); });
  writeFileSync(join(dir, "marker"), "contents");
  const host = new HostToolExecutor();
  const exec = host.exec.bind(host);
  if (process.getuid?.() === 0) t.mock.method(host, "exec", (spec: Parameters<typeof exec>[0]) => {
    const [node, flag, script, ...args] = spec.argv;
    return exec({ ...spec, argv: [node, flag, `process.setgroups([]);process.setgid(65534);process.setuid(65534);${script}`, ...args] });
  });
  const broker = mkBroker(host);
  const find = () => broker.execute(caller({ workdir: dir }), { tool: "find", args: { pattern: "marker" } }, true);
  chmodSync(dir, 0o555);
  const read = await find();
  assert.equal(read.exitCode, 0, read.stderr);
  assert.match(read.stdout, /marker/);
  assert.equal(read.accessDirectory?.path, dir);
  chmodSync(dir, 0o111);
  const denied = await find();
  assert.equal(denied.exitCode, 0, denied.stderr);
  assert.equal(denied.stdout.trim(), "No files found matching pattern");
  assert.equal(denied.accessDirectory, undefined);
});

test("a cancelled job keeps its cancellation as the only recorded outcome", async () => {
  const store = new InMemoryRunStore("r");
  const exec = new DummyToolExecutor();
  let finish!: () => void;
  exec.handler = () => new Promise((resolve) => {
    finish = () => resolve({ exitCode: null, signal: "SIGKILL", stdout: "", stderr: "", truncated: false, timedOut: false });
  });
  const broker = mkBroker(exec, store);
  const pending = broker.execute(caller(), { operationId: "op-c", tool: "bash", args: { command: "sleep 100" } });
  await new Promise((r) => setTimeout(r, 10));
  await broker.cancelJobs("agent-1");
  finish();
  await pending;
  const outcomes = store.readSince(0, 100).records.filter((r) => r.kind === "tool.outcome" && r.body["operationId"] === "op-c");
  assert.deepEqual(outcomes.map((r) => r.body["status"]), ["cancelled"]);
});

// Regression #28: internal file tools must not require a second Node on PATH.
test("file tools use the running Node runtime with no node on the job PATH", async (t) => {
  const { HostToolExecutor, resolveExe } = await import("../src/sandbox.ts");
  const { mkdtempSync, rmSync, writeFileSync } = await import("node:fs");
  const { tmpdir } = await import("node:os");
  const { join } = await import("node:path");
  const dir = mkdtempSync(join(tmpdir(), "broker-runtime-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(join(dir, "fixture.txt"), "hello\n");
  assert.throws(() => resolveExe("node", dir), /cannot resolve executable node/);
  const host = new HostToolExecutor();
  const broker = new ToolBroker(bothExecutors(host), new InMemoryRunStore("r"), [], { PATH: dir }, { PATH: dir });
  const writer = caller({ workdir: dir, writableRoot: dir });
  const run = async (tool: string, args: Record<string, unknown>) => {
    const result = await broker.execute(writer, { tool, args });
    assert.equal(result.exitCode, 0, result.stderr);
    return result.stdout;
  };
  assert.equal(await run("read", { path: "fixture.txt" }), "hello\n");
  assert.match(await run("grep", { pattern: "hello", path: "fixture.txt" }), /hello/);
  assert.match(await run("find", { pattern: "*.txt" }), /fixture.txt/);
  assert.match(await run("ls", { path: "." }), /fixture.txt/);
  await run("write", { path: "new.txt", content: "before\n" });
  await run("edit", { path: "new.txt", edits: [{ oldText: "before", newText: "after" }] });
  assert.equal(await run("read", { path: "new.txt" }), "after\n");

  const sandbox = new DummyToolExecutor();
  const sandboxBroker = new ToolBroker(bothExecutors(sandbox), new InMemoryRunStore("s"), [], { PATH: dir }, { PATH: dir });
  await sandboxBroker.execute(caller({ workdir: dir, sandbox: { readRoots: [dir], tmpDir: dir, hidePaths: [] } }), { tool: "read", args: { path: "fixture.txt" } });
  assert.equal(sandbox.specs[0]!.argv[0], resolveExe(process.execPath));
  assert.notEqual(sandbox.specs[0]!.view, null);
});
