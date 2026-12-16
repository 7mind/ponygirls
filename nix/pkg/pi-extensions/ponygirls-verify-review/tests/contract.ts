import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import type { Contract } from "../src/plan.ts";
import { verify, type Packet, type VerificationHost, type Decision, type Thread } from "../src/coordinator.ts";

export const SUITE = "printf '%s\\n' 'VERIFY_REVIEW_PASS normal'";
export const FAIL = "echo failed; exit 7";
export const EDIT = "printf '\\nchanged\\n' >> source";
export const APPROVE: Decision = { verdict: "approve", note: "No counterexample" };
export const REVISE: Decision = { verdict: "revise", note: "The empty input needs correction" };
export const plan = (worktree: string): Contract => ({
  worktree, files: ["source"], requirements: "Preserve the order of the input.", suite: SUITE,
  cases: [{ id: "normal", command: FAIL }, { id: "empty", command: "true" }], second: true,
});
export interface Scene {
  host: VerificationHost;
  worktree: string;
  change(): void;
  packets: Packet[];
}
export function contract(name: string, create: (t: TestContext, decide: (p: Packet) => Decision) => Scene) {
  test(`${name}: checks only observed gaps; returns to the primary; the second receives no prior verdict or author hint`, async t => {
    const { host, worktree, change, packets } = create(t, p => p.role === "initial" ? REVISE : APPROVE);
    const thread: Thread = { plan: plan(worktree), history: [] };
    const signal = new AbortController().signal;
    const a = await verify(host, thread, "empty?", signal);
    assert.equal(a.outcome, "revise");
    assert.deepEqual(a.checks.map(c => c.id), ["suite", "empty"]);
    assert.deepEqual(packets.map(p => p.role), ["initial"]);
    change();
    const b = await verify(host, thread, "Did the change handle the empty input?", signal);
    assert.equal(b.outcome, "passed");
    assert.notEqual(a.revision, b.revision);
    assert.equal(a.contract, b.contract);
    assert.deepEqual(b.checks, a.checks);
    assert.deepEqual(packets.map(p => p.role), ["initial", "return", "second"]);
    const [, primary, second] = packets;
    assert.deepEqual(primary.previous.map(p => p.answer), [REVISE]);
    assert.deepEqual(second.previous, []);
    assert.notEqual(primary.focus, second.focus);
    assert.equal(second.revision, primary.revision);
    assert.equal(second.changes, primary.changes);
    assert.equal(second.requirements, thread.plan.requirements);
    assert.notEqual(primary.changes, packets[0].changes);
  });
  test(`${name}: a failed suite, missing proof or failed gap cannot reach review`, async t => {
    const { host, worktree, packets } = create(t, () => APPROVE);
    const p = plan(worktree);
    for (const [suite, failed] of [[FAIL, "suite"], ["true", "normal"], ["echo 'VERIFY_REVIEW_PASS normal-extra'", "normal"]]) {
      const r = await verify(host, { plan: { ...p, suite }, history: [] }, "order", new AbortController().signal);
      assert.equal(r.outcome, "blocked");
      assert.equal(r.checks.at(-1)?.id, failed);
      assert.equal(r.checks.at(-1)?.passed, false);
    }
    assert.equal(packets.length, 0);
  });
  test(`${name}: reject candidate drift during a check and during sign-off`, async t => {
    const a = create(t, () => APPROVE);
    const signal = new AbortController().signal;
    const run = (s: Scene, suite: string) => verify(s.host, { plan: { ...plan(s.worktree), suite }, history: [] }, "edge", signal);
    assert.equal((await run(a, EDIT)).outcome, "blocked");
    assert.equal(a.packets.length, 0);
    const b = create(t, p => { if (p.role === "second") b.change(); return APPROVE; });
    const r = await run(b, SUITE);
    assert.equal(r.outcome, "blocked");
    assert.equal(b.packets.length, 2);
    assert.match(r.reason!, /changed/);
  });
  test(`${name}: a returning primary and a new second both have to approve the latest revision`, async t => {
    const { host, worktree, packets } = create(t, p => p.role === "second" ? REVISE : APPROVE);
    const r = await verify(host, { plan: plan(worktree), history: [] }, "focus", new AbortController().signal);
    assert.equal(r.outcome, "revise");
    assert.deepEqual(r.reviews.map(v => v.verdict), ["approve", "revise"]);
    const p = { ...plan(worktree), second: false };
    const next = await verify(host, { plan: p, history: [] }, "focus", new AbortController().signal);
    assert.notEqual(r.contract, next.contract);
    assert.equal(next.outcome, "passed");
    assert.equal(packets.length, 3);
  });
}
