import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import fs, { chmodSync, existsSync, linkSync, statSync, mkdirSync, readFileSync, realpathSync, symlinkSync, unlinkSync, writeFileSync } from "node:fs";
import { syncBuiltinESMExports } from "node:module";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { reviewCopySummaries } from "../src/gate.ts";
import { COPY_TIMEOUT_MS, GitCheckout, InMemoryCheckout, ReviewCopies, type Checkout } from "../src/review-copy.ts";
import { MemoryIdStore } from "../../model-ids.ts";
import { AgentReferences } from "../src/references.ts";
import { FileRunStore, InMemoryRunStore } from "../src/store.ts";
import { MAX_TEXT_BYTES } from "../src/protocol.ts";
import { resolveExe } from "../src/sandbox.ts";
import { BASH_MAX_TIMEOUT_MS, REVIEW_FILE_SCRIPTS, TOOL_RESULT_MAX } from "../src/tools.ts";
import { candidateCommit, GitWorkspaceManager } from "../src/workspace.ts";
import { approve, gateSpec, mkSup, revise, terminals } from "./ctl-worker.ts";
import { testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

function git(dir: string, ...args: string[]) {
  return execFileSync("git", ["-c", "user.name=test", "-c", "user.email=test@example.com", "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgSign=false", ...args],
    { cwd: dir, timeout: 5000, encoding: "utf8", stdio: "pipe" }).trim();
}

function repository() {
  const repo = testDir("run-repo-");
  git(repo, "init", "-q");
  writeFileSync(join(repo, "tracked"), "first\n");
  writeFileSync(join(repo, ".gitignore"), "ignored\n");
  git(repo, "add", ".");
  git(repo, "commit", "-qm", "base");
  return repo;
}

const writer = { taskName: "unit", profile: "writer", message: "work", isolation: "none" } as const;
const running = { ...gateSpec(), run: true };

test("run is refused before gate admission without Git, a writer or its shell, including follow-ups", async t => {
  const { sup } = mkSup({});
  t.after(() => sup.shutdown());
  await assert.rejects(sup.spawn("governor", { ...writer, gate: running }, "no-git"), /git checkout/);
  await assert.rejects(sup.spawn("governor", { ...writer, profile: "reader", review: running }, "reader"), /writer/);
  const repo = repository();
  const h = mkSup({ workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }) });
  t.after(() => h.sup.shutdown());
  await assert.rejects(h.sup.spawn("governor", { ...writer, shell: false, gate: { reviewers: [running] } }, "shell"), /shell/);
  await assert.rejects(h.sup.spawn("governor", { ...writer, gate: { reviewers: [running], run: true } }, "panel"), /panel/);
  await assert.rejects(h.sup.spawn("governor", { ...writer, review: { ...running, run: 1 as unknown as true } }, "type"), /boolean/);
  assert.deepEqual(h.sup.list("governor"), []);
  const a = await h.sup.spawn("governor", { ...writer, shell: false }, "ordinary");
  h.workers[0]!.settle();
  await h.sup.serialized(() => {});
  await assert.rejects(h.sup.sendMessage("governor", a.agentId, "task", "again", { gate: running }, "again"), /shell/);
});

test("shared candidate probe distinguishes staged changes from ignored files", () => {
  const repo = repository();
  const tree = new GitWorkspaceManager().describeCheckout(repo)!;
  const workspace = { ...tree, baseCommit: tree.head };
  writeFileSync(join(repo, "ignored"), "ignored");
  assert.deepEqual(candidateCommit(workspace), { head: tree.head, clean: true });
  writeFileSync(join(repo, "tracked"), "second");
  git(repo, "add", "tracked");
  assert.deepEqual(candidateCommit(workspace), { head: tree.head, clean: false });
});

test("detached reviewer Git uses the frozen object, independent metadata and no checkout filter", async () => {
  const repo = repository();
  writeFileSync(join(repo, ".gitattributes"), "tracked filter=example\n");
  git(repo, "add", ".gitattributes");
  git(repo, "commit", "-qm", "attributes");
  const workspace = new GitWorkspaceManager();
  const wt = workspace.allocateWriter("test", repo, "HEAD", testDir("run-writer-"));
  const source = workspace.describeCheckout(wt.worktreePath)!;
  git(repo, "config", "filter.example.smudge", "echo unsafe");
  git(wt.worktreePath, "commit", "--allow-empty", "-qm", "later");
  const id = randomUUID();
  const copies = new ReviewCopies(testDir("run-root-"), new GitCheckout());
  const result = await copies.prepare(id, source, { head: source.head, clean: true }, () => true, new AbortController().signal);
  assert.ok(result.copied);
  const copy = result.path;
  assert.equal(git(copy, "rev-parse", "HEAD"), source.head);
  assert.equal(readFileSync(join(copy, "tracked"), "utf8"), "first\n");
  assert.equal(readFileSync(join(copy, ".git/objects/info/alternates"), "utf8").trim(), join(repo, ".git/objects"));
  assert.equal(git(copy, "remote"), "");
  git(copy, "switch", "-c", "reviewer-only");
  writeFileSync(join(copy, "tracked"), "mine");
  const localGit = (...args: string[]) => execFileSync(resolveExe("git"), ["-c", "user.useConfigOnly=true", ...args], {
    cwd: copy, env: { GIT_CONFIG_GLOBAL: "/dev/null", GIT_CONFIG_NOSYSTEM: "1" }, timeout: 5000, stdio: "pipe",
  });
  localGit("stash", "push");
  assert.ok(git(copy, "stash", "list"));
  assert.equal(git(repo, "stash", "list"), "");
  assert.equal(git(repo, "branch", "--list", "reviewer-only"), "");
  localGit("commit", "--allow-empty", "-qm", "private");
  assert.throws(() => git(repo, "cat-file", "-e", git(copy, "rev-parse", "HEAD")));
  assert.throws(() => git(copy, "push", "origin", "HEAD"));
  assert.equal(readFileSync(join(wt.worktreePath, "tracked"), "utf8"), "first\n");
  await copies.remove(id);
  assert.ok(!existsSync(copy));
});

