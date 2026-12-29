import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import test, { type TestContext } from "node:test";
import { serialize } from "node:v8";
import { CheckPrefix } from "../src/broker.ts";
import { normalizeGateSpec, type GateCheckSpec } from "../src/gate.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { MAX_PAYLOAD_BYTES, MAX_TEXT_BYTES, validateInitializePayload } from "../src/protocol.ts";
import { BwrapToolExecutor, HostToolExecutor, resolveExe, type ToolJobResult } from "../src/sandbox.ts";
import { FileRunStore } from "../src/store.ts";
import { GitWorkspaceManager } from "../src/workspace.ts";
import { approve, blocked, gateSpec, mkSup, revise, terminals } from "./ctl-worker.ts";
import { testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const ok = { exitCode: 0, stdout: "", stderr: "", signal: null, truncated: false, timedOut: false };
const long = { id: "long", command: "true", timeoutMs: 650_000 };
const digest = { id: "short", command: "true", digest: "report" };
const turn = () => new Promise<void>(resolve => setImmediate(resolve));

async function candidate(t: TestContext, checks: GateCheckSpec[], sandbox = false, run?: true) {
  const repo = testDir("gate-work-"), dir = testDir("gate-stream-");
  const git = (...args: string[]) => execFileSync("git", ["-C", repo, ...args], { timeout: 5000 });
  git("init", "-q");
  git("-c", "user.name=test", "-c", "user.email=test@example.invalid", "commit", "-qm", "base", "--allow-empty");
  const open = (ceiling?: number) => mkSup({ dir, store: new FileRunStore(dir, "root-1"), workspace: new GitWorkspaceManager(),
    governor: () => ({ ...testGovernor(), cwd: repo }), policy: p => {
      p.gateCheckTimeoutCeilingMs = ceiling ?? 7200000;
      p.backgroundTasks = { perAgent: 1, total: 1, maxLifetimeMs: 100000, logMaxBytes: 64 };
      p.repos = [{ repoId: "repo", checkoutPath: repo, readRoots: [repo], allowWriters: true }];
    } });
  const h = open();
  t.after(() => h.sup.shutdown());
  const g = await h.sup.spawn("governor", { taskName: "checks", message: "make changes", profile: "writer",
    ...(sandbox ? { isolation: "sandbox", repoId: "repo" } : { isolation: "none" }), gate: { ...gateSpec(), checks, ...(run ? { run } : {}) } }, "start");
  const reviewerId = h.sup.gateController.inspect(g.taskRunId)!.reviewerId!;
  return { ...h, ...g, open, reviewerId, writer: h.byAgent(g.agentId)[0]!,
    review: () => h.byAgent(reviewerId).at(-1)?.initText,
    evidence: () => h.sup.gateController.inspect(g.taskRunId)!.evidence,
    records: () => h.sup.runStore.readSince(0, 1000).records };
}

test("policy bounds the effective timeout, including omission; malformed digest requests never enter a gate", () => {
  const p = defaultSupervisorPolicy();
  p.allowedModels = null;
  const check = (c: GateCheckSpec) => normalizeGateSpec({ ...gateSpec(), checks: [c] }, p);
  const rejected = check(long);
  assert.ok(!rejected.ok);
  assert.match(rejected.error.message, /600000/);
  p.gateCheckTimeoutCeilingMs = 50;
  assert.ok(!check(digest).ok);
  assert.ok(check({ ...long, timeoutMs: 1 }).ok);
  assert.ok(check({ ...long, timeoutMs: 50 }).ok);
  for (const timeoutMs of [0, 0.1, 51, null]) assert.ok(!check({ ...long, timeoutMs: timeoutMs as number }).ok);
  for (const name of ["", "bad name", "./a\0", "./" + "é".repeat(2048)]) {
    assert.ok(!check({ ...long, timeoutMs: 30, digest: name }).ok);
  }
});

test("streamed deadlines allow >10 minutes; default and explicit deadlines abort only when due", async t => {
  const h = await candidate(t, [long, digest, { ...digest, id: "tiny", timeoutMs: 25 }]);
  const release = Promise.withResolvers<typeof ok>();
  h.executors.host.handler = spec => {
    if (spec.argv[2] !== "true") return ok;
    return h.executors.host.specs.length === 1 ? release.promise : new Promise(() => {});
  };
  t.mock.timers.enable({ apis: ["setTimeout", "Date"], now: Date.now() });
  h.writer.settle();
  await turn();
  const specs = h.executors.host.specs;
  t.mock.timers.tick(600001);
  assert.equal(specs[0]!.task!.signal.aborted, false);
  release.resolve(ok);
  await turn();
  for (const [index, limit] of [[1, 120000], [3, 25]] as const) {
    const signal = specs[index]!.task!.signal;
    t.mock.timers.tick(limit - 1);
    assert.equal(signal.aborted, false);
    t.mock.timers.tick(1);
    assert.equal(signal.aborted, true);
    await turn();
  }
  assert.deepEqual(h.evidence().map(e => [e.exitCode, e.streamed!.signal, e.streamed!.timedOut]),
    [[0, null, false], [null, "SIGKILL", true], [null, "SIGKILL", true]]);
});

test("the live check prefix retains less than one input chunk even before final formatting", () => {
  const prefix = new CheckPrefix();
  const chunkBytes = 64 * 1024;
  for (let i = 0; i < 128; i++) {
    prefix.append(Buffer.alloc(chunkBytes, i));
    // Measure the accumulator's retained state, not process RSS or the sliced result.
    assert.ok(serialize(prefix).byteLength < chunkBytes);
  }
  assert.equal(prefix.text().slice(0, 4000), "\0".repeat(4000));
});

function expectEvidence(prompt: string, rows: [id: string, exitCode: number | null, output: string, ...rest: string[]][]) {
  let cursor = 0;
  for (const [id, code, output, ...rest] of rows) {
    const start = prompt.indexOf(id, cursor);
    assert.ok(start >= cursor, id);
    const body = prompt.indexOf(output, start + id.length);
    assert.ok(body > start, id);
    assert.equal(prompt.slice(start + id.length, body).match(/-?\d+|null/)?.[0], String(code), id);
    cursor = body + output.length;
    for (const part of rest) {
      const next = prompt.indexOf(part, cursor);
      assert.ok(next >= cursor, id);
      cursor = next + part.length;
    }
  }
}

test("one mixed round preserves the legacy 600000 route, grouped output, record and evidence; long output stays bounded", async t => {
  const legacy = { id: "old", command: "legacy", timeoutMs: 600000 };
  const h = await candidate(t, [legacy, long, digest]);
  const chunk = Buffer.from("é".repeat(32768));
  const summary = "summary:" + "x".repeat(5000);
  h.executors.host.handler = spec => {
    if (spec.argv[2] === "legacy") return { ...ok, stdout: "out", stderr: "err" };
    if (spec.argv[2] !== "true") spec.task!.output(Buffer.from(JSON.stringify({ status: "ran", text: summary }) + "\n"), "stdout");
    else {
      spec.task!.output(Buffer.from("error"), "stderr");
      for (let i = 0; i < 128; i++) spec.task!.output(Buffer.from(chunk), "stdout");
      spec.task!.output(Buffer.from("end"), "stdout");
    }
    return ok;
  };
  h.writer.settle();
  await until(() => !!h.review());
  const specs = h.executors.host.specs;
  assert.deepEqual(specs.map(s => !!s.task), [false, true, true, true]);
  const legacyRow = { id: "old", exitCode: 0, output: "out\n[stderr]\nerr" };
  assert.deepEqual(h.evidence()[0], { ...legacyRow, round: 1 });
  const rows = h.records().find(r => r.kind === "gate.evidence")!.body.evidence as unknown[];
  assert.deepEqual(rows[0], legacyRow);
  const [big, short] = h.evidence().slice(1);
  assert.equal(big!.output, "é".repeat(2000));
  assert.ok(big!.streamed!.logCut);
  assert.equal(statSync(big!.streamed!.logPath).size, 64);
  assert.equal(readFileSync(big!.streamed!.logPath).subarray(0, 5).toString(), "error");
  expectEvidence(h.review()!, [
    [legacy.id, 0, legacyRow.output], [long.id, 0, "é".repeat(4000), big!.streamed!.logPath],
    [digest.id, 0, summary, short!.streamed!.logPath],
  ]);
  assert.ok(h.review()!.length < 16000);
  assert.ok(JSON.stringify(rows).length < 16000);
});

for (const sandbox of [false, true]) test(`real ${sandbox ? "sandbox" : "host"} digest reads its log in the check view, reviewers retain their own view`, async t => {
  const real = sandbox ? new BwrapToolExecutor() : new HostToolExecutor();
  if (!real.probe().ok) { t.skip("bubblewrap unavailable"); return; }
  const h = await candidate(t, [{ ...digest, command: "echo payload; exit 7" }, { ...long, command: "printf '%09000d\\nlast-line' 0" }], sandbox);
  const programs = join(h.workdir, ".pi", "digests");
  mkdirSync(programs, { recursive: true });
  const sentinel = join(h.dir, "outside");
  writeFileSync(sentinel, "marker");
  writeFileSync(join(programs, "report"), `#!${resolveExe("bash")}\nset -eu
    [[ "$PWD" == "$BG_CWD" && "$BG_EXIT" == 7 ]]
    IFS= read -r line < "$BG_LOG"
    if [[ -r '${sentinel}' ]]; then printf 'host:%s' "$line"; else [[ ! -w "$BG_LOG" && ! -w . ]]; printf 'sandbox:%s' "$line"; fi\n`, { mode: 0o700 });
  const executor = sandbox ? h.executors.sandbox : h.executors.host;
  executor.exec = spec => { executor.specs.push(spec); return real.exec(spec); };
  h.writer.settle();
  await until(() => !!h.review());
  const [command, helper, plain] = executor.specs;
  const row = h.evidence()[0]!;
  assert.equal(row.exitCode, 7);
  assert.equal(helper!.cwd, command!.cwd);
  assert.equal(helper!.argv[0], command!.argv[0]);
  assert.ok(h.review()!.includes(`${sandbox ? "sandbox" : "host"}:payload`), JSON.stringify(row));
  const path = row.streamed!.logPath;
  const read = await h.byAgent(h.reviewerId)[0]!.call("read", { path });
  if (sandbox) {
    assert.deepEqual(command!.view!.readOnlyRoots, [h.workdir]);
    assert.deepEqual(plain!.view, command!.view);
    assert.deepEqual(helper!.view, { ...command!.view, readOnlyRoots: [h.workdir, dirname(path)] });
    assert.deepEqual(executor.specs.at(-1)!.view!.readOnlyRoots, [h.workdir]);
    assert.ok(!h.review()!.includes(path));
    assert.ok(h.review()!.includes("last-line"));
    assert.ok(read.isError);
  } else {
    assert.equal(helper!.view, null);
    assert.ok(h.review()!.includes(path));
    assert.match(read.content, /payload/);
  }
});

test("failed, silent and timed out helpers preserve the command's exit and real suffix beyond the log cap", async t => {
  const h = await candidate(t, ["failed", "silent", "hung"].map(id => ({ ...digest, id })));
  let helpers = 0;
  h.executors.host.handler = spec => {
    if (spec.argv[2] === "true") {
      spec.task!.output(Buffer.from("A".repeat(9000) + "\nreal-end"), "stdout");
      return { ...ok, exitCode: 9 };
    }
    helpers++;
    if (helpers === 1) return { ...ok, exitCode: 17 };
    if (helpers === 2) return ok;
    return new Promise(() => {});
  };
  t.mock.timers.enable({ apis: ["setTimeout", "Date"], now: Date.now() });
  h.writer.settle();
  await turn();
  const helper = h.executors.host.specs.at(-1)!.task!;
  t.mock.timers.tick(9999);
  assert.equal(helper.signal.aborted, false);
  t.mock.timers.tick(1);
  await turn();
  assert.equal(helper.signal.aborted, true);
  assert.equal(helpers, 3);
  assert.equal(h.evidence().length, 3);
  expectEvidence(h.review()!, h.evidence().map(row => {
    const d = row.streamed!.digest!;
    assert.ok(d.status !== "ran" && d.note.length);
    assert.deepEqual([row.exitCode, row.streamed!.signal, row.streamed!.timedOut], [9, null, false]);
    assert.ok(row.streamed!.tail!.endsWith("real-end"));
    assert.ok(Buffer.byteLength(row.streamed!.tail!) <= 2048);
    return [row.id, 9, d.note, row.streamed!.tail!];
  }));
});

for (const stage of ["command", "helper"]) test(`interrupt waits for the ${stage} stop receipt before queued work, without admitting more checks`, async t => {
  const h = await candidate(t, [stage === "command" ? long : digest, { id: "obsolete", command: "second" }]);
  const executor = h.executors.host;
  const release = Promise.withResolvers<void>();
  const aborted = Promise.withResolvers<void>();
  executor.exec = async spec => {
    executor.specs.push(spec);
    spec.task!.launched();
    const result = { ...ok, stopConfirmed: true, operationId: spec.operationId };
    if (stage === "helper" && executor.specs.length === 1) return result;
    spec.task!.signal.addEventListener("abort", () => aborted.resolve());
    await release.promise;
    return { ...result, exitCode: null, signal: "SIGKILL" };
  };
  h.writer.settle();
  const expected = stage === "helper" ? 2 : 1;
  await until(() => executor.specs.length === expected);
  const next = await h.sup.sendMessage("governor", h.agentId, "task", "next", {}, "queue");
  const stop = h.sup.interrupt("governor", h.agentId, "interrupt");
  await aborted.promise;
  await turn();
  assert.deepEqual(terminals(h.sup, h.taskRunId), []);
  assert.equal(h.writer.taskRunId, h.taskRunId);
  release.resolve();
  await stop;
  await until(() => h.writer.taskRunId === next.taskRunId);
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["interrupted"]);
  assert.equal(executor.specs.length, expected);
  assert.equal(h.review(), undefined);
  const outcomes = h.records().filter(r => r.kind === "tool.outcome");
  assert.deepEqual(outcomes.map(r => [r.body.status, r.body.exitCode]), [["cancelled", stage === "helper" ? 0 : null]]);
  assert.ok(outcomes[0]!.seq < h.records().find(r => r.kind === "generation.started" && r.body.taskRunId === next.taskRunId)!.seq);
});

