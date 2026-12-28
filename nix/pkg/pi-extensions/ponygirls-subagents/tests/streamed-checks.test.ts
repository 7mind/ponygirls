import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import test, { type TestContext } from "node:test";
import { normalizeGateSpec, type GateCheckSpec } from "../src/gate.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { BwrapToolExecutor, HostToolExecutor, resolveExe, type ToolJobResult } from "../src/sandbox.ts";
import { FileRunStore } from "../src/store.ts";
import { GitWorkspaceManager } from "../src/workspace.ts";
import { approve, blocked, gateSpec, mkSup, terminals } from "./ctl-worker.ts";
import { testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const ok = { exitCode: 0, stdout: "", stderr: "", signal: null, truncated: false, timedOut: false };
const long = { id: "long", command: "true", timeoutMs: 650_000 };
const digest = { id: "short", command: "true", digest: "report" };
const turn = () => new Promise<void>(resolve => setImmediate(resolve));

async function candidate(t: TestContext, checks: GateCheckSpec[], sandbox = false) {
  const repo = testDir("gate-work-"), dir = testDir("gate-stream-");
  const git = (...args: string[]) => execFileSync("git", ["-C", repo, ...args], { timeout: 5000 });
  git("init", "-q");
  git("-c", "user.name=test", "-c", "user.email=test@example.invalid", "commit", "-qm", "base", "--allow-empty");
  const open = () => mkSup({ dir, store: new FileRunStore(dir, "root-1"), workspace: new GitWorkspaceManager(),
    governor: () => ({ ...testGovernor(), cwd: repo }), policy: p => {
      p.gateCheckTimeoutCeilingMs = 7200000;
      p.backgroundTasks = { perAgent: 1, total: 1, maxLifetimeMs: 100000, logMaxBytes: 64 };
      p.repos = [{ repoId: "repo", checkoutPath: repo, readRoots: [repo], allowWriters: true }];
    } });
  const h = open();
  t.after(() => h.sup.shutdown());
  const g = await h.sup.spawn("governor", { taskName: "checks", message: "make changes", profile: "writer",
    ...(sandbox ? { isolation: "sandbox", repoId: "repo" } : { isolation: "none" }), gate: { ...gateSpec(), checks } }, "start");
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
      for (let i = 0; i < 128; i++) spec.task!.output(chunk, "stdout");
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
  assert.ok(h.review()!.includes(`- old: exit=0\n${legacyRow.output}\n- long: exit=0\n${"é".repeat(4000)}\n`));
  assert.ok(h.review()!.includes(`- short: exit=0\n${summary}\n`));
  assert.ok(h.review()!.includes(big!.streamed!.logPath) && h.review()!.includes(short!.streamed!.logPath));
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
  for (const row of h.evidence()) {
    const d = row.streamed!.digest!;
    assert.ok(d.status !== "ran" && d.note.length);
    assert.deepEqual([row.exitCode, row.streamed!.signal, row.streamed!.timedOut], [9, null, false]);
    assert.ok(h.review()!.includes(`- ${row.id}: exit=9\n${d.note}\n${row.streamed!.tail}`));
    assert.ok(row.streamed!.tail!.endsWith("real-end"));
    assert.ok(Buffer.byteLength(row.streamed!.tail!) <= 2048);
  }
});