test("checkout deadline aborts and joins before removing a partial copy", async t => {
  const source = new GitWorkspaceManager().describeCheckout(repository())!;
  const checkout = new InMemoryCheckout();
  let path = "";
  let aborted = false;
  checkout.handler = (dir, _objects, _head, signal) => new Promise(resolve => {
    path = dir;
    signal.addEventListener("abort", () => { aborted = true; resolve(); });
  });
  const copies = new ReviewCopies(testDir("run-timeout-"), checkout);
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const pending = copies.prepare(randomUUID(), source, { head: source.head, clean: true }, () => true, new AbortController().signal);
  t.mock.timers.tick(COPY_TIMEOUT_MS - 1);
  assert.ok(existsSync(path));
  assert.equal(aborted, false);
  t.mock.timers.tick(1);
  const result = await pending;
  assert.equal(aborted, true);
  assert.ok(!result.copied);
  assert.ok(result.reason.trim());
  assert.ok(!existsSync(path));
});

test("reviewer file jobs permit edits in the copy but deny absolute, relative, symlink and hard-link escapes", () => {
  const copy = realpathSync(testDir("review-files-"));
  const repo = repository();
  const file = join(repo, "tracked");
  symlinkSync(repo, join(copy, "link"));
  symlinkSync(file, join(copy, "leaf"));
  linkSync(file, join(copy, "hard"));
  const invoke = (tool: "write" | "edit", path: string) => execFileSync(process.execPath,
    ["-e", REVIEW_FILE_SCRIPTS[tool], copy, tool], { cwd: copy, timeout: 5000, stdio: "pipe",
      input: JSON.stringify({ path, content: "first\n", edits: [{ oldText: "first", newText: "second" }] }) });
  invoke("write", "dir/file");
  invoke("edit", join(copy, "dir/file"));
  assert.equal(readFileSync(join(copy, "dir/file"), "utf8"), "second\n");
  for (const tool of ["edit", "write"] as const) {
    for (const path of [file, `../${repo.split("/").at(-1)}/tracked`, "link/tracked", "leaf", "hard"]) assert.throws(() => invoke(tool, path));
  }
  assert.equal(readFileSync(file, "utf8"), "first\n");
});

function fixture(t: TestContext, reviewCheckout?: Checkout) {
  const dir = testDir("run-supervisor-");
  const repo = repository();
  const refs = new AgentReferences(new MemoryIdStore().scope("root-1"));
  const open = () => mkSup({ dir, refs, store: new FileRunStore(dir, "root-1"), reviewCheckout, workspace: new GitWorkspaceManager(),
    governor: () => ({ ...testGovernor(), cwd: repo }), policy: p => {
      p.repos = [{ repoId: "repo", checkoutPath: repo, readRoots: [repo], allowWriters: true },
        { repoId: "hidden", checkoutPath: repo, readRoots: [], allowWriters: true }];
    } });
  const h = open();
  t.after(() => h.sup.shutdown());
  return { ...h, repo, open };
}

type Fixture = ReturnType<typeof fixture>;

async function reviewer(h: Fixture, run: string, slot: number, round: number) {
  const id = h.sup.gateController.inspect(run)!.reviewerIds[slot]!;
  await until(() => !!h.byAgent(id)[round - 1]?.init, 8000, "reviewer initialized");
  return h.byAgent(id)[round - 1]!;
}

function records(h: Fixture) {
  return h.sup.runStore.readSince(0, 1000).records.filter(r => r.kind === "gate.review_copy").map(r => r.body);
}

function fallbackReason(h: Fixture, worker: Awaited<ReturnType<typeof reviewer>>, agentId: string): void {
  const row = records(h).findLast(r => r.reviewerId === worker.agentId)!;
  assert.equal(row.copied, false);
  assert.ok(typeof row.reason === "string" && row.reason.trim());
  assert.ok(worker.initText!.includes(row.reason));
  const report = h.sup.read("governor", agentId, "reviews", 0, 1, null).result!.text;
  assert.ok(report.includes(row.reason));
}