for (const action of ["close", "shutdown"]) test(`${action} joins the digest before releasing its owner`, async t => {
  const h = await candidate(t, [digest, long]);
  h.executors.host.handler = spec => spec.argv[2] === "true" ? ok : new Promise(() => {});
  h.writer.settle();
  await until(() => h.executors.host.specs.length === 2);
  if (action === "close") await h.sup.close("governor", h.agentId, "close");
  else await h.sup.shutdown();
  assert.equal(h.executors.host.specs[1]!.task!.signal.aborted, true);
  assert.equal(h.executors.host.specs.length, 2);
  assert.equal(h.sup.toolBroker.activeJobs(h.agentId).length, 0);
  assert.deepEqual(h.records().filter(r => r.kind === "tool.outcome").map(r => r.body.status), ["cancelled"]);
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["interrupted"]);
});

for (const stage of ["command", "helper"]) test(`unconfirmed ${stage} stop bars every subsequent check, reviewer and retry`, async t => {
  const h = await candidate(t, [digest, { id: "obsolete", command: "second" }]);
  h.executors.host.handler = spec => ({ ...ok, stopConfirmed: stage === "helper" && spec.argv[2] === "true" });
  h.writer.settle();
  await until(() => terminals(h.sup, h.taskRunId).length > 0);
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["gate_error"]);
  const reason = h.records().find(r => r.kind === "agent.quarantined" && r.body.agentId === h.agentId)!.body.reason;
  assert.ok(typeof reason === "string" && reason.trim().length > 0);
  assert.equal(h.records().find(r => r.kind === "task.terminal")!.body.detail, reason);
  assert.equal(h.executors.host.specs.length, stage === "helper" ? 2 : 1);
  assert.equal(h.review(), undefined);
  assert.deepEqual(h.records().filter(r => r.kind === "tool.outcome").map(r => r.body.status), ["uncertain"]);
  const retry = { kind: "retry_review", taskRunId: h.taskRunId, candidateId: "candidate-1", gate: null } as const;
  await assert.rejects(h.sup.manageGate("governor", retry, "retry"), /RECOVERY_OWNER_UNCONFIRMED/);
  await h.sup.shutdown();
  const restarted = h.open();
  t.after(() => restarted.sup.shutdown());
  await restarted.sup.recover();
  await assert.rejects(restarted.sup.manageGate("governor", retry, "retry-again"), /RECOVERY_OWNER_UNCONFIRMED/);
});

