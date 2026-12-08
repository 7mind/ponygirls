import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { createEventBus } from "@earendil-works/pi-coding-agent";
import { hostChildContext, registerChildContext, requestChildContextEvidence } from "../../child-context/contract.ts";
import { MAX_INSTRUCTION_BYTES } from "../src/instructions.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { InMemoryRunStore } from "../src/store.ts";
import { Supervisor, TOOL_RESULT_MAX } from "../src/supervisor.ts";
import { CtlWorker, gateSpec } from "./ctl-worker.ts";
import { testGovernor, until } from "./fake-worker.ts";
import { buildLabel } from "./fixtures/build-label.ts";

for (const hostFirst of [true, false]) test(`child context registration, inspection and teardown are scoped (host first: ${hostFirst})`, () => {
  const bus = createEventBus(), source = buildLabel(false, true)();
  const scope = { rootSessionId: "build", cwd: "/project" };
  const host = hostChildContext(bus, id => id === source.id ? [] : undefined);
  const otherSession = { ...scope, rootSessionId: "other" }, otherDir = { ...scope, cwd: "/other" };
  const wrong = { ...source, id: "other-label" };
  const refusals: string[] = [];
  const clearSession = registerChildContext(bus, otherSession, wrong, assert.fail);
  const clearDir = registerChildContext(bus, otherDir, wrong, assert.fail);
  if (hostFirst) host.attach(scope);
  assert.equal(host.current(), undefined);
  const stop = registerChildContext(bus, scope, source, assert.fail);
  const rejected = registerChildContext(bus, scope, wrong, reason => refusals.push(reason));
  if (!hostFirst) {
    assert.deepEqual(refusals, []);
    host.attach(scope);
  }
  assert.equal(refusals.length, 1);
  assert.match(refusals[0], /occupied/);
  const first = host.current(); assert.equal(first?.id, source.id);
  assert.deepEqual(requestChildContextEvidence(bus, scope, source.id), []);
  assert.equal(requestChildContextEvidence(bus, otherSession, source.id), undefined);
  assert.equal(requestChildContextEvidence(bus, otherDir, source.id), undefined);
  host.attach(otherDir);
  assert.equal(host.current()?.id, wrong.id);
  host.attach(scope);
  assert.notEqual(host.current(), first);
  assert.equal(host.current()?.id, source.id);
  assert.equal(refusals.length, 1, "a refused contributor must not retry on attach");
  stop(); assert.equal(host.current(), undefined);
  const stopAgain = registerChildContext(bus, scope, source, assert.fail);
  stop(); rejected(); assert.equal(host.current()?.id, source.id);
  stopAgain(); clearDir(); clearSession(); host.close();
  assert.equal(requestChildContextEvidence(bus, scope, source.id), undefined);
});

test("registrations without a host do not compete, and withdrawing one leaves only the live offer", () => {
  const bus = createEventBus(), scope = { rootSessionId: "no-host", cwd: "/project" };
  const first = buildLabel(false, true)(), second = { ...first, id: "second" };
  const refusals: string[] = [];
  const stopFirst = registerChildContext(bus, scope, first, reason => refusals.push(reason));
  const stopSecond = registerChildContext(bus, scope, second, reason => refusals.push(reason));
  stopFirst();
  const host = hostChildContext(bus, () => undefined);
  host.attach(scope);
  assert.deepEqual(refusals, []);
  assert.equal(host.current()?.id, second.id);
  stopFirst(); assert.equal(host.current()?.id, second.id);
  stopSecond(); assert.equal(host.current(), undefined);
  host.close();
});

