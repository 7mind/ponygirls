import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import test, { type TestContext } from "node:test";
import { InMemoryRunStore } from "../src/store.ts";
import { GitWorkspaceManager } from "../src/workspace.ts";
import { approve, gateSpec, mkSup, terminals } from "./ctl-worker.ts";
import { testGovernor, until } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const writer = { taskName: "write", message: "work", profile: "writer", isolation: "none" } as const;
const gate = { ...gateSpec(), enforceScope: {} };
const command = { id: "scope", command: "build" };

function fixture(t: TestContext) {
  const repo = testDir("scope-repo-"), dir = testDir("scope-journal-");
  const git = (...args: string[]) => execFileSync("git", ["-c", "user.name=test", "-c", "user.email=test@example.invalid", ...args],
    { cwd: repo, timeout: 5000, encoding: "utf8" }).trim();
  git("init", "-q");
  git("commit", "-qm", "initial", "--allow-empty");
  const open = (store: InMemoryRunStore) => {
    const h = mkSup({ dir, store, governor: () => ({ ...testGovernor(), cwd: repo }), workspace: new GitWorkspaceManager(),
      policy: p => { p.gateBypassAllowed = true; } });
    t.after(() => h.sup.shutdown());
    return h;
  };
  const store = new InMemoryRunStore("root-1");
  return { ...open(store), open, store, repo, git };
}

async function reviewer(h: ReturnType<typeof mkSup>, run: string, generation: number) {
  const id = h.sup.gateController.inspect(run)!.reviewerIds[0]!;
  await until(() => !!h.byAgent(id)[generation]?.initText);
  return h.byAgent(id)[generation]!;
}

test("scope gates reject unusable workspaces, id collisions and revision expressions before allocation", async t => {
  const { sup } = mkSup({});
  t.after(() => sup.shutdown());
  const scoped = { ...writer, gate, scope: [] };
  for (const isolation of ["worktree", "none"] as const) {
    await assert.rejects(sup.spawn("governor", { ...scoped, isolation }, "spawn"), /INVALID: .*Git/);
  }
  await assert.rejects(sup.spawn("governor", { ...scoped, isolation: "sandbox" }, "spawn"), /INVALID: .*sandbox/);
  await assert.rejects(sup.spawn("governor", { ...writer, gate }, "spawn"), /INVALID: .*scope/);
  await assert.rejects(sup.spawn("governor", { ...writer, profile: "reader", gate }, "spawn"), /INVALID: .*writer/);
  const h = fixture(t);
  for (const ref of ["", "--help", "a b", "a..b", "a~", "a^2", "a@{1}", "a:b", "refs//a", "a.lock", "a/.b", "a\n"]) {
    await assert.rejects(h.sup.spawn("governor", { ...scoped, gate: { ...gate, enforceScope: { ref } } }, "spawn"), /INVALID/);
  }
  await assert.rejects(h.sup.spawn("governor", { ...scoped, gate: { ...gate, checks: [command] } }, "spawn"), /INVALID/);
  assert.deepEqual(h.sup.list("governor"), []);
});

test("legacy scope command evidence is byte-identical; followup and retry cannot add enforcement without a scope", async t => {
  const h = fixture(t);
  const stdout = "compiled";
  h.executors.host.handler = () => ({ exitCode: 0, stdout, stderr: "", signal: null, timedOut: false, truncated: false });
  const { agentId, taskRunId } = await h.sup.spawn("governor", { ...writer, gate: { ...gateSpec(), checks: [command] } }, "spawn");
  h.byAgent(agentId)[0]!.settle();
  const panel = await reviewer(h, taskRunId, 0);
  const evidence = h.store.readSince(0, 100).records.find(r => r.kind === "gate.evidence")!;
  assert.equal(JSON.stringify(evidence.body), JSON.stringify({ agentId, taskRunId, round: 1, evidence: [{ id: command.id, exitCode: 0, output: stdout }] }));
  await panel.decide(approve("candidate-1"));
  await until(() => h.sup.quiescent(agentId));
  assert.deepEqual(terminals(h.sup, taskRunId), ["passed"]);
  assert.equal(h.executors.host.specs.length, 2);
  await assert.rejects(h.sup.sendMessage("governor", agentId, "task", "next", { gate }, "followup"), /INVALID: .*scope/);
  await assert.rejects(h.sup.manageGate("governor", { kind: "retry_review", taskRunId, candidateId: "candidate-1", gate }, "retry"), /INVALID: .*scope/);
});
