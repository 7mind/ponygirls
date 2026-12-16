import assert from "node:assert/strict";
import test from "node:test";
import { MemoryHost } from "../src/memory.ts";
import { MAX_ROUNDS, verify, type Execution, type Packet, type Thread } from "../src/coordinator.ts";
import { request, supported } from "../src/plan.ts";
import { APPROVE, contract, EDIT, FAIL, plan, SUITE } from "./contract.ts";

function pass(output: string): Execution { return { ok: true, output, truncated: false }; }
contract("memory", (_t, decide) => {
  const packets: Packet[] = [];
  const host = new MemoryHost("original", p => { packets.push(p); return decide(p); });
  const change = () => { host.changes += "\nchanged\n"; };
  host.commands.set(SUITE, () => pass("VERIFY_REVIEW_PASS normal\n"));
  host.commands.set(FAIL, () => ({ ...pass("failed"), ok: false }));
  host.commands.set("true", () => pass(""));
  host.commands.set("echo 'VERIFY_REVIEW_PASS normal-extra'", () => pass("VERIFY_REVIEW_PASS normal-extra\n"));
  host.commands.set(EDIT, () => { change(); return pass(""); });
  return { host, change, worktree: "/workspace", packets };
});

test("no trust in a truncated receipt; cancellation cuts off all following operations", async () => {
  const controller = new AbortController();
  const events: string[] = [];
  const host = new MemoryHost("initial", () => { events.push("review"); return APPROVE; });
  host.commands.set(SUITE, () => ({ ...pass("VERIFY_REVIEW_PASS normal"), truncated: true }));
  host.commands.set(FAIL, () => { events.push("gap"); controller.abort(); return pass(""); });
  host.commands.set("true", () => { events.push("next"); return pass(""); });
  const r = await verify(host, { plan: plan("/workspace"), history: [] }, "risk", controller.signal);
  assert.equal(r.outcome, "blocked");
  assert.deepEqual(events, ["gap"]);
});

test("bounded returns cannot silently replace a blocked verdict", async () => {
  const host = new MemoryHost("change", () => ({ verdict: "blocked", note: "need a spec" }));
  host.commands.set(SUITE, () => pass("VERIFY_REVIEW_PASS normal\nVERIFY_REVIEW_PASS empty"));
  const thread: Thread = { plan: plan("/workspace"), history: [] };
  const run = () => verify(host, thread, "risk", new AbortController().signal);
  for (let i = 0; i < MAX_ROUNDS; i++) assert.equal((await run()).outcome, "blocked");
  await assert.rejects(run, /limit/);
});

test("one plan or a continuation; unambiguous worktree-relative paths and case IDs", () => {
  const good = plan("/w");
  const parse = (input: unknown) => request(input, "/w");
  assert.deepEqual(parse({ risk: "edge", plan: good }), { risk: "edge", plan: good });
  for (const patch of [{ files: ["../s"] }, { files: ["a//b"] }, { files: [".git/config"] }, { cases: [good.cases[0], good.cases[0]] },
    { files: [] }, { requirements: "   " }, { second: "yes" }, { suite: "bad\0command" }, { base: "--help" }]) {
    assert.throws(() => parse({ risk: "edge", plan: { ...good, ...patch } }));
  }
  assert.throws(() => parse({ risk: "edge", plan: good, followUp: "reuse" }));
  assert.throws(() => parse({ risk: "edge" }));
  assert.equal(supported({ provider: "fixture-provider", id: "gpt-6.2-sol" }), false);
  assert.equal(supported({ provider: "openai-codex", id: "gpt-6.2-astra" }), false);
});