for (const phase of ["startup", "access"]) test(`re-registering the same contributor cannot authorize a pending ${phase} read`, async t => {
  const root = mkdtempSync(join(tmpdir(), "label-lease-")), cwd = join(root, "project");
  mkdirSync(join(cwd, "pkg"), { recursive: true });
  writeFileSync(join(cwd, "BUILD_LABEL"), "release");
  writeFileSync(join(cwd, "pkg", "BUILD_LABEL"), "package");
  writeFileSync(join(cwd, "pkg", "data"), "value");
  const scope = { rootSessionId: "lease", cwd };
  const bus = createEventBus(), host = hostChildContext(bus, () => undefined), source = buildLabel(true, true)();
  host.attach(scope);
  let stop = registerChildContext(bus, scope, source, assert.fail);
  const workers: CtlWorker[] = [];
  const sup = new Supervisor({ rootId: scope.rootSessionId, rootDir: join(root, "store"), policy: defaultSupervisorPolicy(),
    governor: () => ({ ...testGovernor(), cwd }), childContext: host.current,
    workerFactory: ({ agentId }) => { const w = new CtlWorker(agentId); workers.push(w); return w; },
  });
  const paused = Promise.withResolvers<void>(), finish = Promise.withResolvers<void>();
  t.after(async () => { finish.resolve(); try { await sup.shutdown(); } finally { stop(); host.close(); rmSync(root, { recursive: true, force: true }); } });
  let pause = phase === "startup";
  const read = sup.toolBroker.readWorkspace.bind(sup.toolBroker);
  t.mock.method(sup.toolBroker, "readWorkspace", async (...args: Parameters<typeof read>) => {
    const files = await read(...args);
    if (pause) { paused.resolve(); await finish.promise; }
    return files;
  });
  const replaceWhilePending = async (outcome: Promise<unknown>) => {
    assert.equal(await Promise.race([paused.promise.then(() => "paused"), outcome.then(() => "returned")]), "paused");
    stop(); stop = registerChildContext(bus, scope, source, assert.fail); pause = false; finish.resolve();
  };
  const spawn = () => sup.spawn("governor", { taskName: "label", profile: "reader", isolation: "none", message: "Read." }, "launch");
  if (phase === "startup") {
    const attempt = spawn();
    const denied = assert.rejects(attempt, { code: "POLICY_DENIED" });
    await replaceWhilePending(denied);
    await denied;
    assert.deepEqual(sup.list("governor"), []);
    assert.equal(workers.length, 0);
  }
  await spawn();
  assert.deepEqual(workers[0].init?.instructions, { skills: [], contextFiles: [{ path: join(cwd, "BUILD_LABEL"), content: "release" }] });
  const load = () => workers[0].call("read", { path: "pkg/data" });
  if (phase === "access") {
    pause = true;
    const result = load();
    await replaceWhilePending(result);
    assert.deepEqual(await result, { content: "value", isError: false });
    assert.ok(!sup.runStore.readSince(0, Infinity).records.some(r => r.kind === "agent.context_offered"));
  }
  assert.equal((await load()).content, "Build: package\nvalue");
});