for (const run of [false, undefined]) test(`run=${run}: the reviewer reads the original without extra authority or copy records`, async t => {
  const h = fixture(t);
  const start = h.sup.startReviewerExecution.bind(h.sup);
  let original: unknown;
  h.sup.startReviewerExecution = (id, input) => {
    original = input.prompt;
    start(id, input);
  };
  const a = await h.sup.spawn("governor", { ...writer, gate: { ...gateSpec(), run } }, "base");
  h.workers[0]!.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  assert.equal(w.initText, original);
  assert.equal(w.init!.workdir, a.workdir);
  assert.equal(w.init!.writable, false);
  assert.equal((await w.call("bash", { command: "true" })).isError, true);
  assert.equal((await w.call("write", { path: "test", content: "no" })).isError, true);
  assert.ok(!Object.hasOwn(h.sup.gateController.inspect(a.taskRunId)!.candidate!, "commit"));
  assert.deepEqual(records(h), []);
});

test("only the requested reviewer of a mixed panel runs, and a repair replaces its copy at the same path", async t => {
  const h = fixture(t);
  const a = await h.sup.spawn("governor", { ...writer, gate: { reviewers: [running, gateSpec()] } }, "panel");
  const main = h.workers[0]!;
  writeFileSync(join(h.repo, "ignored"), "not committed");
  main.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  const peer = await reviewer(h, a.taskRunId, 1, 1);
  const copy = String(w.init!.workdir);
  assert.notEqual(copy, a.workdir);
  assert.equal(git(copy, "rev-parse", "HEAD"), git(h.repo, "rev-parse", "HEAD"));
  assert.ok(!existsSync(join(copy, "ignored")));
  assert.equal(w.init!.writable, true);
  assert.equal(peer.init!.workdir, a.workdir);
  assert.equal((await peer.call("bash", { command: "false" })).isError, true);
  assert.deepEqual(w.init!.externalTools, []);
  for (const tool of ["bg_task", "spawn_agent", "send_message", "list_agents", "external"]) {
    assert.ok(!w.initTools.includes(tool));
    assert.match((await w.call(tool, {})).content, /POLICY_DENIED/);
  }
  for (const tool of ["write", "edit", "bash"]) assert.ok(w.initTools.includes(tool));
  assert.equal((await w.call("bash", { command: "test", timeout: 600 })).isError, false);
  assert.equal(h.executors.host.specs.at(-1)!.cwd, copy);
  assert.equal(h.executors.host.specs.at(-1)!.timeoutMs, BASH_MAX_TIMEOUT_MS);
  assert.equal((await w.call("write", { path: "new", content: "text" })).isError, false);
  assert.equal(h.executors.host.specs.at(-1)!.argv[2], REVIEW_FILE_SCRIPTS.write);
  writeFileSync(join(copy, "leftover"), "must disappear");
  await w.decide(revise("candidate-1"));
  await peer.decide(approve("candidate-1"));
  await until(() => main.generation === 2);
  assert.ok(!existsSync(copy));
  writeFileSync(join(h.repo, "tracked"), "repaired");
  git(h.repo, "commit", "-qam", "repair");
  main.settle();
  const again = await reviewer(h, a.taskRunId, 0, 2);
  assert.equal(again.init!.workdir, copy);
  assert.equal(readFileSync(join(copy, "tracked"), "utf8"), "repaired");
  assert.ok(!existsSync(join(copy, "leftover")));
  await again.decide(approve("candidate-2"));
  await (await reviewer(h, a.taskRunId, 1, 2)).decide(approve("candidate-2"));
  await until(() => terminals(h.sup, a.taskRunId).length === 1);
  assert.deepEqual(terminals(h.sup, a.taskRunId), ["passed"]);
  assert.ok(!existsSync(copy));
  assert.deepEqual(records(h).map(r => [r.round, r.reviewerId, r.copied]), [[1, w.agentId, true], [2, w.agentId, true]]);
  const report = (sup: Fixture["sup"]) => {
    const task = sup.gateController.inspect(a.taskRunId)!;
    assert.deepEqual(reviewCopySummaries(task), [1, 2].flatMap(round => [
      { round, reviewerIndex: 0, candidateId: `candidate-${round}`, status: "copied" },
      { round, reviewerIndex: 1, candidateId: `candidate-${round}`, status: "not_requested" },
    ]));
    return sup.read("governor", a.agentId, "reviews", 0, 1, null).result!.text;
  };
  const live = report(h.sup);
  await h.sup.shutdown();
  const reopened = h.open();
  t.after(() => reopened.sup.shutdown());
  assert.equal(report(reopened.sup), live);
});

test("sandbox binds only the copy writable and falls back if the writer cannot read the object store", async t => {
  const h = fixture(t);
  for (const repoId of ["repo", "hidden"]) {
    const a = await h.sup.spawn("governor", { ...writer, taskName: repoId, isolation: "sandbox", repoId, review: running }, repoId);
    h.byAgent(a.agentId)[0]!.settle();
    const w = await reviewer(h, a.taskRunId, 0, 1);
    const shell = await w.call("bash", { command: "test" });
    if (repoId === "repo") {
      assert.equal(shell.isError, false, shell.content);
      const spec = h.executors.sandbox.specs.at(-1)!;
      assert.equal(spec.view!.network, false);
      assert.equal(spec.view!.writableRoot, w.init!.workdir);
      assert.notEqual(spec.view!.writableRoot, a.workdir);
      assert.deepEqual(spec.view!.readOnlyRoots, [a.workdir]);
      assert.ok(spec.view!.readRoots.includes(h.repo));
    } else {
      assert.equal(shell.isError, true);
      assert.equal(w.init!.workdir, a.workdir);
    }
    await w.decide(approve("candidate-1"));
    await until(() => terminals(h.sup, a.taskRunId).length > 0);
    assert.deepEqual(terminals(h.sup, a.taskRunId), ["succeeded"]);
    if (repoId === "hidden") fallbackReason(h, w, a.agentId);
  }
});

