import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { readFileSync, watch } from "node:fs";
import { join } from "node:path";
import test from "node:test";
import { setImmediate as drain } from "node:timers/promises";
import { readProcessIdentity, verifyOwnership, type ProcessIdentity } from "../src/process-identity.ts";
import { BwrapToolExecutor, CANCEL_GRACE_MS, HostToolExecutor, resolveExe, TASK_STOP_BOUND_MS, type ToolJobSpec } from "../src/sandbox.ts";
import { until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const timeout = 5_000;

function job(command: string, sandbox: boolean): ToolJobSpec {
  const cwd = testDir("handover-");
  return {
    operationId: "short", cwd, argv: [resolveExe("bash"), "-c", command], env: {}, stdin: null,
    timeoutMs: 3000, maxOutputBytes: 1024, confirmStop: { launched() {} },
    view: sandbox ? { readRoots: [cwd], readOnlyRoots: [cwd], writableRoot: null, tmpDir: testDir("handover-tmp-"),
      hidePaths: [], runtimeRoots: [], network: false } : null,
  };
}

// A read/write FIFO keeps Bash's bounded read pending without a helper process.
function waitingJob(command: string): ToolJobSpec {
  const spec = job(`exec 3<>hold; ${command}`, false);
  execFileSync("mkfifo", ["hold"], { cwd: spec.cwd, timeout: 1000 });
  return spec;
}

for (const sandbox of [false, true]) test(`short handover confirms normal ${sandbox ? "bubblewrap" : "host"} exit`, { timeout }, async t => {
  const executor = sandbox ? new BwrapToolExecutor() : new HostToolExecutor();
  if (!executor.probe().ok) { t.skip("bubblewrap unavailable"); return; }
  const result = await executor.exec(job("printf done", sandbox));
  assert.equal(result.exitCode, 0, result.stderr);
  assert.equal(result.stdout, "done");
  assert.equal(result.stopConfirmed, true);
});

test("host handover ignoring SIGTERM can confirm its exit after escalation", { timeout }, async t => {
  const executor = new HostToolExecutor();
  const spec = waitingJob("trap '' TERM; : > ready; read -t 10 -u 3");
  spec.timeoutMs = CANCEL_GRACE_MS + TASK_STOP_BOUND_MS;
  const ready = Promise.withResolvers<void>();
  const watcher = watch(spec.cwd, (_, name) => { if (name === "ready") ready.resolve(); });
  t.after(() => watcher.close());
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const result = executor.exec(spec);
  t.after(async () => {
    const cleanup = executor.cancel(spec.operationId);
    t.mock.timers.tick(CANCEL_GRACE_MS);
    await cleanup;
  });
  await Promise.race([ready.promise, result.then(() => assert.fail("exited before installing signal handler"))]);
  const cancel = executor.cancel(spec.operationId);
  t.mock.timers.tick(CANCEL_GRACE_MS);
  await cancel;
  const exit = await result;
  assert.equal(exit.signal, "SIGKILL");
  assert.equal(exit.stopConfirmed, true);
});

for (const survives of [true, false]) test(`a host group member ${survives ? "surviving the bound prevents confirmation" : "exiting during polling permits confirmation"}`, { timeout }, async t => {
  const spec = waitingJob("read -t 10 -u 3 >/dev/null 2>&1 & echo $$ $! > group; exit 0");
  let member = 0, group = 0;
  let identity: ProcessIdentity | null = null;
  const checked = Promise.withResolvers<void>();
  const kill = process.kill;
  const stopMember = async () => {
    if (!identity || verifyOwnership(member, identity) !== "live-match") return;
    kill(member, "SIGKILL");
    await until(() => verifyOwnership(member, identity) === "dead", 1000, "fixture member exit");
  };
  // Refuse only the executor's attempt to kill this fixture's group on leader exit.
  const denial = t.mock.method(process, "kill", (pid: number, sig: NodeJS.Signals | number) => {
    if (sig === "SIGKILL" && pid < -1) {
      const [leader, child] = readFileSync(join(spec.cwd, "group"), "utf8").trim().split(" ").map(Number);
      if (pid === -leader!) {
        group = pid;
        member = child!;
        identity = readProcessIdentity(member);
        throw Object.assign(new Error("denied"), { code: "EPERM" });
      }
    }
    if (sig === 0 && pid === group) checked.resolve();
    return kill(pid, sig);
  });
  if (survives) t.mock.timers.enable({ apis: ["setTimeout"] });
  try {
    let complete = false;
    const result = new HostToolExecutor().exec(spec).then(exit => { complete = true; return exit; });
    await Promise.race([checked.promise, result.then(() => assert.fail("did not check the process group"))]);
    assert.equal(verifyOwnership(member, identity), "live-match");
    if (survives) t.mock.timers.tick(TASK_STOP_BOUND_MS - 1);
    await drain();
    assert.equal(complete, false);
    if (survives) t.mock.timers.tick(1);
    else await stopMember();
    const exit = await result;
    assert.equal(exit.exitCode, 0);
    assert.equal(exit.stopConfirmed, !survives);
  } finally {
    denial.mock.restore();
    if (survives) t.mock.timers.reset();
    await stopMember();
  }
});