test("the startup limit covers contributed files and explicitly selected skills together", async t => {
  const root = mkdtempSync(join(tmpdir(), "label-size-")), cwd = join(root, "project");
  mkdirSync(cwd);
  const text = "x".repeat(MAX_INSTRUCTION_BYTES / 2);
  writeFileSync(join(cwd, "BUILD_LABEL"), text);
  const skill = { name: "compile", description: text, filePath: join(cwd, "SKILL.md"), baseDir: cwd, disableModelInvocation: false };
  const label = buildLabel(true, false)();
  let loaded = true;
  const sup = new Supervisor({ rootId: "size", rootDir: join(root, "store"), policy: defaultSupervisorPolicy(), childContext: () => loaded ? label : undefined,
    governor: () => ({ ...testGovernor(), cwd, instructions: { contextFiles: [], skills: [skill] } }), workerFactory: ({ agentId }) => new CtlWorker(agentId) });
  t.after(async () => { try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const spawn = (name: string, skills: string[]) => sup.spawn("governor", { taskName: name, profile: "reader", isolation: "none", message: "Read.", skills }, name);
  await assert.rejects(spawn("both", [skill.name]), { code: "PAYLOAD_TOO_LARGE" });
  assert.deepEqual(sup.list("governor"), []);
  await spawn("only-label", []);
  loaded = false; await spawn("only-skill", [skill.name]);
});

test("build label inspection finds unconfirmed installations on open, settled recipients by full task path", async t => {
  const root = mkdtempSync(join(tmpdir(), "label-recipients-")), store = join(root, "store");
  const file = join(root, "BUILD_LABEL"); writeFileSync(file, "release");
  const label = buildLabel(true, false), scope = { rootSessionId: "recipients", cwd: root };
  const workers = new Map<string, CtlWorker>();
  const sup = new Supervisor({ rootId: scope.rootSessionId, rootDir: store, governor: () => ({ ...testGovernor(), cwd: root }),
    policy: { ...defaultSupervisorPolicy(), nesting: true, maxDepth: 2, allowedModels: [gateSpec().model] }, childContext: label,
    workerFactory: ({ agentId }) => { const w = new CtlWorker(agentId); w.sessionFile = join(store, "sessions", agentId, "worker.jsonl"); workers.set(agentId, w); return w; } });
  const bus = createEventBus(), host = hostChildContext(bus, id => sup.childContextEvidence(id));
  host.attach(scope);
  t.after(async () => { try { await sup.shutdown(); } finally { host.close(); rmSync(root, { recursive: true, force: true }); } });
  const work = { taskName: "build", profile: "reader", isolation: "none", message: "Read." } as const;
  const parent = await sup.spawn("governor", { ...work, review: gateSpec() }, "parent");
  const child = await sup.spawn(parent.agentId, work, "child");
  await sup.close("governor", child.agentId, "close");
  const reviewer = sup.list("governor").find(row => row.managedGateFor === parent.taskRunId);
  assert.ok(reviewer);
  workers.get(parent.agentId)!.settle();
  await until(() => sup.list("governor").some(row => row.id === reviewer.id && row.observed === "running"));
  const rows = requestChildContextEvidence(bus, scope, label().id);
  assert.ok(rows);
  assert.deepEqual(Object.fromEntries(rows.map(r => [r.path, [r.agentId, r.kind, r.desiredLifecycle, r.observed, r.installedHashes]])), {
    "/root/build": [parent.agentId, "ordinary", "open", "settled", [null]],
    "/root/build/build": [child.agentId, "ordinary", "closed", "settled", [null]],
    [reviewer.path]: [reviewer.id, "reviewer", "open", "running", [null]],
  });
  const unconfirmed = rows.filter(r => r.desiredLifecycle === "open" && r.observed === "settled" && r.startupPaths.includes(file) && !r.installedHashes.includes(r.expectedHash));
  assert.deepEqual(unconfirmed.map(r => r.path), [parent.path]);
  assert.deepEqual(workers.get(reviewer.id)!.init!.instructions, { skills: [], contextFiles: [] });
});

test("a build label receipt replays without a contributor, but not for a closed execution or an undeliverable fragment", async t => {
  const root = mkdtempSync(join(tmpdir(), "label-receipt-")), cwd = join(root, "project");
  mkdirSync(join(cwd, "pkg"), { recursive: true });
  const label = join(cwd, "pkg", "BUILD_LABEL");
  writeFileSync(label, "release"); writeFileSync(join(cwd, "pkg", "data"), "value");
  const store = new InMemoryRunStore("receipt"), workers: CtlWorker[] = [];
  const options = { rootId: "receipt", rootDir: join(root, "store"), policy: defaultSupervisorPolicy(), governor: () => ({ ...testGovernor(), cwd }) };
  const sup = new Supervisor({ ...options, store, childContext: buildLabel(false, true), workerFactory: ({ agentId }) => { const w = new CtlWorker(agentId); workers.push(w); return w; } });
  t.after(async () => { try { await sup.shutdown(); } finally { rmSync(root, { recursive: true, force: true }); } });
  const child = await sup.spawn("governor", { taskName: "label", profile: "reader", isolation: "none", message: "Read." }, "launch");
  const worker = workers[0], reply = await worker.call("read", { path: "pkg/data" });
  assert.equal(reply.content, "Build: release\nvalue");
  assert.ok("contextRevision" in reply && typeof reply.contextRevision === "number");
  const ack = async () => {
    worker.fire("context_accepted", { revision: reply.contextRevision });
    await new Promise<void>(resolve => setImmediate(resolve));
  };
  worker.generation++; await ack(); worker.generation--;
  const run = worker.taskRunId; worker.taskRunId = "other"; await ack(); worker.taskRunId = run;
  const evidence = () => sup.childContextEvidence("build-label")[0];
  const other = () => sup.childContextEvidence("other-label")[0];
  assert.deepEqual([evidence().pendingOffers, evidence().acceptedKeys], [1, []]);
  assert.deepEqual([other().pendingOffers, other().acceptedKeys], [0, []]);
  await ack(); await ack();
  assert.deepEqual([evidence().pendingOffers, evidence().acceptedKeys], [0, [label]]);
  assert.deepEqual([other().pendingOffers, other().acceptedKeys], [0, []]);
  await sup.close("governor", child.agentId, "end");
  await sup.shutdown();
  const records = store.readSince(0, Infinity).records;
  const offer = records.find(r => r.kind === "agent.context_offered"), receipts = records.filter(r => r.kind === "agent.context_accepted");
  assert.ok(offer); assert.equal(receipts.length, 1);
  const [receipt] = receipts;
  assert.ok(records.some(r => r.kind === "agent.closed" && r.seq > receipt.seq));
  for (const change of ["none", "after close", "oversized", "wrong generation"]) await t.test(change, async () => {
    const target = new InMemoryRunStore("receipt");
    let revision: number | undefined;
    for (const record of change === "after close" ? [...records.filter(r => r !== offer && r !== receipt), offer, receipt] : records) {
      const body = structuredClone(record.body);
      if (record === offer && change === "oversized") body.fragments = [{ ...(body.fragments as object[])[0], text: "x".repeat(TOOL_RESULT_MAX + 1) }];
      if (record === receipt) { assert.ok(revision); body.revision = revision; if (change === "wrong generation") body.generation = Number(body.generation) + 1; }
      const entry = target.append(record.kind, body);
      if (record === offer) revision = entry.seq;
    }
    let restored: Supervisor | undefined;
    const open = () => restored = new Supervisor({ ...options, store: target });
    try {
      if (change !== "none") { assert.throws(open, { code: "RECOVERY_CORRUPT" }); return; }
      const [row] = open().childContextEvidence("build-label");
      assert.deepEqual([row.desiredLifecycle, row.observed, row.acceptedKeys, row.pendingOffers], ["closed", "settled", [label], 0]);
    } finally { await restored?.shutdown(); }
  });
});
