import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { writeFileSync } from "node:fs";
import { workspace } from "./scripts.ts";
import { test } from "node:test";
import { HostExecutor, MemoryExecutor, type Invocation, type MemoryResponse } from "../executor.ts";

function invocation(script: string): Invocation {
  return { file: process.execPath, args: ["-e", script], cwd: process.cwd(), env: {}, timeoutMs: 5000, maxBytes: 64 };
}

for (const backend of ["host", "memory"]) {
  const executor = (reply: MemoryResponse | Error) => backend === "host" ? new HostExecutor(new AbortController().signal) : new MemoryExecutor(reply, new AbortController().signal);

  test(`${backend}: preserves literal arguments, EOF on stdin and non-zero status`, async () => {
    const literal = "$(echo expanded) ' ; *";
    const input = invocation(`
      if (require('node:fs').readFileSync(0).length === 0) process.stdout.write(process.argv[1]);
      process.stderr.write('problem'); process.exitCode = 4;
    `);
    input.args.push(literal);
    const result = await executor({ stdout: literal, stderr: "problem", code: 4, elapsedMs: 1 }).run(input);
    assert.equal(result.stdout.toString(), literal);
    assert.equal(result.stderr.toString(), "problem");
    assert.equal(result.code, 4);
    assert(!result.truncated && !result.timedOut);
  });

  test(`${backend}: drains both streams beyond the byte cap`, async () => {
    const input = invocation(`process.stdout.write('é'.repeat(200000)); process.stderr.write('x'.repeat(200000));`);
    const result = await executor({ stdout: "é".repeat(200000), stderr: "x".repeat(200000), code: 0, elapsedMs: 1 }).run(input);
    assert.equal(result.stdout.toString(), "é".repeat(32));
    assert.equal(result.stderr.toString(), "x".repeat(64));
    assert(result.truncated && !result.timedOut);
    assert.equal(result.code, 0);
  });

  test(`${backend}: interrupts a hung digester at its deadline`, async () => {
    const input = invocation("setInterval(() => {}, 60000)");
    input.timeoutMs = 100;
    const start = performance.now();
    const result = await executor({ stdout: "", stderr: "", code: 0, elapsedMs: 60000 }).run(input);
    if (backend === "host") assert(performance.now() - start >= input.timeoutMs);
    assert(result.timedOut);
    assert.equal(result.code, null);
  });

  test(`${backend}: rejects launch failure`, async () => {
    const input = invocation("");
    input.file = "/nonexistent/task-digest";
    await assert.rejects(executor(new Error("launch failed")).run(input));
  });
}


test("aborting interrupts the running group and prevents later launches", async () => {
  const controller = new AbortController();
  const host = new HostExecutor(controller.signal);
  const memory = new MemoryExecutor(new Error("unreachable"), controller.signal);
  const input = invocation("setInterval(() => {}, 60000)");
  const running = host.run(input);
  controller.abort();
  await assert.rejects(running, { name: "AbortError" });
  for (const executor of [host, memory]) await assert.rejects(executor.run(input), { name: "AbortError" });
  assert.equal(memory.calls.length, 0);
});

test("descriptor exhaustion preserves the tail without killing the digest caller", t => {
  const { log } = workspace(t, "bazel");
  writeFileSync(log, "last line\n");
  const probe = `
    import assert from 'node:assert/strict';
    import { getEventListeners } from 'node:events';
    import { closeSync, openSync } from 'node:fs';
    import { digestOf, HostExecutor } from '${new URL("../index.ts", import.meta.url).href}';
    const signal = new AbortController().signal;
    const executor = new HostExecutor(signal);
    const descriptors = [];
    let failure;
    const result = await digestOf({
      digester: 'bazel', directories: { project: null, user: null, shipped: 'shipped' },
      logPath: ${JSON.stringify(log)}, tailBytes: 1024, tailLines: 5, node: process.execPath,
      cwd: process.cwd(), env: {}, label: 'probe', startedAt: 0, endedAt: 1, exitCode: 0, signal: null, timedOut: false,
    }, { async run(input) {
      try {
        try { for (;;) descriptors.push(openSync('/dev/null', 'r')); }
        catch (e) { assert.equal(e.code, 'EMFILE'); }
        closeSync(descriptors.pop());
        return await executor.run(input);
      } catch (e) { failure = e; throw e; }
      finally { for (const fd of descriptors) closeSync(fd); }
    }});
    assert.equal(result.source, 'tail');
    assert.equal(result.text, 'last line');
    assert.ok(result.note.length);
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(failure.code, 'EMFILE');
    assert.equal(getEventListeners(signal, 'abort').length, 0);
  `;
  const child = spawnSync("bash", ["-c", 'ulimit -n 64 && exec "$@"', "probe", process.execPath, "--input-type=module", "-e", probe],
    { cwd: new URL("../", import.meta.url), encoding: "utf8", timeout: 5000 });
  assert.ifError(child.error);
  assert.equal(child.status, 0, child.stderr);
});
