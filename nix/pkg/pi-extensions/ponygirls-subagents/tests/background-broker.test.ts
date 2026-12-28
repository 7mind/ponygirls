import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { mkdirSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import test from "node:test";
import { ToolBroker, type BrokerCaller } from "../src/broker.ts";
import { BwrapToolExecutor, DummyToolExecutor, HostToolExecutor, resolveExe, type ToolExecutor } from "../src/sandbox.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { testDir } from "./test-dirs.ts";

function setup(executor: ToolExecutor, sandbox: boolean) {
  const rootDir = testDir("sa-bg-broker-");
  const workdir = join(rootDir, "work"), tmpDir = join(rootDir, "scratch");
  mkdirSync(workdir); mkdirSync(tmpDir);
  const caller: BrokerCaller = {
    agentId: "one", taskRunId: "first", generation: 1, workdir, writableRoot: workdir,
    grants: { tools: ["read", "grep", "bash"], externalTools: [], repos: [], shell: true, network: false, nesting: false,
      maxDepth: 1, isolation: sandbox ? "sandbox" : "none" },
    sandbox: sandbox ? { readRoots: [], hidePaths: [rootDir], tmpDir } : null,
  };
  const store = new InMemoryRunStore("root");
  const path = dirname(resolveExe("bash"));
  const unused = new DummyToolExecutor();
  const broker = new ToolBroker({ sandbox: sandbox ? executor : unused, host: sandbox ? unused : executor }, store, [path],
    { PATH: path, CHECK: "restricted" }, { PATH: path, CHECK: "host" }, new Set(), { rootDir });
  const launch = (command: string) => broker.spawnBackground(caller, randomUUID(), randomUUID(), { action: "spawn", label: "test", command });
  return { broker, caller, store, launch, unused };
}

for (const sandbox of [false, true]) test(`background jobs use the bash view and expose a readable log (${sandbox ? "bwrap" : "host"})`, async t => {
  const exec = sandbox ? new BwrapToolExecutor() : new HostToolExecutor();
  if (!exec.probe().ok) { t.skip("bwrap unavailable; task view was not exercised"); return; }
  const { launch, broker, caller, unused } = setup(exec, sandbox);
  const command = 'printf "%s\\n" "$PWD" "$CHECK" > output; printf "marker:%s\\n" "$CHECK" >&2';
  const task = await launch(command);
  await task.committed;
  const log = task.runner.summary().logPath;
  assert.equal(task.runner.evidence?.state, "completed", JSON.stringify(task.runner.result()));
  const marker = sandbox ? "restricted" : "host";
  assert.equal(readFileSync(join(caller.workdir, "output"), "utf8"), `${caller.workdir}\n${marker}\n`);
  for (const tool of ["read", "grep"]) {
    const result = await broker.execute(caller, { tool, args: { path: log, pattern: "marker" } });
    assert.ok(result.stdout.includes(`marker:${marker}`), JSON.stringify(result));
  }
  if (sandbox) {
    const attempt = await broker.execute(caller, { tool: "bash", args: { command: `printf append >> '${log}'` } });
    assert.notEqual(attempt.exitCode, 0);
  }
  assert.equal(unused.specs.length, 0);
});

test("unguarded, stale, duplicate and unjournaled launches cannot reach the executor", async () => {
  const exec = new DummyToolExecutor();
  const { broker, caller, store } = setup(exec, false);
  const args = { action: "spawn" as const, label: "test", command: "true" };
  await assert.rejects(broker.spawnBackground({ ...caller, grants: { ...caller.grants, shell: false } }, "a", randomUUID(), args), /POLICY_DENIED/);
  await assert.rejects(broker.spawnBackground({ ...caller, generation: null }, "a", randomUUID(), args), /STALE_GENERATION/);
  await broker.execute(caller, { operationId: "a", tool: "read", args: { path: "." } });
  await assert.rejects(broker.spawnBackground(caller, "a", randomUUID(), args), /DUPLICATE_REQUEST/);
  store.append = () => { throw new Error("intent write failed"); };
  await assert.rejects(broker.spawnBackground(caller, "b", randomUUID(), args), /intent write failed/);
  assert.equal(exec.specs.length, 1);
});

test("failed outcome delivery fences launches but cannot prevent the rest of the batch stopping", async () => {
  const exec = new DummyToolExecutor();
  const { broker, caller, store, launch } = setup(exec, false);
  exec.handler = () => new Promise(() => {});
  await launch("one"); await launch("two");
  store.append = () => { throw new Error("lost storage"); };
  await assert.rejects(broker.cancelJobs(caller.agentId), /lost storage/);
  assert.equal(exec.cancelled.length, 2);
  assert.equal(broker.hasPendingReceipts(), true);
  await assert.rejects(launch("three"), /STORE_FAILED/);
  assert.equal(exec.specs.length, 2);
});
