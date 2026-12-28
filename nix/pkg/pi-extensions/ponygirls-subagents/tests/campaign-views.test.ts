import assert from "node:assert/strict";
import test from "node:test";
import { execFileSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import { MemoryIdStore, profileIds } from "../../model-ids.ts";
import { AgentReferences } from "../src/references.ts";
import { InMemoryWorkspaceObserver, type WorkspaceFacts } from "../src/observations.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { DummyWorkspaceManager, GitWorkspaceManager } from "../src/workspace.ts";
import { HISTORY_SCAN_MAX } from "../src/campaign-views.ts";
import { FileRunStore, InMemoryRunStore } from "../src/store.ts";
import { TOOL_RESULT_MAX, Supervisor } from "../src/supervisor.ts";
import { approve, CtlWorker, gateSpec, mkSup, revise, terminals } from "./ctl-worker.ts";
import { testGovernor, TEST_GOVERNOR_CWD, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const reader = (taskName: string) => ({ taskName, profile: "reader" as const, message: "private task text" });

function fields(line: string) {
  return Object.fromEntries(line.split(" ").map(word => word.split("=")));
}

function page(text: string) {
  assert.ok(text.length <= TOOL_RESULT_MAX);
  const lines = text.split("\n");
  const footer = fields(lines.pop()!);
  return { lines, footer };
}

function list(sup: Supervisor, view: "units" | "history", bounds?: { cursor?: number; limit?: number }) {
  const before = sup.runStore.durableSeq();
  const reply = sup.listAgents("governor", { view, ...bounds });
  assert.equal(sup.runStore.durableSeq(), before);
  assert.ok(typeof reply === "string");
  return page(reply);
}

test("default JSON is unchanged; child text views address exactly self, parent and descendants without hidden mail", async t => {
  const { sup, byAgent } = mkSup({ policy: p => { p.nesting = true; p.maxDepth = 3; } });
  t.after(() => sup.shutdown());
  const root = await sup.spawn("governor", reader("owner"), "owner");
  const self = await sup.spawn(root.agentId, reader("self"), "self");
  await sup.spawn(self.agentId, reader("child"), "child");
  const hidden = await sup.spawn(root.agentId, reader("hidden"), "hidden");
  const request = await sup.sendMessage(root.agentId, hidden.agentId, "note", "private question", { requestReply: true }, "ask");
  await sup.sendMessage(hidden.agentId, root.agentId, "note", "private answer", { replyTo: request.messageId }, "answer");
  const worker = byAgent(self.agentId)[0]!;
  const expected = sup.refs.list(sup.listWithCapacity(self.agentId));
  assert.equal((await worker.call("list_agents", {})).content, JSON.stringify(expected));
  assert.deepEqual(expected.agents.map(a => a.path), [root.path, self.path, `${self.path}/child`]);
  const full = sup.refs.list(sup.listWithCapacity("governor"));
  assert.equal(JSON.stringify(sup.listAgents("governor", {})), JSON.stringify(full));
  for (const view of ["units", "history"] as const) {
    const reply = await worker.call("list_agents", { view });
    assert.equal(reply.isError, false, reply.content);
    const { lines } = page(reply.content);
    assert.equal(lines.length, 3);
    assert.doesNotMatch(reply.content, /hidden|private|\/root|question=/);
    for (const [i, line] of lines.entries()) {
      const [id, name] = line.split(" ").slice(view === "units" ? 0 : 1);
      assert.equal(id, expected.agents[i]!.id);
      assert.equal(name, expected.agents[i]!.path.split("/").at(-1));
      const read = await worker.call("read_agent", { target: id, view: "status" });
      assert.equal(JSON.parse(read.content).status.id, id);
    }
  }
  const questions = list(sup, "history").lines.map(line => fields(line).question).filter(Boolean);
  assert.deepEqual(questions, ["asked", "answered"]);
  for (const args of [{ view: "other" }, { view: "history", cursor: -1 }, { view: "history", limit: 0 }, { limit: 1 }, { view: "units", cursor: 0 }]) {
    const reply = await worker.call("list_agents", args);
    assert.equal(reply.isError, true);
    assert.match(reply.content, /^INVALID:/);
  }
});

for (const backend of ["file", "memory"]) test(`${backend}: a silent journal page advances to the exact scan bound, then limit one consumes each event once`, async t => {
  const dir = testDir("history-scan-");
  const store = backend === "file" ? new FileRunStore(dir, "root-1") : new InMemoryRunStore("root-1");
  const { sup } = mkSup({ store, dir });
  t.after(() => sup.shutdown());
  const agent = await sup.spawn("governor", reader("history"), "spawn");
  const start = store.durableSeq();
  store.appendBatch(Array.from({ length: HISTORY_SCAN_MAX + 1 }, () => ({ kind: "recovery.event" as const, body: { phase: "background" } })));
  const a = store.append("agent.quarantined", { agentId: agent.agentId, reason: "private reason" });
  const b = store.append("agent.closed", { agentId: agent.agentId });
  const empty = list(sup, "history", { cursor: start, limit: 1 });
  assert.deepEqual(empty.lines, []);
  assert.equal(Number(empty.footer.cursor), start + HISTORY_SCAN_MAX);
  assert.equal(empty.footer.end, "false");
  const one = list(sup, "history", { cursor: Number(empty.footer.cursor), limit: 1 });
  assert.equal(one.lines.length, 1);
  assert.equal(one.lines[0]!.split(" ")[3], a.kind);
  assert.doesNotMatch(one.lines[0]!, /private/);
  assert.equal(Number(one.footer.cursor), a.seq);
  assert.equal(one.footer.end, "false");
  const two = list(sup, "history", { cursor: Number(one.footer.cursor), limit: 1 });
  assert.equal(two.lines.length, 1);
  assert.equal(two.lines[0]!.split(" ")[3], b.kind);
  assert.equal(Number(two.footer.cursor), b.seq);
  assert.equal(two.footer.end, "true");
  const end = list(sup, "history", { cursor: b.seq });
  assert.deepEqual(end.lines, []);
  assert.deepEqual(end.footer, two.footer);
  assert.throws(() => sup.listAgents("governor", { view: "history", cursor: b.seq + 1 }), {
    code: "INVALID", message: new RegExp(`\\b${b.seq}\\b`),
  });
});

function unit(sup: Supervisor, name: string) {
  const line = list(sup, "units").lines.find(line => line.split(" ")[1] === name);
  assert.ok(line);
  return fields(line);
}

test("views ignore expired questions without sweeping, even a question that would be expired by the JSON list", async t => {
  t.mock.timers.enable({ apis: ["Date"], now: Date.now() });
  const { sup, workers } = mkSup({});
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", reader("asker"), "spawn");
  await workers[0]!.question("private question");
  const deadline = sup.read("governor", run.agentId, "status", 0, 1, null).status.openQuestion!.deadlineAt;
  assert.ok("asksGovernor" in unit(sup, "asker"));
  t.mock.timers.setTime(Date.parse(deadline));
  assert.ok(!("asksGovernor" in unit(sup, "asker")));
  assert.doesNotMatch(list(sup, "history").lines.join("\n"), /private/);
  const seq = sup.runStore.durableSeq();
  assert.equal(sup.list("governor")[0]!.openQuestion, null);
  assert.ok(sup.runStore.durableSeq() > seq);
});

const writer = { profile: "writer", message: "private work", isolation: "none" } as const;

test("a previous run's late observation is labelled, including omitted paths, not confused with the new run", async t => {
  const workspace = new DummyWorkspaceManager();
  workspace.checkout = { workTree: TEST_GOVERNOR_CWD, gitDir: join(TEST_GOVERNOR_CWD, ".git"), head: "a".repeat(40) };
  const observer = new InMemoryWorkspaceObserver();
  const observed = Promise.withResolvers<WorkspaceFacts>();
  observer.handler = () => observed.promise;
  const workers: CtlWorker[] = [];
  const sup = new Supervisor({ workspace, workspaceObserver: observer, governor: testGovernor, policy: defaultSupervisorPolicy(),
    rootId: "facts", rootDir: testDir("views-overlap-"), workerFactory: ({ agentId }) => {
      const worker = new CtlWorker(agentId);
      workers.push(worker);
      return worker;
    } });
  t.after(() => sup.shutdown());
  const run = await sup.spawn("governor", { ...writer, taskName: "late", scope: [], result: "record" }, "spawn");
  workers[0]!.settle();
  await until(() => observer.calls.length > 0);
  assert.equal(unit(sup, "late").facts, "pending");
  await sup.sendMessage("governor", run.agentId, "task", "next", {}, "reuse");
  observed.resolve({ head: "b".repeat(40), base: "a".repeat(40), changed: 5, dirty: 0, shared: true, outsideScope: ["private/file"], outsideOmitted: 3 });
  await until(() => unit(sup, "late").changed === "5");
  const current = unit(sup, "late");
  assert.equal(current.agentStatement, "pending");
  assert.ok("previousRunFacts" in current);
  const history = list(sup, "history").lines;
  assert.doesNotMatch(history.join("\n"), /private/);
  for (const row of [current, fields(history.find(line => line.includes("task.facts"))!)]) {
    assert.ok("overlap" in row && "clean" in row);
    assert.equal(row.head, "b".repeat(12));
    assert.equal(row.outside, "4");
  }
});

test("gate rounds, checks, terminal outcome, distinct worker facts and statements agree live, in single-event pages and on reopen", async t => {
  const dir = testDir("campaign-");
  const repo = testDir("campaign-repo-");
  const git = (...args: string[]) => execFileSync("git", args, { cwd: repo, timeout: 5000, encoding: "utf8" }).trim();
  git("init", "-q");
  git("-c", "user.name=test", "-c", "user.email=test@example.com", "commit", "--allow-empty", "-qm", "base");
  const head = git("rev-parse", "HEAD").slice(0, 12);
  const open = () => mkSup({ dir, store: new FileRunStore(dir, "root-1"), refs: new AgentReferences(profileIds(dir, "root-1")),
    workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }),
    policy: p => { p.repos = [{ repoId: "repo", checkoutPath: repo, readRoots: [repo], allowWriters: true }]; } });
  let h = open();
  t.after(() => h.sup.shutdown());
  const { sup, byAgent } = h;
  const missing = await sup.spawn("governor", { ...reader("reader"), result: "record" }, "reader");
  const actor = byAgent(missing.agentId)[0]!;
  const ask = await actor.question("private question");
  assert.equal(ask.isError, false, ask.content);
  const replyTo = sup.refs.resolve("message", JSON.parse(ask.content).messageId);
  await sup.sendMessage("governor", missing.agentId, "note", "private answer", { replyTo }, "answer");
  actor.settle();
  await until(() => sup.quiescent(missing.agentId));
  const next = await sup.sendMessage("governor", missing.agentId, "task", "private follow-up", {}, "followup");
  await until(() => actor.taskRunId === next.taskRunId);
  actor.settle();
  await until(() => sup.quiescent(missing.agentId));
  const sandbox = await sup.spawn("governor", { ...writer, taskName: "sandbox", isolation: "sandbox", repoId: "repo" }, "sandbox");
  byAgent(sandbox.agentId)[0]!.settle();
  await until(() => unit(sup, "sandbox").unavailable === "sandboxed");
  const gate = { reviewers: [gateSpec(), gateSpec()], checks: [{ id: "private-check", command: "test" }] };
  const run = await sup.spawn("governor", { ...writer, taskName: "unit", scope: ["allowed"], result: "record", gate }, "unit");
  const main = byAgent(run.agentId)[0]!;
  const panel = sup.gateController.inspect(run.taskRunId)!.reviewerIds;
  h.executors.host.handler = spec => ({ exitCode: spec.task ? 1 : 0, signal: null, timedOut: false, truncated: false, stdout: "private output", stderr: "", stopConfirmed: true });
  const task = await main.call("bg_task", { action: "spawn", command: "work", label: "private\nlabel" });
  assert.equal(task.isError, false, task.content);
  assert.equal((await main.call("bg_task", { action: "wait", id: JSON.parse(task.content).id })).isError, false);
  main.settle("succeeded", "private candidate");
  await until(() => panel.every(id => !!byAgent(id)[0]?.init));
  await byAgent(panel[1]!)[0]!.decide(revise("candidate-1"));
  await byAgent(panel[0]!)[0]!.decide(approve("candidate-1"));
  await until(() => main.generation === 2);
  assert.equal(unit(sup, "unit").verdicts, "1:approve,2:revise");
  writeFileSync(join(repo, "private-file"), "changed");
  await main.call("submit_result", { ready: false, open: [{ kind: "question", text: "private question" }], notes: "private notes" });
  main.settle();
  await until(() => panel.every(id => !!byAgent(id)[1]?.init));
  await byAgent(panel[1]!)[1]!.decide(approve("candidate-2"));
  const underway = unit(sup, "unit");
  assert.equal(underway.round, "2");
  assert.equal(underway.verdicts, "2:approve");
  await byAgent(panel[0]!)[1]!.decide(approve("candidate-2"));
  await until(() => terminals(sup, run.taskRunId).length === 1 && unit(sup, "unit").head === head);
  const final = unit(sup, "unit");
  assert.equal(final.outcome, "passed");
  assert.equal(final.agentReady, "false");
  assert.equal(final.agentOpen, "1");
  assert.equal(unit(sup, "reader").agentStatement, "missing");
  const units = list(sup, "units");
  const history = list(sup, "history", { limit: 100 });
  assert.doesNotMatch([...units.lines, ...history.lines].join("\n"), /private|\/root|\x1b/);
  const mail = history.lines.filter(line => line.split(" ")[3]!.startsWith("mailbox."));
  assert.deepEqual(mail.map(line => [line.split(" ")[2], fields(line).question ?? fields(line).task]),
    [["reader", "asked"], ["reader", "answered"], ["reader", "accepted"]]);
  const events = history.lines.filter(line => line.split(" ")[2] === "unit");
  const ofKind = (kind: string) => events.filter(line => line.split(" ")[3] === kind).map(fields);
  assert.equal(ofKind("agent.spawned")[0]!.scope, "true");
  assert.deepEqual(ofKind("gate.round_admitted").map(e => e.candidate), ["candidate-1", "candidate-2"]);
  assert.deepEqual(ofKind("gate.evidence").map(e => [e.round, e.passed]), [["1", "1"], ["2", "1"]]);
  assert.deepEqual(ofKind("gate.decision").map(e => [e.round, e.reviewer, e.verdict]),
    [["1", "2", "revise"], ["1", "1", "approve"], ["2", "2", "approve"], ["2", "1", "approve"]]);
  assert.equal(ofKind("task.terminal")[0]!.gate, "ended");
  assert.equal(ofKind("task.terminal")[0]!.outcome, final.outcome);
  assert.equal(ofKind("task.statement")[0]!.agentOpen, final.agentOpen);
  for (const row of [final, ofKind("task.facts")[0]!]) {
    assert.equal(row.head, head);
    assert.deepEqual([row.dirty, row.changed, row.outside, row.tasks, row.failed], ["1", "1", "1", "1", "1"]);
  }
  let cursor = 0;
  const eventsByOne: string[] = [];
  while (cursor < sup.runStore.durableSeq()) {
    const next = list(sup, "history", { cursor, limit: 1 });
    assert.ok(next.lines.length <= 1 && Number(next.footer.cursor) > cursor);
    cursor = Number(next.footer.cursor);
    eventsByOne.push(...next.lines);
  }
  assert.deepEqual(eventsByOne, history.lines);
  await sup.shutdown();
  h = open();
  assert.deepEqual(list(h.sup, "history", { limit: 100 }).lines, history.lines);
  assert.deepEqual(list(h.sup, "units").lines, units.lines);
});