for (const reason of ["dirty", "untracked", "failure", "timeout"] as const) test(`${reason} falls back to a recorded read-only review without failing the gate`, async t => {
  const checkout = new InMemoryCheckout();
  const started = Promise.withResolvers<AbortSignal>();
  checkout.handler = async (_dir, _objects, _head, signal) => {
    started.resolve(signal);
    if (reason === "timeout") await new Promise<void>(resolve => signal.addEventListener("abort", () => resolve()));
    else throw new Error("untrusted failure text");
  };
  const h = fixture(t, checkout);
  const run = await h.sup.spawn("governor", { ...writer, gate: running }, "work");
  if (reason === "dirty" || reason === "untracked") writeFileSync(join(h.repo, reason === "dirty" ? "tracked" : "new"), "not committed");
  if (reason === "timeout") t.mock.timers.enable({ apis: ["setTimeout"] });
  h.workers[0]!.settle();
  if (reason === "timeout") {
    const signal = await started.promise;
    const contractualDeadlineMs = 120_000;
    t.mock.timers.tick(contractualDeadlineMs - 1);
    assert.equal(signal.aborted, false);
    t.mock.timers.tick(1);
    assert.equal(signal.aborted, true);
    t.mock.timers.reset();
  }
  const w = await reviewer(h, run.taskRunId, 0, 1);
  assert.equal(w.init!.workdir, h.repo);
  assert.equal((await w.call("bash", { command: "true" })).isError, true);
  assert.equal((await w.call("write", { path: "test", content: "no" })).isError, true);
  await w.decide(approve("candidate-1"));
  await until(() => terminals(h.sup, run.taskRunId).length === 1);
  assert.deepEqual(terminals(h.sup, run.taskRunId), ["passed"]);
  const report = (sup: Fixture["sup"]) => {
    const reply = sup.read("governor", run.agentId, "reviews", 0, 1, null);
    assert.ok(JSON.stringify(reply).length <= TOOL_RESULT_MAX);
    return reply.result!.text;
  };
  const live = report(h.sup);
  fallbackReason(h, w, run.agentId);
  assert.ok(!live.includes("untrusted failure text"));
  await h.sup.shutdown();
  const reopened = h.open();
  t.after(() => reopened.sup.shutdown());
  assert.equal(report(reopened.sup), live);
});

test("adding run at retry captures the reverified candidate commit", async t => {
  const h = fixture(t);
  const a = await h.sup.spawn("governor", { ...writer, gate: gateSpec() }, "work");
  h.workers[0]!.settle();
  const original = await reviewer(h, a.taskRunId, 0, 1);
  await original.decide(approve("candidate-1"));
  await until(() => terminals(h.sup, a.taskRunId).length > 0);
  assert.equal(h.sup.gateController.inspect(a.taskRunId)!.candidate!.commit, undefined);
  git(h.repo, "commit", "--allow-empty", "-qm", "unchanged content");
  const head = git(h.repo, "rev-parse", "HEAD");
  const retry = await h.sup.manageGate("governor", { kind: "retry_review", taskRunId: a.taskRunId, candidateId: "candidate-1", gate: running }, "retry");
  const w = await reviewer(h, retry.taskRunId, 0, 1);
  assert.ok(w.initTools.includes("bash"));
  assert.deepEqual(h.sup.gateController.inspect(retry.taskRunId)!.candidate!.commit, { head, clean: true });
  assert.equal(git(String(w.init!.workdir), "rev-parse", "HEAD"), head);
});

test("a moving HEAD during the shared freeze denies both the review copy and handover command", async t => {
  const h = fixture(t);
  h.sup.activePolicy.gateOnPassedAllowed = true;
  const gate = { ...running, onPassed: { command: "handover" } };
  const a = await h.sup.spawn("governor", { ...writer, gate }, "work");
  const fingerprint = h.sup.fingerprintWorkspace.bind(h.sup);
  h.sup.fingerprintWorkspace = (id, paths) => {
    const result = fingerprint(id, paths);
    h.sup.fingerprintWorkspace = fingerprint;
    git(h.repo, "commit", "--allow-empty", "-qm", "during fingerprint");
    return result;
  };
  h.workers[0]!.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  assert.equal(h.sup.gateController.inspect(a.taskRunId)!.candidate!.commit, undefined);
  assert.ok(!w.initTools.includes("bash"));
  await w.decide(approve("candidate-1"));
  await until(() => terminals(h.sup, a.taskRunId).length === 1);
  assert.deepEqual(terminals(h.sup, a.taskRunId), ["passed"]);
  fallbackReason(h, w, a.agentId);
  assert.equal(h.sup.read("governor", a.agentId, "status", 0, 1, null).status.onPassed!.status, "not_started");
  assert.equal(h.executors.host.specs.length, 0);
});