test("an interrupted approval recheck with no stop receipt fails at the stop bound and never starts queued work", async t => {
  const h = await candidate(t, [long]);
  h.writer.settle();
  await until(() => !!h.review());
  const host = h.executors.host;
  host.exec = async spec => {
    host.specs.push(spec);
    spec.task!.launched();
    return new Promise<ToolJobResult>(() => {});
  };
  t.mock.timers.enable({ apis: ["setTimeout", "Date"], now: Date.now() });
  await h.byAgent(h.reviewerId)[0]!.decide(approve("candidate-1"));
  await turn();
  assert.equal(host.specs.length, 2);
  const next = await h.sup.sendMessage("governor", h.agentId, "task", "next", {}, "queue");
  const stop = h.sup.interrupt("governor", h.agentId, "interrupt");
  await turn();
  assert.equal(host.specs[1]!.task!.signal.aborted, true);
  t.mock.timers.tick(4999);
  await turn();
  assert.deepEqual(terminals(h.sup, h.taskRunId), []);
  t.mock.timers.tick(1);
  await stop;
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["gate_error"]);
  assert.equal(h.records().some(r => r.kind === "generation.started" && r.body.taskRunId === next.taskRunId), false);
});

test("recovery cancels a digest on approval recheck, preserving the verdict for explicit resumption", async t => {
  const h = await candidate(t, [digest]);
  const host = h.executors.host;
  h.writer.settle();
  await until(() => !!h.review());
  host.handler = spec => spec.argv[2] === "true" ? ok : new Promise(() => {});
  await h.byAgent(h.reviewerId)[0]!.decide(approve("candidate-1"));
  await until(() => host.specs.length === 4);
  await h.sup.recover();
  assert.ok(host.specs[3]!.task!.signal.aborted);
  assert.deepEqual(terminals(h.sup, h.taskRunId), []);
  host.handler = () => ok;
  await h.sup.manageGate("governor", { kind: "resume_review", taskRunId: h.taskRunId, reviewId: "review-1" }, "resume");
  await until(() => terminals(h.sup, h.taskRunId).length > 0);
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["passed"]);
  assert.equal(host.specs.length, 6);
  assert.equal(h.byAgent(h.reviewerId).length, 1);
});

