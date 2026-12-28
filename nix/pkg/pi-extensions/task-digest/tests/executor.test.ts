import assert from "node:assert/strict";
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