for (const end of ["exit", "failure", "interrupt", "close", "shutdown", "recover"] as const) test(`${end} retires the review copy`, async t => {
  const h = fixture(t);
  const a = await h.sup.spawn("governor", { ...writer, gate: running }, "work");
  h.workers[0]!.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  const copy = String(w.init!.workdir);
  assert.ok(existsSync(copy) && copy !== h.repo);
  if (end === "exit" || end === "failure") {
    if (end === "exit") w.crash();
    else w.settle("failed");
    await until(() => terminals(h.sup, a.taskRunId).length === 1);
    assert.deepEqual(terminals(h.sup, a.taskRunId), ["gate_error"]);
  } else if (end === "interrupt") await h.sup.interrupt("governor", a.agentId, "interrupt");
  else if (end === "close") await h.sup.close("governor", a.agentId, "close");
  else if (end === "recover") await h.sup.recover();
  else await h.sup.shutdown();
  assert.ok(!existsSync(copy));
  if (end === "shutdown") {
    mkdirSync(copy);
    symlinkSync(h.repo, join(copy, "link"));
    const reopened = h.open();
    t.after(() => reopened.sup.shutdown());
    assert.ok(!existsSync(copy));
    assert.ok(existsSync(join(h.repo, "tracked")));
  }
});

test("interrupt during checkout joins cancellation and cannot launch a late reviewer", async t => {
  const checkout = new InMemoryCheckout();
  const started = Promise.withResolvers<string>();
  checkout.handler = (path, _objects, _head, signal) => new Promise(resolve => {
    started.resolve(path);
    signal.addEventListener("abort", () => resolve());
  });
  const h = fixture(t, checkout);
  const a = await h.sup.spawn("governor", { ...writer, gate: running }, "work");
  h.workers[0]!.settle();
  const path = await started.promise;
  await h.sup.interrupt("governor", a.agentId, "cancel");
  assert.ok(!existsSync(path));
  assert.equal(h.workers.length, 1);
  assert.deepEqual(terminals(h.sup, a.taskRunId), ["interrupted"]);
});

for (const confirmed of [true, false]) test(`verdict stops a running command before cleanup (confirmed=${confirmed})`, async t => {
  const h = fixture(t);
  const a = await h.sup.spawn("governor", { ...writer, gate: running }, "work");
  h.workers[0]!.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  const path = String(w.init!.workdir);
  const stop = Promise.withResolvers<void>();
  const requested = Promise.withResolvers<string>();
  h.executors.host.handler = async () => {
    await stop.promise;
    return { exitCode: 0, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "" };
  };
  h.executors.host.cancel = async id => {
    requested.resolve(id);
    await stop.promise;
    if (!confirmed) throw new Error("cannot confirm");
  };
  const job = w.call("bash", { command: "running" });
  assert.equal((await w.decide(approve("candidate-1"))).isError, false);
  assert.equal(await requested.promise, h.executors.host.specs.at(-1)!.operationId);
  assert.ok(existsSync(path));
  assert.deepEqual(terminals(h.sup, a.taskRunId), []);
  const interrupted = new InMemoryRunStore("root-1");
  interrupted.appendBatch(h.sup.runStore.readSince(0, 1000).records);
  stop.resolve();
  await job;
  await until(() => terminals(h.sup, a.taskRunId).length === 1);
  assert.equal(existsSync(path), !confirmed);
  const left = h.sup.runStore.readSince(0, 1000).records.filter(r => r.kind === "gate.review_copy_left");
  assert.deepEqual(left.map(r => [r.body.taskRunId, r.body.reviewerId, r.body.reason]),
    confirmed ? [] : [[a.taskRunId, w.agentId, "command_stop_unconfirmed"]]);
  assert.deepEqual(terminals(h.sup, a.taskRunId), [confirmed ? "passed" : "gate_error"]);
  assert.equal(h.sup.gateController.inspect(a.taskRunId)!.feedback[0]!.verdict!.decision, "approve");
  if (confirmed) {
    // Crash between decision and cancellation receipt: the resumed gate cannot apply the approval.
    const { sup } = mkSup({ store: interrupted });
    t.after(() => sup.shutdown());
    assert.ok(sup.needsRecovery);
    await sup.recover();
    assert.deepEqual(terminals(sup, a.taskRunId), ["gate_error"]);
    assert.equal(sup.gateController.inspect(a.taskRunId)!.feedback[0]!.verdict!.decision, "approve");
  } else {
    await h.sup.shutdown();
    assert.ok(existsSync(path));
    const reopened = h.open();
    t.after(() => reopened.sup.shutdown());
    assert.ok(!existsSync(path));
    assert.deepEqual(terminals(reopened.sup, a.taskRunId), ["gate_error"]);
  }
});