test("a restored panel without a recorded mode is a gate in units, registration and terminal history", async t => {
  const h = mkSup({});
  const run = await h.sup.spawn("governor", { ...reader("legacy"), gate: gateSpec() }, "spawn");
  h.workers[0]!.settle();
  await until(() => !!h.workers[1]?.init);
  await h.workers[1]!.decide(approve("candidate-1"));
  await until(() => terminals(h.sup, run.taskRunId).length === 1);
  await h.sup.shutdown();
  const store = new InMemoryRunStore("root-1");
  for (const { kind, body } of h.sup.runStore.readSince(0, 100).records) {
    if (kind === "gate.registered") {
      const { mode, ...spec } = body.spec as Record<string, unknown>;
      store.append(kind, { ...body, spec });
    } else store.append(kind, body);
  }
  const { sup } = mkSup({ store });
  t.after(() => sup.shutdown());
  assert.equal(unit(sup, "legacy").mode, "gate");
  const history = list(sup, "history").lines;
  assert.equal(fields(history.find(line => line.includes("gate.registered"))!).mode, "gate");
  assert.equal(fields(history.find(line => line.includes("task.terminal"))!).gate, "ended");
});

class TracedStore extends InMemoryRunStore {
  reads: Array<{ after: number; count: number }> = [];
  override readSince(cursor: number, limit: number) {
    const page = super.readSince(cursor, limit);
    this.reads.push({ after: cursor, count: page.records.length });
    return page;
  }
}