test("resume reuses bounded evidence and the same log after restart; retry runs checks and digest anew", async t => {
  const h = await candidate(t, [long, digest]);
  h.executors.host.handler = spec => {
    spec.task!.output(Buffer.from(spec.argv[2] === "true" ? "x".repeat(3300) : '{"status":"ran","text":"stored summary"}\n'), "stdout");
    return ok;
  };
  h.writer.settle();
  await until(() => !!h.review());
  const first = h.evidence();
  await h.sup.shutdown();
  const reopened = h.open();
  t.after(() => reopened.sup.shutdown());
  await reopened.sup.recover();
  await reopened.sup.manageGate("governor", { kind: "resume_review", taskRunId: h.taskRunId, reviewId: "review-1" }, "resume");
  const reviewers = () => reopened.byAgent(h.reviewerId);
  await until(() => !!reviewers()[0]?.initText);
  assert.equal(reopened.executors.host.specs.length, 0);
  const prompt = reviewers()[0]!.initText!;
  assert.ok(prompt.includes("x".repeat(3300)) && prompt.includes("stored summary"));
  for (const row of first) {
    assert.ok(prompt.includes(row.streamed!.logPath));
    assert.equal(statSync(row.streamed!.logPath).size, 64);
  }
  await reviewers()[0]!.decide(blocked("candidate-1"));
  await until(() => terminals(reopened.sup, h.taskRunId).length === 1);
  const retry = await reopened.sup.manageGate("governor", { kind: "retry_review", taskRunId: h.taskRunId, candidateId: "candidate-1", gate: null }, "retry");
  await until(() => !!reviewers()[1]?.initText);
  assert.equal(reopened.executors.host.specs.length, 3);
  assert.notEqual(reopened.sup.gateController.inspect(retry.taskRunId)!.evidence[0]!.streamed!.logPath, first[0]!.streamed!.logPath);
  assert.ok(!reviewers()[1]!.initText!.includes("stored summary"));
});

