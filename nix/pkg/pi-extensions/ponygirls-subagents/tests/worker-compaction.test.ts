/**
 * What a worker is given of the parent's compaction settings: the payload field and its checks,
 * the reading of the parent's files, the supervisor's port, and what the worker hands to Pi.
 * The same through a real worker process: worker-compaction-sdk.test.ts.
 */
import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import { mkdirSync, mkdtempSync, rmSync, rmdirSync, writeFileSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { Supervisor } from "../src/supervisor.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { DummyToolExecutor } from "../src/sandbox.ts";
import { DummyWorkspaceManager } from "../src/workspace.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { validateInitializePayload, type WorkerCompaction } from "../src/protocol.ts";
import { parentAgentDir, readParentCompaction } from "../src/parent-compaction.ts";
import { assertPiTakes, compactionOverride } from "../src/worker-compaction.ts";
import type { ResolvedModel } from "../src/types.ts";
import { FakeWorker, TEST_MODEL, bothExecutors, testGovernor, until, type FakeScript } from "./fake-worker.ts";

const INITIALIZE = {
  taskText: "do it",
  profile: "reader",
  instructionHash: "",
  instructions: { contextFiles: [], skills: [] },
  model: { provider: "p", id: "m", thinkingLevel: "low" },
  taskRunId: "t-1",
  executionGeneration: 1,
  workdir: "/tmp",
  readRoots: [],
  writable: false,
  tools: ["read"],
};
const GIVEN: WorkerCompaction = { reserveTokens: 100000, keepRecentTokens: 20000 };

test("initialize.compaction is optional and checked strictly: exact keys, token counts, a thinking level Pi knows, a positive threshold", () => {
  const check = (compaction: unknown) => validateInitializePayload({ ...INITIALIZE, compaction });
  assert.equal(validateInitializePayload(INITIALIZE).ok, true, "absent: the worker's own settings decide");
  for (const good of [GIVEN, { ...GIVEN, reserveTokens: 0, keepRecentTokens: 0 }, { ...GIVEN, summaryTokens: 0 }, { ...GIVEN, summaryTokens: 30000, thinkingLevel: "max", compactAtTokens: 750000 },
    { ...GIVEN, thinkingLevel: "off" }, { ...GIVEN, compactAtTokens: 1 }]) {
    const checked = check(good);
    assert.equal(checked.ok, true, JSON.stringify(good));
    assert.deepEqual(checked.ok && checked.value.compaction, good);
  }
  const refusals: Array<[unknown, RegExp]> = [
    [null, /initialize\.compaction must be an object/],
    ["reserve 100k", /initialize\.compaction must be an object/],
    [[GIVEN], /initialize\.compaction must be an object/],
    [{ keepRecentTokens: 20000 }, /initialize\.compaction\.reserveTokens/],
    [{ reserveTokens: 100000 }, /initialize\.compaction\.keepRecentTokens/],
    [{ ...GIVEN, reserveTokens: -1 }, /initialize\.compaction\.reserveTokens must be a non-negative safe integer/],
    [{ ...GIVEN, reserveTokens: 1.5 }, /initialize\.compaction\.reserveTokens/],
    [{ ...GIVEN, reserveTokens: "100000" }, /initialize\.compaction\.reserveTokens/],
    [{ ...GIVEN, reserveTokens: Number.MAX_SAFE_INTEGER + 1 }, /initialize\.compaction\.reserveTokens/],
    [{ ...GIVEN, keepRecentTokens: -1 }, /initialize\.compaction\.keepRecentTokens must be a non-negative safe integer/],
    [{ ...GIVEN, keepRecentTokens: null }, /initialize\.compaction\.keepRecentTokens/],
    [{ ...GIVEN, summaryTokens: -1 }, /initialize\.compaction\.summaryTokens must be a non-negative safe integer/],
    [{ ...GIVEN, summaryTokens: "30k" }, /initialize\.compaction\.summaryTokens/],
    [{ ...GIVEN, summaryTokens: null }, /initialize\.compaction\.summaryTokens/],
    [{ ...GIVEN, thinkingLevel: "session" }, /initialize\.compaction\.thinkingLevel must be one of off, minimal, low, medium, high, xhigh, max/],
    [{ ...GIVEN, thinkingLevel: 3 }, /initialize\.compaction\.thinkingLevel/],
    [{ ...GIVEN, compactAtTokens: 0 }, /initialize\.compaction\.compactAtTokens must be a positive safe integer/],
    [{ ...GIVEN, compactAtTokens: -750000 }, /initialize\.compaction\.compactAtTokens/],
    [{ ...GIVEN, compactAtTokens: 0.75 }, /initialize\.compaction\.compactAtTokens/],
    [{ ...GIVEN, compactAtTokens: "750k" }, /initialize\.compaction\.compactAtTokens/],
    [{ ...GIVEN, enabled: false }, /initialize\.compaction has an unknown field: enabled/],
    [{ ...GIVEN, modelOverrides: {} }, /initialize\.compaction has an unknown field: modelOverrides/],
  ];
  for (const [bad, reason] of refusals) {
    const checked = check(bad);
    assert.equal(checked.ok, false, JSON.stringify(bad));
    assert.match(checked.ok ? "" : checked.error.message, reason, JSON.stringify(bad));
    assert.equal(checked.ok ? "" : checked.error.code, "INVALID");
  }
});

function parentFiles(t: TestContext) {
  const root = mkdtempSync(join(tmpdir(), "subagents-parent-compaction-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const agentDir = join(root, "agent");
  const cwd = join(root, "project");
  mkdirSync(agentDir);
  mkdirSync(join(cwd, ".pi"), { recursive: true });
  const settingsPath = join(agentDir, "settings.json");
  const projectPath = join(cwd, ".pi", "settings.json");
  const defaultsPath = join(agentDir, "compaction-defaults.json");
  const read = (model: { provider: string; id: string }, projectTrusted = false) => readParentCompaction({ cwd, agentDir, projectTrusted }, model);
  return { cwd, settingsPath, projectPath, defaultsPath, read };
}
const WIDE = { provider: "gateway", id: "wide-1" };
const OTHER = { provider: "gateway", id: "narrow-1" };

test("without files a worker is given what Pi resolves from nothing: its built-in reserve and keep-recent, no limit, no level, no threshold", (t) => {
  const f = parentFiles(t);
  assert.deepEqual(f.read(WIDE), { reserveTokens: 16384, keepRecentTokens: 20000 });
});

test("the parent's settings.json compaction block as Pi resolves it for the worker's model, without `enabled`", (t) => {
  const f = parentFiles(t);
  writeFileSync(f.settingsPath, JSON.stringify({ compaction: { enabled: false, reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000 } }));
  assert.deepEqual(f.read(WIDE), { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000 });
  writeFileSync(f.settingsPath, JSON.stringify({ compaction: { reserveTokens: 100000, keepRecentTokens: 5000, summaryTokens: 0, thinkingLevel: "low" } }));
  assert.deepEqual(f.read(WIDE), { reserveTokens: 100000, keepRecentTokens: 5000, summaryTokens: 0, thinkingLevel: "low" }, "a limit of 0 is set, so it is given");
  // Read at each call: nothing of an earlier reading stays.
  writeFileSync(f.settingsPath, JSON.stringify({ compaction: { reserveTokens: 50000 } }));
  assert.deepEqual(f.read(WIDE), { reserveTokens: 50000, keepRecentTokens: 20000 });
});

test("compaction.modelOverrides applies to the worker's provider and model id and to no other", (t) => {
  const f = parentFiles(t);
  writeFileSync(f.settingsPath, JSON.stringify({ compaction: { reserveTokens: 100000, keepRecentTokens: 20000,
    modelOverrides: { "gateway/wide-1": { reserveTokens: 250000, keepRecentTokens: 40000 } } } }));
  assert.deepEqual(f.read(WIDE), { reserveTokens: 250000, keepRecentTokens: 40000 });
  assert.deepEqual(f.read(OTHER), { reserveTokens: 100000, keepRecentTokens: 20000 });
  assert.deepEqual(f.read({ provider: "elsewhere", id: "wide-1" }), { reserveTokens: 100000, keepRecentTokens: 20000 }, "the key is provider/id");
});

test("the governing session's project settings.json counts only when that project is trusted", (t) => {
  const f = parentFiles(t);
  writeFileSync(f.settingsPath, JSON.stringify({ compaction: { reserveTokens: 100000, summaryTokens: 30000 } }));
  writeFileSync(f.projectPath, JSON.stringify({ compaction: { reserveTokens: 60000, thinkingLevel: "minimal" } }));
  assert.deepEqual(f.read(WIDE, true), { reserveTokens: 60000, keepRecentTokens: 20000, summaryTokens: 30000, thinkingLevel: "minimal" });
  assert.deepEqual(f.read(WIDE, false), { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000 });
  // An untrusted project's file is not read at all: its faults are not this launch's.
  writeFileSync(f.projectPath, "{ not json");
  assert.deepEqual(f.read(WIDE, false), { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000 });
  assert.throws(() => f.read(WIDE, true), (error: Error) => error.message.includes(f.projectPath) && !error.message.includes(f.settingsPath));
});

test("a settings.json that cannot be parsed fails with its path instead of giving Pi's built-in values", (t) => {
  const f = parentFiles(t);
  writeFileSync(f.settingsPath, '{ "compaction": { "reserveTokens": 100000 ');
  assert.throws(() => f.read(WIDE), (error: Error) => error.message.includes(f.settingsPath) && /JSON/.test(error.message));
});

test("a compaction block Pi refuses fails with Pi's reason and the settings file's path", (t) => {
  const f = parentFiles(t);
  for (const [block, reason] of [
    [{ reserveTokens: -1 }, /Invalid compaction\.reserveTokens setting: -1/],
    [{ keepRecentTokens: "20k" }, /Invalid compaction\.keepRecentTokens setting: 20k/],
    [{ summaryTokens: 1.5 }, /Invalid compaction\.summaryTokens setting: 1\.5/],
    [{ thinkingLevel: "session" }, /Invalid compaction\.thinkingLevel setting: session/],
    [{ modelOverrides: { "gateway/wide-1": { reserveTokens: "250k" } } }, /Invalid compaction\.modelOverrides\["gateway\/wide-1"\]\.reserveTokens setting: 250k/],
  ] as const) {
    writeFileSync(f.settingsPath, JSON.stringify({ compaction: block }));
    assert.throws(() => f.read(WIDE), (error: Error) => reason.test(error.message) && error.message.includes(f.settingsPath), JSON.stringify(block));
  }
  // Another model's refused override is not this worker's fault.
  assert.deepEqual(f.read(OTHER), { reserveTokens: 16384, keepRecentTokens: 20000 });
});

test("the defaults file gives the worker's model id its threshold: none without the file or without the id, a fault with the path when it cannot be decoded", (t) => {
  const f = parentFiles(t);
  writeFileSync(f.settingsPath, JSON.stringify({ compaction: { reserveTokens: 100000 } }));
  assert.deepEqual(f.read(WIDE), { reserveTokens: 100000, keepRecentTokens: 20000 }, "no file");
  writeFileSync(f.defaultsPath, JSON.stringify({ version: 1, compactAtTokens: { "wide-1": 750000, "wide-2": 500000 } }));
  assert.deepEqual(f.read(WIDE), { reserveTokens: 100000, keepRecentTokens: 20000, compactAtTokens: 750000 });
  assert.deepEqual(f.read({ provider: "elsewhere", id: "wide-1" }), { reserveTokens: 100000, keepRecentTokens: 20000, compactAtTokens: 750000 }, "by model id, whatever the provider");
  assert.deepEqual(f.read(OTHER), { reserveTokens: 100000, keepRecentTokens: 20000 }, "no entry for the id");
  assert.deepEqual(f.read({ provider: "gateway", id: "toString" }), { reserveTokens: 100000, keepRecentTokens: 20000 }, "an id that names an inherited property has no entry");
  for (const bad of ["{", "[]", '{"version":1}', '{"version":2,"compactAtTokens":{}}', '{"version":1,"compactAtTokens":{"wide-1":"750k"}}', '{"version":1,"compactAtTokens":{"wide-1":0}}',
    '{"version":1,"compactAtTokens":[]}', '{"version":1,"compactAtTokens":{},"more":1}']) {
    writeFileSync(f.defaultsPath, bad);
    assert.throws(() => f.read(WIDE), (error: Error) => error.message.includes(f.defaultsPath), bad);
    assert.throws(() => f.read(OTHER), (error: Error) => error.message.includes(f.defaultsPath), `${bad}: also for a model the file would not name`);
  }
  // A path that is there but cannot be read as a file is a fault too, not "no file".
  rmSync(f.defaultsPath);
  mkdirSync(f.defaultsPath);
  assert.throws(() => f.read(WIDE), (error: Error) => error.message.includes(f.defaultsPath));
});

test("a settings file that cannot be locked fails the reading with its path: Pi reads each file under a lock beside it", (t) => {
  const f = parentFiles(t);
  writeFileSync(f.settingsPath, JSON.stringify({ compaction: { reserveTokens: 100000 } }));
  // How Pi's settings storage holds its lock: a directory beside the file, fresh, so not taken for a stale one.
  const lock = `${f.settingsPath}.lock`;
  mkdirSync(lock);
  let held = true;
  t.after(() => { if (held) rmdirSync(lock); });
  assert.throws(() => f.read(WIDE), (error: Error) => error.message.includes(f.settingsPath) && /lock/i.test(error.message));
  rmdirSync(lock);
  held = false;
  assert.deepEqual(f.read(WIDE), { reserveTokens: 100000, keepRecentTokens: 20000 }, "released: the same file is read");
});

test("the agent directory is Pi's own resolution of it, made absolute: a leading ~ expanded, a relative value taken from the working directory", (t) => {
  const before = process.env["PI_CODING_AGENT_DIR"];
  t.after(() => {
    if (before === undefined) delete process.env["PI_CODING_AGENT_DIR"];
    else process.env["PI_CODING_AGENT_DIR"] = before;
  });
  process.env["PI_CODING_AGENT_DIR"] = "~/alt";
  assert.equal(parentAgentDir(), join(homedir(), "alt"));
  process.env["PI_CODING_AGENT_DIR"] = "relative/agent";
  assert.equal(parentAgentDir(), resolve(process.cwd(), "relative/agent"));
  process.env["PI_CODING_AGENT_DIR"] = "/somewhere/else/agent";
  assert.equal(parentAgentDir(), "/somewhere/else/agent");
  delete process.env["PI_CODING_AGENT_DIR"];
  assert.equal(parentAgentDir(), join(homedir(), ".pi", "agent"), "without the variable: Pi's default directory");
});

test("the reading refuses an agent directory that is not absolute and names it: its two files would be looked for in two places", (t) => {
  const f = parentFiles(t);
  for (const agentDir of ["~/alt", "relative/agent", ".", ""]) {
    assert.throws(() => readParentCompaction({ cwd: f.cwd, agentDir, projectTrusted: false }, WIDE),
      (error: Error) => /agent directory/.test(error.message) && /absolute/.test(error.message) && error.message.includes(`"${agentDir}"`), JSON.stringify(agentDir));
  }
});

/** Records what each launched worker was sent at initialization. */
class RecordingWorker extends FakeWorker {
  readonly initialized: Array<Record<string, unknown>> = [];
  override async request(operation: string, payload: unknown, opts?: { taskRunId?: string; generation?: number }): Promise<unknown> {
    if (operation === "initialize") this.initialized.push(payload as Record<string, unknown>);
    return super.request(operation, payload, opts);
  }
}

/** `scripts`: what the first, second, ... launched worker does; a worker beyond the list settles with a text. */
function supervised(t: TestContext, workerCompaction: ((model: ResolvedModel) => WorkerCompaction) | undefined, scripts: FakeScript[] = []) {
  const dir = mkdtempSync(join(tmpdir(), "subagents-worker-compaction-"));
  const policy = defaultSupervisorPolicy();
  policy.allowedModels = [{ provider: "test", id: "override" }, { provider: "test", id: "reviewer" }];
  const workers: RecordingWorker[] = [];
  const sup = new Supervisor({
    rootId: "root-1", governor: testGovernor, rootDir: dir, store: new InMemoryRunStore("root-1"), policy,
    schedulerLimits: { maxRunnable: 4, maxResidentWorkers: 8, maxOpenAgents: 32 },
    executors: bothExecutors(new DummyToolExecutor()), workspace: new DummyWorkspaceManager(),
    workerFactory: () => { const worker = new RecordingWorker(scripts[workers.length] ?? "settle-text"); workers.push(worker); return worker; },
    ...(workerCompaction === undefined ? {} : { workerCompaction }),
  });
  t.after(async () => { await sup.shutdown(); rmSync(dir, { recursive: true, force: true }); });
  return { sup, workers };
}
const CHILD_MODEL = { provider: "test", id: "override", thinkingLevel: "high" };

test("each launched worker is sent what the port returns for the worker's own model, resolved again at a reload", async (t) => {
  const asked: ResolvedModel[] = [];
  let reserveTokens = 100000;
  const { sup, workers } = supervised(t, (model) => {
    asked.push({ ...model });
    return model.id === "override" ? { reserveTokens, keepRecentTokens: 20000, summaryTokens: 30000, compactAtTokens: 750000 } : { reserveTokens: 1, keepRecentTokens: 1 };
  });
  assert.notDeepEqual(CHILD_MODEL, TEST_MODEL, "the child's model is not the governing one");
  const child = await sup.spawn("governor", { taskName: "child", message: "work", profile: "reader", model: CHILD_MODEL }, "spawn");
  await until(() => sup.list("governor")[0]?.taskOutcome === "succeeded", 5000, "first settlement");
  assert.deepEqual(asked, [CHILD_MODEL]);
  assert.equal(workers.length, 1);
  assert.deepEqual(workers[0]!.initialized.map((payload) => [payload["model"], payload["compaction"]]),
    [[CHILD_MODEL, { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000, compactAtTokens: 750000 }]]);

  // A reload is a new launch: the files may have changed since the first one.
  await sup.evictWorker("governor", child.agentId);
  reserveTokens = 250000;
  const second = await sup.sendMessage("governor", child.agentId, "task", "again", {}, "again");
  const wait = await sup.wait("governor", 0, 2000, [{ agentId: child.agentId, taskRunId: second.taskRunId! }], "all_settled");
  assert.equal(wait.completed, true, `reloaded task never settled (reason ${wait.reason})`);
  assert.deepEqual(asked, [CHILD_MODEL, CHILD_MODEL]);
  assert.equal(workers.length, 2);
  assert.deepEqual(workers[1]!.initialized.map((payload) => [payload["model"], payload["taskText"], payload["compaction"]]),
    [[CHILD_MODEL, null, { reserveTokens: 250000, keepRecentTokens: 20000, summaryTokens: 30000, compactAtTokens: 750000 }]]);
  for (const worker of workers) assert.equal(validateInitializePayload(worker.initialized[0]).ok, true);
});

test("a gate reviewer's worker is sent what the port returns for the reviewer's model", async (t) => {
  const { sup, workers } = supervised(t, (model) => ({ reserveTokens: model.id === "reviewer" ? 250000 : 100000, keepRecentTokens: 20000 }), ["settle-text", "gate"]);
  await sup.spawn("governor", { taskName: "gated", message: "work", profile: "reader", model: CHILD_MODEL,
    gate: { model: { provider: "test", id: "reviewer" }, thinkingLevel: "low", prompt: "Accept only correct work.", maxRounds: 3 } }, "spawn");
  await until(() => sup.list("governor")[0]?.taskOutcome === "passed", 5000, "gate pass");
  assert.deepEqual(workers.map((worker) => worker.initialized.map((payload) => [(payload["model"] as ResolvedModel).id, payload["compaction"]])), [
    [["override", { reserveTokens: 100000, keepRecentTokens: 20000 }]],
    [["reviewer", { reserveTokens: 250000, keepRecentTokens: 20000 }]],
  ]);
});

test("a supervisor without the port sends no compaction field", async (t) => {
  const { sup, workers } = supervised(t, undefined);
  await sup.spawn("governor", { taskName: "child", message: "work", profile: "reader", model: CHILD_MODEL }, "spawn");
  await until(() => sup.list("governor")[0]?.taskOutcome === "succeeded", 5000, "settlement");
  assert.equal(workers.length, 1);
  assert.equal(workers[0]!.initialized.length, 1);
  assert.equal(Object.hasOwn(workers[0]!.initialized[0]!, "compaction"), false);
});

test("a port that throws fails the start or the reload visibly with its text; no worker is made and no capacity stays held", async (t) => {
  const fault = "Cannot read /home/alice/.pi/agent/settings.json: Unexpected end of JSON input";
  let faulty = true;
  const { sup, workers } = supervised(t, () => {
    if (faulty) throw new Error(fault);
    return GIVEN;
  });
  // As for every fault of a launch: the caller is told, and the agent stays listed with a failed task run.
  await assert.rejects(() => sup.spawn("governor", { taskName: "child", message: "work", profile: "reader", model: CHILD_MODEL }, "spawn"), (error: Error) => error.message === fault);
  const child = sup.list("governor")[0]!;
  assert.equal(sup.list("governor").length, 1);
  assert.equal(child.taskOutcome, "failed");
  const result = sup.read("governor", child.id, "result", 0, 10, null).result;
  assert.equal(result?.outcome, "failed");
  assert.equal(result?.detail, fault);
  assert.equal(workers.length, 0, "no worker process was made");
  const capacity = sup.admissionScheduler.snapshot();
  assert.deepEqual([capacity.runnable, capacity.resident], [0, 0], JSON.stringify(capacity));

  // The same agent starts once the fault is repaired: nothing of the failed launch is in the way.
  faulty = false;
  const next = await sup.sendMessage("governor", child.id, "task", "again", {}, "again");
  const wait = await sup.wait("governor", 0, 2000, [{ agentId: child.id, taskRunId: next.taskRunId! }], "all_settled");
  assert.equal(wait.completed, true, `task after the repair never settled (reason ${wait.reason})`);
  assert.equal(workers.length, 1);
  assert.deepEqual(workers[0]!.initialized[0]!["compaction"], GIVEN);

  // A fault at a reload ends the task that needed the reload, again without a worker.
  await sup.evictWorker("governor", child.id);
  faulty = true;
  const third = await sup.sendMessage("governor", child.id, "task", "once more", {}, "once-more");
  const failed = await sup.wait("governor", 0, 2000, [{ agentId: child.id, taskRunId: third.taskRunId! }], "all_settled");
  assert.equal(failed.completed, true, `task whose reload failed never settled (reason ${failed.reason})`);
  const reload = sup.read("governor", child.id, "result", 0, 10, third.taskRunId!).result;
  assert.deepEqual([reload?.outcome, reload?.detail], ["failed", `reload failed: ${fault}`]);
  assert.equal(workers.length, 1, "no second worker process was made");
  const after = sup.admissionScheduler.snapshot();
  assert.deepEqual([after.runnable, after.resident], [0, 0], JSON.stringify(after));
});

test("a port that returns what the payload check refuses fails the start before a worker is made", async (t) => {
  const { sup, workers } = supervised(t, () => ({ reserveTokens: -1, keepRecentTokens: 20000 }));
  const refusal = /initialize\.compaction\.reserveTokens must be a non-negative safe integer/;
  await assert.rejects(() => sup.spawn("governor", { taskName: "child", message: "work", profile: "reader", model: CHILD_MODEL }, "spawn"), refusal);
  const child = sup.list("governor")[0]!;
  assert.equal(child.taskOutcome, "failed");
  assert.match(sup.read("governor", child.id, "result", 0, 10, null).result?.detail ?? "", refusal);
  assert.equal(workers.length, 0);
});

test("what the worker hands to Pi: the given values, and for a threshold the window holds the reserve window - threshold", () => {
  assert.deepEqual(compactionOverride(GIVEN, 1000000), { reserveTokens: 100000, keepRecentTokens: 20000 });
  assert.deepEqual(compactionOverride({ ...GIVEN, summaryTokens: 30000, thinkingLevel: "low" }, 272000), { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000, thinkingLevel: "low" });
  const withThreshold = { ...GIVEN, summaryTokens: 0, compactAtTokens: 750000 };
  assert.deepEqual(compactionOverride(withThreshold, 1000000), { reserveTokens: 250000, keepRecentTokens: 20000, summaryTokens: 0 });
  assert.deepEqual(compactionOverride(withThreshold, 766384), { reserveTokens: 16384, keepRecentTokens: 20000, summaryTokens: 0 }, "threshold equal to the window less Pi's built-in reserve");
  for (const window of [766383, 400000, 272000, 0, -1, Number.NaN, Number.POSITIVE_INFINITY, undefined, null, "1000000", 1000000.5]) {
    assert.deepEqual(compactionOverride(withThreshold, window), { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 0 }, `window ${String(window)}: the given reserve stands`);
  }
  assert.equal(Object.hasOwn(compactionOverride(withThreshold, 1000000), "compactAtTokens"), false, "the threshold itself is not a setting of Pi");
});

test("a worker refuses settings its Pi cannot take: no check function in the package, or a value the check refuses", () => {
  const accepting = { getCompactionSettingsOverrideError: (): string | undefined => undefined };
  assert.doesNotThrow(() => assertPiTakes(GIVEN, accepting));
  assert.throws(() => assertPiTakes(GIVEN, {}), /this Pi has no compaction_settings event/);
  assert.throws(() => assertPiTakes(GIVEN, { getCompactionSettingsOverrideError: "yes" }), /this Pi has no compaction_settings event/);
  const seen: unknown[] = [];
  const refusing = { getCompactionSettingsOverrideError: (override: unknown): string | undefined => { seen.push(override); return "invalid thinkingLevel: max, expected one of off, low"; } };
  assert.throws(() => assertPiTakes({ ...GIVEN, thinkingLevel: "max", compactAtTokens: 750000 }, refusing), /Pi refuses the given compaction settings: invalid thinkingLevel: max, expected one of off, low/);
  assert.deepEqual(seen, [{ reserveTokens: 100000, keepRecentTokens: 20000, thinkingLevel: "max" }], "Pi's check sees what the handler returns without a threshold");
});
