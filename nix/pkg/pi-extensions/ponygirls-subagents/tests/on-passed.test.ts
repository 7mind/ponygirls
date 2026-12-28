import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { writeFileSync } from "node:fs";
import { join } from "node:path";
import test, { type TestContext } from "node:test";
import { setImmediate as drain } from "node:timers/promises";
import { normalizeGateSpec, type GateSpecInput, type OnPassedSpec } from "../src/gate.ts";
import { NoticeDelivery, type NoticeMessage } from "../src/notice-delivery.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { parseNotices } from "../src/render.ts";
import { InMemoryRunStore, type RunStore } from "../src/store.ts";
import type { Notify } from "../src/types.ts";
import { GitWorkspaceManager } from "../src/workspace.ts";
import { approve, blocked, gateSpec, mkSup, terminals } from "./ctl-worker.ts";
import { testGovernor } from "./fake-worker.ts";
import { testDir } from "./test-dirs.ts";

const hook = { command: "handover" };
const gate = { ...gateSpec(), onPassed: hook };
const writer = { taskName: "unit", profile: "writer", message: "work", isolation: "none" } as const;

function fixture(t: TestContext, enable: boolean) {
  const repo = testDir("pass-repo-");
  const git = (...args: string[]) => execFileSync("git", ["-C", repo, "-c", "user.name=test", "-c", "user.email=test@example.invalid", ...args], { timeout: 5000, encoding: "utf8" }).trim();
  git("init", "-q");
  git("commit", "-qm", "base", "--allow-empty");
  const base = git("rev-parse", "HEAD");
  const open = (store: RunStore) => {
    const messages: NoticeMessage[] = [];
    let pump: NoticeDelivery;
    const h = mkSup({ store, workspace: new GitWorkspaceManager(), governor: () => ({ ...testGovernor(), cwd: repo }),
      onChange: () => pump.changed(), policy: p => {
        if (enable) p.gateOnPassedAllowed = true;
        p.gateCheckTimeoutCeilingMs = 7200000;
        p.repos = [{ repoId: "repo", checkoutPath: repo, readRoots: [repo], allowWriters: true }];
        p.maxDepth = 2;
        p.nesting = true;
      } });
    const { sup, byAgent } = h;
    pump = new NoticeDelivery(sup, { submit: message => messages.push(message), error: error => assert.fail(String(error)) }, store.durableSeq());
    pump.changed();
    const stop = async () => { pump.dispose(); await sup.shutdown(); };
    t.after(stop);
    const notices = () => messages.flatMap(m => parseNotices(m.content[0]!.text));
    const records = () => store.readSince(0, Number.MAX_SAFE_INTEGER).records;
    const decide = async (taskRunId: string, verdict: typeof approve) => {
      const state = sup.gateController.inspect(taskRunId)!;
      for (const id of state.reviewerIds) {
        const response = await byAgent(id).at(-1)!.decide(verdict(state.candidate!.candidateId));
        assert.equal(response.isError, false, response.content);
      }
      await drain();
    };
    return { ...h, stop, notices, records, decide, pump };
  };
  return { ...open(new InMemoryRunStore("root-1")), repo, git, base, open };
}

test("policy denies the hook at spawn, gated reuse and retry without altering a legacy pass", async t => {
  const { sup, records, byAgent, decide, notices } = fixture(t, false);
  await assert.rejects(sup.spawn("governor", { ...writer, gate }, "denied"), /gateOnPassedAllowed/);
  const a = await sup.spawn("governor", { ...writer, gate: gateSpec() }, "ordinary");
  byAgent(a.agentId)[0]!.settle();
  await drain();
  await decide(a.taskRunId, approve);
  assert.deepEqual(terminals(sup, a.taskRunId), ["passed"]);
  assert.equal(notices().length, 1);
  assert.ok(!JSON.stringify(records()).includes("onPassed"));
  assert.ok(!JSON.stringify(sup.readReviews("governor", a.agentId, null, { offset: 0, length: null }, 0)).includes("onPassed"));
  await assert.rejects(sup.sendMessage("governor", a.agentId, "task", "next", { gate }, "again"), /gateOnPassedAllowed/);
  await assert.rejects(sup.manageGate("governor", { kind: "retry_review", taskRunId: a.taskRunId, candidateId: "candidate-1", gate }, "retry"), /gateOnPassedAllowed/);
});

test("even enabled, only the governor can request a hook and only on a Git writer gate", async t => {
  const { sup } = fixture(t, true);
  const parent = await sup.spawn("governor", writer, "parent");
  await assert.rejects(sup.spawn(parent.agentId, { ...writer, gate }, "nested"), /FORBIDDEN/);
  await assert.rejects(sup.spawn("governor", { ...writer, profile: "reader", gate }, "reader"), /INVALID/);
  await assert.rejects(sup.spawn("governor", { ...writer, review: gate }, "review"), /INVALID/);
  const bare = mkSup({ governor: () => ({ ...testGovernor(), cwd: testDir("no-git-") }), workspace: new GitWorkspaceManager(), policy: p => { p.gateOnPassedAllowed = true; } });
  t.after(() => bare.sup.shutdown());
  await assert.rejects(bare.sup.spawn("governor", { ...writer, gate }, "non-git"), /INVALID/);
});

test("the hook has the check timeout floor and ceiling, no digest or empty command", () => {
  const p = defaultSupervisorPolicy();
  p.gateOnPassedAllowed = true;
  p.allowedModels = null;
  p.gateCheckTimeoutCeilingMs = 75;
  const valid = (onPassed: OnPassedSpec) => normalizeGateSpec({ ...gate, onPassed }, p).ok;
  assert.ok(valid({ ...hook, timeoutMs: 75 }));
  for (const timeoutMs of [undefined, 76, 0, 0.1]) assert.ok(!valid({ ...hook, timeoutMs }));
  assert.ok(!valid({ ...hook, timeoutMs: 1, digest: "junit" } as OnPassedSpec));
  assert.ok(!valid({ command: " ", timeoutMs: 1 }));
});