test("oversized views keep whole lines, issue only the addresses printed and continue without gaps across hostile names", async t => {
  const seed = mkSup({});
  await seed.sup.spawn("governor", reader("template"), "spawn");
  const template = seed.sup.runStore.readSince(0, 100).records.find(r => r.kind === "agent.spawned")!.body;
  await seed.sup.shutdown();
  const ids = new MemoryIdStore().scope("root-1");
  const issued: string[] = [];
  const refs = new AgentReferences({
    resolve: ids.resolve,
    short(kind, native) {
      assert.equal(kind, "agent");
      issued.push(native);
      return ids.short(kind, native);
    },
  });
  const store = new TracedStore("root-1");
  const count = 400;
  const agents = Array.from({ length: count }, () => randomUUID());
  for (const [i, agentId] of agents.entries()) {
    const hostile = `${String(i).padStart(3, "0")}=\n\u2028\u202e\x1b[31m name ${"猫".repeat(200)}`;
    store.append("agent.spawned", { ...template, agentId, taskRunId: randomUUID(), requestId: String(i), path: `/root/${hostile}`,
      model: { id: hostile, provider: hostile, thinkingLevel: "low" } });
  }
  const { sup } = mkSup({ store, refs });
  t.after(() => sup.shutdown());
  const units = list(sup, "units");
  assert.ok(units.lines.length > 0 && units.lines.length < count);
  assert.deepEqual(issued, agents.slice(0, units.lines.length));
  assert.equal(Number(units.footer.omitted), count - units.lines.length);
  assert.equal(units.footer.created, String(count));
  for (const [i, line] of units.lines.entries()) {
    const [id, slug, state] = line.split(" ");
    assert.equal(ids.resolve("agent", id!), agents[i]);
    assert.equal(state, "state=queued");
    assert.doesNotMatch(line, /[\u2028\u202e\x1b]/u);
    assert.match(decodeURIComponent(slug!), /=\n/);
  }
  store.reads.length = 0;
  let cursor = 0;
  let printed = 0;
  while (cursor < store.durableSeq()) {
    issued.length = 0;
    const { lines, footer } = list(sup, "history", { cursor, limit: 100 });
    assert.ok(lines.length > 0 && lines.length < 100);
    assert.deepEqual(issued, agents.slice(printed, printed + lines.length));
    printed += lines.length;
    for (const [i, line] of lines.entries()) {
      assert.doesNotMatch(line, /[\u2028\u202e\x1b]/u);
      assert.equal(ids.resolve("agent", line.split(" ")[1]!), agents[cursor + i]);
      assert.equal(fields(line).task, "accepted");
      assert.equal(fields(line).model, fields(line).provider);
      assert.match(fields(line).model, /%3D%0A/);
    }
    assert.ok(Number(footer.cursor) > cursor);
    cursor = Number(footer.cursor);
    assert.equal(footer.end, String(cursor === store.durableSeq()));
  }
  assert.equal(printed, count);
  let consumed = 0;
  for (const read of store.reads) {
    assert.equal(read.after, consumed);
    consumed += read.count;
  }
  assert.equal(consumed, store.durableSeq());
});