test("controller checks can run while the worker task quota is full", async t => {
  const h = await candidate(t, [long]);
  const other = await h.sup.spawn("governor", { taskName: "busy", profile: "writer", message: "work" }, "other");
  h.executors.host.handler = spec => spec.argv[2] === "held" ? new Promise(() => {}) : ok;
  const task = { action: "spawn", label: "busy", command: "held" };
  assert.equal((await h.byAgent(other.agentId)[0]!.call("bg_task", task)).isError, false);
  assert.match((await h.writer.call("bg_task", task)).content, /CAPACITY_EXCEEDED/);
  h.writer.settle();
  await until(() => !!h.review());
  assert.equal(h.evidence()[0]!.exitCode, 0);
  assert.ok(h.evidence()[0]!.streamed);
});

test("an orphaned streamed intent after writer settlement cannot restore a resumable panel", async t => {
  const h = await candidate(t, [long]);
  h.writer.settle();
  await until(() => !!h.review());
  const intent = h.records().find(r => r.kind === "tool.intent")!;
  h.sup.runStore.append("tool.intent", { ...intent.body, operationId: "lost-check" });
  await h.sup.shutdown();
  const restarted = h.open();
  t.after(() => restarted.sup.shutdown());
  assert.ok(restarted.sup.needsRecovery);
  assert.deepEqual(terminals(restarted.sup, h.taskRunId), []);
  const report = restarted.sup.read("governor", h.agentId, "reviews", 0, 1, h.taskRunId);
  assert.equal(report.result!.outcome, "gate_error");
  await restarted.sup.recover();
  assert.deepEqual(terminals(restarted.sup, h.taskRunId), ["gate_error"]);
  await assert.rejects(restarted.sup.manageGate("governor", { kind: "resume_review", taskRunId: h.taskRunId, reviewId: "review-1" }, "resume"), /RECOVERY_OWNER_UNCONFIRMED/);
  assert.equal(restarted.workers.length, 0);
});