test("the copy paragraph fits the worker prompt and retains the end of the gate contract", async t => {
  const h = fixture(t);
  const checks = Array.from({ length: 6 }, (_, i) => ({ id: `evidence-${i}`, command: "test" }));
  const gate = { ...running, prompt: "start", checks };
  const a = await h.sup.spawn("governor", { ...writer, gate }, "work");
  h.executors.host.handler = () => ({ exitCode: 0, stdout: "猫".repeat(4000), stderr: "", signal: null, truncated: false, timedOut: false });
  h.workers[0]!.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  const prompt = w.initText!;
  assert.ok(Buffer.byteLength(prompt) <= MAX_TEXT_BYTES);
  assert.ok(prompt.includes(String(w.init!.workdir)) && prompt.includes(gate.prompt));
  for (const check of checks) assert.ok(prompt.includes(check.id), check.id);
  assert.ok(prompt.lastIndexOf(`${checks[0]!.id}:output`) > prompt.lastIndexOf("猫"));
  assert.ok(!prompt.includes("\ufffd"));
});

test("a changed host workspace cannot move the frozen checkout or obtain approval", async t => {
  const h = fixture(t);
  const head = git(h.repo, "rev-parse", "HEAD");
  const gate = { ...running, checks: [{ id: "test", command: "work" }] };
  const run = await h.sup.spawn("governor", { ...writer, gate }, "main");
  h.executors.host.handler = () => {
    writeFileSync(join(h.repo, "tracked"), "new head");
    git(h.repo, "commit", "-qam", "during checks");
    return { exitCode: 0, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "" };
  };
  h.workers[0]!.settle();
  const w = await reviewer(h, run.taskRunId, 0, 1);
  assert.notEqual(git(h.repo, "rev-parse", "HEAD"), head);
  assert.equal(git(String(w.init!.workdir), "rev-parse", "HEAD"), head);
  await w.decide(approve("candidate-1"));
  await until(() => terminals(h.sup, run.taskRunId).length === 1);
  assert.deepEqual(terminals(h.sup, run.taskRunId), ["candidate_superseded"]);
});

test("verdict and reopen remove nonempty restricted directories without changing an outside link target", async t => {
  const h = fixture(t);
  const a = await h.sup.spawn("governor", { ...writer, gate: running }, "work");
  h.workers[0]!.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  const copy = String(w.init!.workdir);
  const outside = testDir("run-outside-");
  writeFileSync(join(outside, "keep"), "untouched");
  chmodSync(outside, 0o555);
  t.after(() => chmodSync(outside, 0o700));
  const restrict = () => {
    const ro = join(copy, "ro");
    mkdirSync(join(ro, "child"), { recursive: true });
    writeFileSync(join(ro, "child", "file"), "output");
    symlinkSync(outside, join(ro, "outside"));
    chmodSync(join(ro, "child"), 0);
    chmodSync(ro, 0o555);
  };
  const removed = () => {
    assert.ok(!existsSync(copy));
    assert.equal(statSync(outside).mode & 0o777, 0o555);
    assert.equal(readFileSync(join(outside, "keep"), "utf8"), "untouched");
  };
  restrict();
  await w.decide(approve("candidate-1"));
  await until(() => terminals(h.sup, a.taskRunId).length === 1);
  assert.deepEqual(terminals(h.sup, a.taskRunId), ["passed"]);
  removed();
  await h.sup.shutdown();
  restrict();
  const reopened = h.open();
  t.after(() => reopened.sup.shutdown());
  removed();
});

test("uncertain stop fences the panel and joins the peer command before settlement or successor dispatch", async t => {
  const h = fixture(t);
  const a = await h.sup.spawn("governor", { ...writer, gate: { reviewers: [running, running] } }, "panel");
  const main = h.workers[0]!;
  const next = await h.sup.sendMessage("governor", a.agentId, "task", "next", {}, "next");
  main.settle();
  const first = await reviewer(h, a.taskRunId, 0, 1);
  const peer = await reviewer(h, a.taskRunId, 1, 1);
  const firstStop = Promise.withResolvers<void>();
  const peerStop = Promise.withResolvers<void>();
  const peerCancelling = Promise.withResolvers<void>();
  const host = h.executors.host;
  host.handler = async spec => {
    await (spec.cwd === first.init!.workdir ? firstStop : peerStop).promise;
    return { exitCode: 0, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "" };
  };
  host.cancel = async id => {
    if (id === host.specs[0]!.operationId) {
      firstStop.resolve();
      throw new Error("unconfirmed");
    }
    peerCancelling.resolve();
    await peerStop.promise;
  };
  const jobs = [first, peer].map(w => w.call("bash", { command: "work" }));
  assert.equal((await first.decide(approve("candidate-1"))).isError, false);
  await peerCancelling.promise;
  const reviews = () => h.sup.read("governor", a.agentId, "reviews", 0, 1, a.taskRunId);
  try {
    assert.throws(reviews, { code: "CONFLICT" });
    assert.equal((await peer.decide(approve("candidate-1"))).isError, true);
    assert.deepEqual(terminals(h.sup, a.taskRunId), []);
    assert.equal(main.taskRunId, a.taskRunId);
    assert.ok(existsSync(String(peer.init!.workdir)));
  } finally {
    peerStop.resolve();
    await Promise.all(jobs);
  }
  await until(() => main.taskRunId === next.taskRunId);
  assert.deepEqual(terminals(h.sup, a.taskRunId), ["gate_error"]);
  assert.ok(!existsSync(String(peer.init!.workdir)));
  assert.equal(reviews().result!.outcome, "gate_error");
  assert.equal(h.sup.gateController.inspect(a.taskRunId)!.feedback.length, 1);
});

