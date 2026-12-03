import assert from "node:assert/strict";
import test from "node:test";
import { normalizeGateSpec, validateGateDecision, DEFAULT_GATE_MAX_ROUNDS } from "../src/gate.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";

function policy() {
  const p = defaultSupervisorPolicy();
  p.allowedModels = [{ provider: "p", id: "m" }];
  return p;
}

test("default round semantics: maxRounds 3; null needs authority", () => {
  assert.equal(DEFAULT_GATE_MAX_ROUNDS, 3);
  const ok = normalizeGateSpec({ model: { provider: "p", id: "m" }, thinkingLevel: "high", prompt: "rubric" }, policy());
  assert.ok(ok.ok);
  if (ok.ok) assert.equal(ok.spec.maxRounds, 3);
  const unlimited = normalizeGateSpec({ model: { provider: "p", id: "m" }, thinkingLevel: "high", prompt: "rubric", maxRounds: null }, policy());
  assert.equal(unlimited.ok, false); // ceiling 3 forbids disabling
  const p2 = policy();
  p2.gateMaxRoundsCeiling = null;
  const unlimited2 = normalizeGateSpec({ model: { provider: "p", id: "m" }, thinkingLevel: "high", prompt: "rubric", maxRounds: null }, p2);
  assert.ok(unlimited2.ok);
  if (unlimited2.ok) assert.equal(unlimited2.spec.maxRounds, null);
  const zero = normalizeGateSpec({ model: { provider: "p", id: "m" }, thinkingLevel: "high", prompt: "rubric", maxRounds: 0 }, p2);
  assert.equal(zero.ok, false);
});

test("gate model outside the allowlist is rejected (no silent clamp)", () => {
  const res = normalizeGateSpec({ model: { provider: "evil", id: "x" }, thinkingLevel: "high", prompt: "r" }, policy());
  assert.equal(res.ok, false);
});

test("null allowlist permits any gate model", () => {
  const p = policy();
  p.allowedModels = null;
  const res = normalizeGateSpec({ model: { provider: "any", id: "thing" }, thinkingLevel: "high", prompt: "r" }, p);
  assert.ok(res.ok);
});

test("approve/revise/blocked validate strictly; malformed output is distinct", () => {
  const paths = new Set(["src/a.ts"]);
  const checks = new Set(["check-1"]);
  const approve = validateGateDecision({ schemaVersion: 1, candidateId: "c-1", decision: "approve", advisories: [] }, "c-1", paths, checks);
  assert.ok(approve.ok);
  const approveWithBlockers = validateGateDecision(
    { schemaVersion: 1, candidateId: "c-1", decision: "approve", blockers: [{ id: "F", target: "t", problem: "p", requiredChange: "c", evidenceRefs: ["c-1:src/a.ts"] }], advisories: [] },
    "c-1",
    paths,
    checks,
  );
  assert.equal(approveWithBlockers.ok, false);
  const reviseEmpty = validateGateDecision({ schemaVersion: 1, candidateId: "c-1", decision: "revise", blockers: [], advisories: [] }, "c-1", paths, checks);
  assert.equal(reviseEmpty.ok, false);
  const revise = validateGateDecision(
    {
      schemaVersion: 1,
      candidateId: "c-1",
      decision: "revise",
      blockers: [{ id: "F1", target: "src/a.ts:1", problem: "empty input", requiredChange: "handle it", evidenceRefs: ["c-1:src/a.ts", "check-1:output"] }],
      advisories: [],
    },
    "c-1",
    paths,
    checks,
  );
  assert.ok(revise.ok);
  const wrongCandidate = validateGateDecision({ schemaVersion: 1, candidateId: "c-2", decision: "approve", advisories: [] }, "c-1", paths, checks);
  assert.equal(wrongCandidate.ok, false);
  const unknownKey = validateGateDecision({ schemaVersion: 1, candidateId: "c-1", decision: "approve", advisories: [], extra: 1 }, "c-1", paths, checks);
  assert.equal(unknownKey.ok, false);
  const badRef = validateGateDecision(
    {
      schemaVersion: 1,
      candidateId: "c-1",
      decision: "revise",
      blockers: [{ id: "F1", target: "t", problem: "p", requiredChange: "c", evidenceRefs: ["c-9:elsewhere"] }],
      advisories: [],
    },
    "c-1",
    paths,
    checks,
  );
  assert.equal(badRef.ok, false);
  const blocked = validateGateDecision(
    { schemaVersion: 1, candidateId: "c-1", decision: "blocked", reason: "no data", missingPrerequisites: ["dataset"] },
    "c-1",
    paths,
    checks,
  );
  assert.ok(blocked.ok);
});

test("an approval with an empty list of blockers is the approval without the key", () => {
  const paths = new Set(["src/a.ts"]);
  const checks = new Set(["check-1"]);
  const advisory = { id: "A1", target: "src/a.ts:1", problem: "name is unclear", requiredChange: "rename it", evidenceRefs: ["c-1:src/a.ts"] };
  const submission = { schemaVersion: 1, candidateId: "c-1", decision: "approve", advisories: [advisory] };
  const withoutKey = validateGateDecision(submission, "c-1", paths, checks);
  assert.ok(withoutKey.ok);
  const emptyList = validateGateDecision({ ...submission, blockers: [] }, "c-1", paths, checks);
  assert.ok(emptyList.ok, emptyList.ok ? "" : emptyList.error.message);
  assert.deepEqual(emptyList.decision, withoutKey.decision);
  assert.deepEqual(emptyList.decision, { schemaVersion: 1, candidateId: "c-1", decision: "approve", advisories: [advisory] });
  assert.equal(Object.hasOwn(emptyList.decision, "blockers"), false);
});

test("an approval whose blockers is a non-empty list or not a list is refused with the message for blockers", () => {
  const paths = new Set(["src/a.ts"]);
  const checks = new Set(["check-1"]);
  const blocker = { id: "F", target: "t", problem: "p", requiredChange: "c", evidenceRefs: ["c-1:src/a.ts"] };
  const refused: [string, unknown][] = [
    ["a list of one blocker", [blocker]],
    ["a list of one entry that is not a finding", [{}]],
    ["null", null],
    ["false", false],
    ["a string", "none"],
    ["an empty string", ""],
    ["a number", 0],
    ["an object", {}],
    ["an object with a length of 0", { length: 0 }],
  ];
  for (const [what, blockers] of refused) {
    const res = validateGateDecision({ schemaVersion: 1, candidateId: "c-1", decision: "approve", blockers, advisories: [] }, "c-1", paths, checks);
    assert.equal(res.ok, false, what);
    if (!res.ok) assert.match(res.error.message, /approve must not carry blockers/, what);
  }
});