test("failure and silence in real digest programs keep a signalled check's tail and signal", async t => {
  const h = await candidate(t, ["fails", "silent"].map(name => ({ id: name, command: "echo actual-tail; kill -TERM $$", digest: `./${name}` })));
  for (const [name, code] of [["fails", 3], ["silent", 0]]) {
    writeFileSync(join(h.workdir, String(name)), `#!${resolveExe("bash")}\nexit ${code}\n`, { mode: 0o700 });
  }
  const real = new HostToolExecutor();
  h.executors.host.exec = spec => real.exec(spec);
  h.writer.settle();
  await until(() => !!h.review());
  assert.equal(h.evidence().length, 2);
  for (const { exitCode, streamed } of h.evidence()) {
    assert.deepEqual([exitCode, streamed!.signal, streamed!.timedOut], [null, "SIGTERM", false]);
    const result = streamed!.digest!;
    assert.ok(result.status === "failed" && result.note.length > 0);
    assert.ok(h.review()!.includes(`${result.note}\nactual-tail`));
  }
});

for (const action of ["recover", "shutdown"]) test(`${action} interrupts a repaired candidate during streamed admission, not the previous panel`, async t => {
  const h = await candidate(t, [digest]);
  const host = h.executors.host;
  h.writer.settle();
  await until(() => !!h.review());
  await h.byAgent(h.reviewerId)[0]!.decide(revise("candidate-1"));
  await until(() => h.writer.delivered.some(d => d.mode === "repair"));
  host.handler = spec => action === "shutdown" && spec.argv[2] === "true" ? ok : new Promise(() => {});
  h.writer.settle();
  await until(() => host.specs.length === (action === "recover" ? 3 : 4));
  const active = host.specs.at(-1)!;
  if (action === "recover") await h.sup.recover();
  else await h.sup.shutdown();
  assert.ok(active.task!.signal.aborted);
  const receipt = h.records().find(r => r.kind === "tool.outcome" && r.body.operationId === active.operationId)!;
  assert.equal(receipt.body.status, "cancelled");
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["interrupted"]);
  assert.ok(receipt.seq < h.records().find(r => r.kind === "task.terminal" && r.body.taskRunId === h.taskRunId)!.seq);
  assert.equal(h.byAgent(h.reviewerId).length, 1);
  const owner = action === "recover" ? h : h.open();
  if (owner !== h) {
    t.after(() => owner.sup.shutdown());
    await owner.sup.recover();
  }
  assert.deepEqual(terminals(owner.sup, h.taskRunId), ["interrupted"]);
  assert.equal(owner.sup.gateController.inspect(h.taskRunId)!.review, null);
  assert.ok(owner.sup.quiescent(h.agentId));
});