test("reviewer bash keeps the exit status and truncation marker inside the tool reply budget", async t => {
  const h = fixture(t);
  const a = await h.sup.spawn("governor", { ...writer, gate: running }, "work");
  h.workers[0]!.settle();
  const w = await reviewer(h, a.taskRunId, 0, 1);
  const execute = async (length: number) => {
    h.executors.host.handler = () => ({ exitCode: 23, signal: null, timedOut: false, truncated: false, stdout: "x".repeat(length), stderr: "" });
    const reply = await w.call("bash", { command: "work" });
    assert.equal(reply.isError, true);
    assert.ok(reply.content.length <= TOOL_RESULT_MAX);
    return reply.content;
  };
  const exit = await execute(0);
  assert.match(exit, /\b23\b/);
  for (const length of [TOOL_RESULT_MAX, TOOL_RESULT_MAX + 1]) {
    const content = await execute(length);
    const retained = content.match(/^x+/)![0].length;
    assert.ok(retained > 0 && retained < length);
    assert.ok(content.endsWith(exit));
    assert.ok(content.slice(retained, -exit.length).trim().length > 0, "missing truncation marker");
  }
});

for (const action of ["interrupt", "close", "shutdown"]) {
  for (const phase of ["review", "handover"]) test(`${action} while ${phase} drains with run and onPassed settles exactly once`, async t => {
    const h = fixture(t);
    h.sup.activePolicy.gateOnPassedAllowed = true;
    const gate = { ...running, onPassed: { command: "handover" } };
    const a = await h.sup.spawn("governor", { ...writer, gate }, "main");
    h.workers[0]!.settle();
    const w = await reviewer(h, a.taskRunId, 0, 1);
    const path = String(w.init!.workdir);
    const head = git(path, "rev-parse", "HEAD");
    assert.deepEqual(h.sup.gateController.inspect(a.taskRunId)!.candidate!.commit, { head, clean: true });
    const host = h.executors.host;
    const release = Promise.withResolvers<void>();
    const cancelling = Promise.withResolvers<void>();
    host.handler = async () => {
      await release.promise;
      return { exitCode: 0, signal: null, timedOut: false, truncated: false, stdout: "", stderr: "" };
    };
    host.cancel = async () => {
      cancelling.resolve();
      await release.promise;
    };
    const job = phase === "review" ? w.call("bash", { command: "review" }) : null;
    await w.decide(approve("candidate-1"));
    if (phase === "review") await cancelling.promise;
    else {
      await until(() => host.specs.length === 1);
      assert.equal(host.specs[0]!.env.PI_GATE_HEAD_COMMIT, head);
      assert.ok(!existsSync(path));
    }
    const stop = action === "shutdown" ? h.sup.shutdown() : action === "close" ? h.sup.close("governor", a.agentId, "stop") : h.sup.interrupt("governor", a.agentId, "stop");
    if (phase === "handover") await cancelling.promise;
    else await new Promise<void>(resolve => setImmediate(resolve));
    assert.deepEqual(terminals(h.sup, a.taskRunId), []);
    release.resolve();
    await job;
    await stop;
    assert.ok(!existsSync(path));
    if (phase === "review" && action === "shutdown") {
      // Shutdown does not apply an approval. The fully reported panel requires explicit resumption.
      assert.deepEqual(terminals(h.sup, a.taskRunId), []);
      const reopened = h.open();
      t.after(() => reopened.sup.shutdown());
      reopened.sup.activePolicy.gateOnPassedAllowed = true;
      await reopened.sup.manageGate("governor", { kind: "resume_review", taskRunId: a.taskRunId, reviewId: "review-1" }, "resume");
      await until(() => terminals(reopened.sup, a.taskRunId).length > 0);
      assert.deepEqual(terminals(reopened.sup, a.taskRunId), ["passed"]);
      assert.deepEqual(reopened.executors.host.specs.map(spec => spec.env.PI_GATE_HEAD_COMMIT), [head]);
    } else {
      assert.deepEqual(terminals(h.sup, a.taskRunId), [phase === "review" ? "interrupted" : "passed"]);
      if (phase === "handover") assert.equal(h.sup.read("governor", a.agentId, "status", 0, 1, null).status.onPassed!.status, "interrupted");
    }
    assert.deepEqual(host.specs.map(spec => spec.argv.at(-1)), [phase]);
  });
}

