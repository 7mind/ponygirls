import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";
import { BACKGROUND_LIMITS, TaskRunner } from "../src/background.ts";
import { readProcessIdentity, verifyOwnership } from "../src/process-identity.ts";
import { DummyToolExecutor, HostToolExecutor, resolveExe, type ToolJobSpec } from "../src/sandbox.ts";
import { testDir } from "./test-dirs.ts";

function job(command: string): ToolJobSpec {
  return { operationId: "task", argv: [resolveExe("bash"), "-c", command], cwd: testDir("sa-task-"),
    env: {}, view: null, stdin: null, timeoutMs: BACKGROUND_LIMITS.lifetimeMs, maxOutputBytes: 1 };
}

test("host captures both pipes beyond the disk cap and takes exit evidence only from the process", async () => {
  const spec = job("exec 2>&1; printf 'start'; printf 'err' >&2; printf '%100000s' x; printf '\\nline\\nexit 0\\n'; exit 7");
  const log = join(spec.cwd, "log");
  const runner = new TaskRunner("check", log, spec.cwd, { ...BACKGROUND_LIMITS, logBytes: 8, tailBytes: 20, tailLines: 1 });
  runner.start(new HostToolExecutor(), spec);
  assert.ok(await runner.launched);
  const evidence = await runner.done;
  assert.equal(evidence.state, "failed");
  assert.equal(evidence.exitCode, 7);
  assert.equal(readFileSync(log, "utf8"), "starterr");
  assert.equal(runner.read(5, 3).logCut, true);
  assert.equal(runner.result().tail, "exit 0\n");
});

test("host spawn error is still a failed launch, not a held pipe or an unconfirmed stop", { timeout: 5000 }, async () => {
  const spec = job("unused");
  const runner = new TaskRunner("missing", join(spec.cwd, "log"), spec.cwd, BACKGROUND_LIMITS);
  runner.start(new HostToolExecutor(), { ...spec, argv: [join(spec.cwd, "nonexistent")] });
  assert.equal(await runner.launched, false);
  const result = await runner.done;
  assert.equal(result.state, "failed");
  assert.match(result.error!, /ENOENT/);
  assert.equal(result.detachedOutput, undefined);
});

test("an exit with a live descendant is not complete until the group stops, even without open pipes", async () => {
  const spec = job(`\"${resolveExe("sleep")}\" 30 >/dev/null 2>&1 & echo $!; exit 0`);
  const log = join(spec.cwd, "log");
  const runner = new TaskRunner("child", log, spec.cwd, BACKGROUND_LIMITS);
  runner.start(new HostToolExecutor(), spec);
  assert.equal((await runner.done).state, "completed");
  const pid = Number(readFileSync(log, "utf8"));
  assert.equal(verifyOwnership(pid, null), "dead");
});

test("lifetime stops the actual process, not before the requested deadline", async () => {
  const spec = job("echo $$; while :; do :; done");
  const log = join(spec.cwd, "log");
  const runner = new TaskRunner("timeout", log, spec.cwd, BACKGROUND_LIMITS);
  const timeoutMs = 300;
  runner.start(new HostToolExecutor(), { ...spec, timeoutMs });
  const evidence = await runner.done;
  assert.equal(evidence.state, "timed_out");
  assert.equal(evidence.timedOut, true);
  assert.equal(evidence.signal, "SIGKILL");
  assert.ok(evidence.durationMs >= timeoutMs - 1);
  const pid = Number(readFileSync(log, "utf8"));
  assert.ok(pid > 1);
  assert.equal(readProcessIdentity(pid), null);
});

test("production lifetime and stop bound do not mistake a missing executor close for success", async t => {
  t.mock.timers.enable({ apis: ["setTimeout", "Date"] });
  const spec = job("unused");
  const executor = new DummyToolExecutor();
  executor.exec = async s => {
    s.task!.launched();
    executor.specs.push(s);
    return new Promise(() => {});
  };
  const runner = new TaskRunner("hung", join(spec.cwd, "log"), spec.cwd, BACKGROUND_LIMITS);
  runner.start(executor, spec);
  const signal = executor.specs[0]!.task!.signal;
  t.mock.timers.tick(2 * 60 * 60_000 - 1);
  assert.equal(signal.aborted, false);
  t.mock.timers.tick(1);
  assert.equal(signal.aborted, true);
  t.mock.timers.tick(4_999);
  assert.equal(runner.evidence, null);
  t.mock.timers.tick(1);
  assert.equal((await runner.done).state, "uncertain");
});