test("a flushed check receipt confirms the stop on replay after a transient outcome write failure", async t => {
  const h = await candidate(t, [long]);
  const store = h.sup.runStore;
  const append = store.append.bind(store);
  store.append = (kind, body) => {
    if (kind === "tool.outcome") {
      store.append = append;
      throw new Error("transient outcome failure");
    }
    return append(kind, body);
  };
  h.writer.settle();
  await until(() => h.sup.toolBroker.hasPendingReceipts());
  await h.sup.recover();
  const op = h.records().find(r => r.kind === "tool.intent")!.body.operationId;
  assert.ok(h.records().some(r => r.kind === "recovery.event" && r.body.operationId === op && r.body.status === "ok"));
  await h.sup.shutdown();
  const reopened = h.open();
  t.after(() => reopened.sup.shutdown());
  await reopened.sup.recover();
  assert.deepEqual(terminals(reopened.sup, h.taskRunId), []);
  await reopened.sup.manageGate("governor", { kind: "resume_review", taskRunId: h.taskRunId, reviewId: "review-1" }, "resume");
  await until(() => !!reopened.byAgent(h.reviewerId)[0]?.initText);
});

test("a tighter policy on reopen prevents restarting an over-ceiling approval check", async t => {
  const h = await candidate(t, [long]);
  h.writer.settle();
  await until(() => !!h.review());
  h.executors.host.handler = () => new Promise(() => {});
  await h.byAgent(h.reviewerId)[0]!.decide(approve("candidate-1"));
  await until(() => h.executors.host.specs.length === 2);
  await h.sup.shutdown();
  assert.ok(h.executors.host.specs[1]!.task!.signal.aborted);
  assert.deepEqual(terminals(h.sup, h.taskRunId), []);
  const reopened = h.open(600000);
  t.after(() => reopened.sup.shutdown());
  await reopened.sup.recover();
  await reopened.sup.manageGate("governor", { kind: "resume_review", taskRunId: h.taskRunId, reviewId: "review-1" }, "resume");
  await until(() => terminals(reopened.sup, h.taskRunId).length === 1);
  assert.deepEqual(terminals(reopened.sup, h.taskRunId), ["gate_error"]);
  assert.equal(reopened.executors.host.specs.length, 0);
});

for (const kind of ["six digests", "seventeen legacy checks", "JSON-escaped legacy outputs"]) test(`${kind} fit a real reviewer initialization`, async t => {
  const streamed = kind === "six digests";
  const checks = Array.from({ length: streamed ? 6 : 17 }, (_, i) => ({
    id: `result[${i}]`, command: "true", ...(streamed ? { digest: "report" } : {}),
  }));
  const h = await candidate(t, checks);
  const text = streamed ? "🦄".repeat(3000) : (kind === "seventeen legacy checks" ? "x" : "\0").repeat(4000);
  h.executors.host.handler = spec => {
    if (!spec.task) return { ...ok, stdout: text };
    if (spec.argv[2] !== "true") spec.task.output(Buffer.from(JSON.stringify({ status: "ran", text }) + "\n"), "stdout");
    return ok;
  };
  h.writer.settle();
  await until(() => !!h.review());
  const init = h.byAgent(h.reviewerId)[0]!.init;
  const checked = validateInitializePayload(init);
  assert.ok(checked.ok, checked.ok ? "" : checked.error.message);
  assert.ok(Buffer.byteLength(JSON.stringify(init)) <= MAX_PAYLOAD_BYTES);
  const prompt = h.review()!;
  assert.ok(prompt.isWellFormed() && !prompt.includes("\ufffd"));
  assert.equal(h.evidence().length, checks.length);
  let offset = 0;
  for (const row of h.evidence()) {
    const id = prompt.indexOf(row.id, offset);
    const exit = prompt.indexOf(String(row.exitCode), id + row.id.length);
    const output = prompt.indexOf(text.slice(0, 100), exit);
    assert.ok(id >= offset && exit > id && output > exit, row.id);
    offset = output + 100;
    if (streamed) {
      const log = prompt.indexOf(row.streamed!.logPath, offset);
      assert.ok(log >= offset);
      offset = log + row.streamed!.logPath.length;
    }
  }
});