for (const layout of ["separate", "bare-linked"]) test(`run reviewer copies a ${layout} Git checkout outside the source`, async t => {
  const original = repository();
  const root = testDir("run-layout-");
  const admin = join(root, "meta");
  const repo = layout === "separate" ? original : join(root, "linked");
  if (layout === "separate") git(original, "init", "--separate-git-dir", admin);
  else {
    git(root, "clone", "--bare", original, admin);
    git(root, "--git-dir", admin, "worktree", "add", "--detach", repo);
  }
  const workspace = new GitWorkspaceManager();
  const tree = workspace.describeCheckout(repo)!;
  const frozen = { head: tree.head, clean: true };
  writeFileSync(join(root, ".git"), "gitdir: stale-worktree\n");
  const nested = new ReviewCopies(repo, new InMemoryCheckout());
  assert.ok(!(await nested.prepare(randomUUID(), tree, frozen, () => true, new AbortController().signal)).copied);
  const h = mkSup({ dir: root, workspace, governor: () => ({ ...testGovernor(), cwd: repo }) });
  t.after(() => h.sup.shutdown());
  const a = await h.sup.spawn("governor", { ...writer, gate: running }, "work");
  h.workers[0]!.settle();
  await until(() => !!h.workers[1]?.init);
  const w = h.workers[1]!;
  assert.ok(w.initTools.includes("bash"), JSON.stringify(h.sup.gateController.inspect(a.taskRunId)!.copies));
  const copy = String(w.init!.workdir);
  assert.notEqual(copy, repo);
  assert.equal(git(copy, "rev-parse", "HEAD"), tree.head);
  assert.equal(readFileSync(join(copy, "tracked"), "utf8"), "first\n");
});

test("linked writer cannot place its copy inside a separately administered main checkout", async () => {
  const main = repository();
  const outside = testDir("run-common-");
  git(main, "init", "--separate-git-dir", join(outside, "meta"));
  const linked = join(outside, "linked");
  git(main, "worktree", "add", "--detach", linked);
  const tree = new GitWorkspaceManager().describeCheckout(linked)!;
  const copies = new ReviewCopies(main, new InMemoryCheckout());
  const result = await copies.prepare(randomUUID(), tree, { head: tree.head, clean: true }, () => true, new AbortController().signal);
  assert.ok(!result.copied);
});

for (const flag of ["--assume-unchanged", "--skip-worktree"]) {
  for (const stage of ["base", "new", "launch", "absent"]) test(`${flag} at ${stage} prevents publishing unseen changes`, async t => {
    const h = fixture(t);
    h.sup.activePolicy.gateOnPassedAllowed = true;
    const gate = { ...running, onPassed: { command: "handover" } };
    const a = await h.sup.spawn("governor", { ...writer, gate, notify: "none" }, "work");
    const name = stage === "new" ? "added" : "tracked";
    const path = join(h.repo, name);
    if (stage === "new") {
      writeFileSync(path, "original");
      git(h.repo, "add", name);
      git(h.repo, "commit", "-qm", "add");
    }
    function hide() {
      git(h.repo, "update-index", flag, name);
      if (stage === "absent") unlinkSync(path);
      else writeFileSync(path, "reviewed");
      assert.equal(git(h.repo, "status", "--porcelain"), "");
    }
    if (stage !== "launch") hide();
    h.workers[0]!.settle();
    const w = await reviewer(h, a.taskRunId, 0, 1);
    if (stage === "launch") hide();
    await w.decide(approve("candidate-1"));
    await until(() => terminals(h.sup, a.taskRunId).length === 1);
    const task = h.sup.gateController.inspect(a.taskRunId)!;
    assert.deepEqual([task.candidate!.commit!.clean, w.initTools.includes("bash"), task.terminal,
      h.sup.read("governor", a.agentId, "status", 0, 1, null).status.onPassed?.status, h.executors.host.specs.length],
      [stage === "launch", stage === "launch", "passed", "not_started", 0]);
    if (stage !== "launch") {
      const reason = records(h)[0]!.reason;
      assert.ok(typeof reason === "string" && reason.trim() && w.initText!.includes(reason));
    }
  });
}

test("an incomplete index inventory never proves cleanliness", () => {
  const tree = new GitWorkspaceManager().describeCheckout(repository())!;
  const workspace = { ...tree, baseCommit: tree.head };
  assert.deepEqual(candidateCommit(workspace, 1), { head: tree.head, clean: false, indexFlags: "too_large" });
});

test("unreadable objects report the same access failure as objects outside the reviewer view", async t => {
  const tree = new GitWorkspaceManager().describeCheckout(repository())!;
  const checkout = new InMemoryCheckout();
  const create = t.mock.method(checkout, "create");
  const copies = new ReviewCopies(testDir("run-access-"), checkout);
  const prepare = (visible: boolean) => copies.prepare(randomUUID(), tree, { head: tree.head, clean: true }, () => visible, new AbortController().signal);
  const hidden = await prepare(false);
  assert.ok(!hidden.copied && hidden.reason.trim());
  const access = fs.accessSync;
  t.mock.method(fs, "accessSync", (...args: Parameters<typeof access>) => {
    if (args[0] === join(tree.gitDir, "objects")) throw Object.assign(new Error("denied"), { code: "EACCES" });
    access(...args);
  });
  syncBuiltinESMExports();
  try {
    assert.deepEqual(await prepare(true), hidden);
    assert.equal(create.mock.callCount(), 0);
  } finally { t.mock.restoreAll(); syncBuiltinESMExports(); }
});