test("oversized mandatory check metadata errors after execution, before reviewer launch", async t => {
  const h = await candidate(t, [{ id: "A".repeat(MAX_TEXT_BYTES), command: "true" }]);
  h.writer.settle();
  await until(() => !!h.review() || terminals(h.sup, h.taskRunId).length > 0);
  assert.equal(h.executors.host.specs.length, 1);
  assert.deepEqual(terminals(h.sup, h.taskRunId), ["gate_error"]);
  assert.equal(h.byAgent(h.reviewerId).length, 0);
  assert.match(String(h.records().find(r => r.kind === "gate.review_failed")!.body.error), /PAYLOAD_TOO_LARGE/);
});

for (const run of [undefined, true] as const) test(`escaped evidence fits the exact initialize envelope (run=${run})`, async t => {
  const checks = Array.from({ length: 11 }, (_, i) => ({ id: `row[${i}]`, command: "true" }));
  async function review(nuls: number) {
    const h = await candidate(t, checks, false, run);
    let remaining = nuls;
    h.executors.host.handler = () => {
      const stdout = "\0".repeat(Math.min(remaining, 4000));
      remaining -= stdout.length;
      return { ...ok, stdout };
    };
    h.writer.settle();
    await until(() => !!h.review() || !!terminals(h.sup, h.taskRunId).length);
    assert.equal(remaining, 0);
    const prompt = h.review();
    assert.ok(prompt && Buffer.byteLength(prompt) < MAX_TEXT_BYTES);
    const init = h.byAgent(h.reviewerId)[0]!.init;
    return { prompt, size: Buffer.byteLength(JSON.stringify(init)) };
  }
  // Measure non-output bytes from the same layout; one more NUL would exceed the IPC limit.
  const empty = await review(0);
  const escaped = Buffer.byteLength(JSON.stringify("\0")) - Buffer.byteLength(JSON.stringify(""));
  const count = Math.floor((MAX_PAYLOAD_BYTES - empty.size) / escaped);
  const fits = await review(count);
  assert.equal(fits.prompt.split("\0").length - 1, count);
  assert.ok(fits.size <= MAX_PAYLOAD_BYTES && fits.size + escaped > MAX_PAYLOAD_BYTES);
  const cut = await review(count + 1);
  assert.ok(cut.size <= MAX_PAYLOAD_BYTES, String(cut.size));
  for (const { id } of checks) assert.ok(cut.prompt.includes(id));
});

test("eight escaped evidence bytes can be cut when only a marker fits the initialize payload", async t => {
  async function review(id: string, stdout: string) {
    const h = await candidate(t, [{ id, command: "true" }]);
    h.executors.host.handler = () => ({ ...ok, stdout });
    h.writer.settle();
    await until(() => !!h.review() || !!terminals(h.sup, h.taskRunId).length);
    const prompt = h.review();
    assert.ok(prompt, h.sup.gateController.inspect(h.taskRunId)!.feedback.at(-1)?.error ?? "no prompt");
    assert.ok(prompt.includes(id) && prompt.includes(`${id}:output`));
    return { prompt, size: Buffer.byteLength(JSON.stringify(h.byAgent(h.reviewerId)[0]!.init)) };
  }
  const empty = await review("k", "");
  const cheap = "ordinary";
  const perNul = Buffer.byteLength(JSON.stringify("\0")) - Buffer.byteLength(JSON.stringify(""));
  // The ID appears both in the evidence and in the example reference.
  const id = "k" + "\0".repeat(Math.floor((MAX_PAYLOAD_BYTES - empty.size - cheap.length) / (2 * perNul)));
  const kept = await review(id, cheap);
  assert.ok(kept.prompt.includes(cheap));
  const fixed = kept.size - cheap.length;
  assert.ok(fixed + cheap.length * perNul > MAX_PAYLOAD_BYTES);
  const cut = await review(id, "\0".repeat(cheap.length));
  assert.ok(cut.size > fixed && cut.size <= MAX_PAYLOAD_BYTES);
});
