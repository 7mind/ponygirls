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

// What the gate keeps of a submission beside the verdict itself: the answer text of an approval and of a
// revision, and the advisories of a blocked verdict (design draft 20261203-1955, section 3).
const keptPaths = new Set(["src/a.ts"]);
const keptChecks = new Set(["check-1"]);
const answerText = 'Read: src/a.ts, all of it.\n\tSampled: "the parser" — naïve über Größe, 検査 ✓\nNot looked at: the build.\n';
const advisoryOne = { id: "A1", target: "src/a.ts:1", problem: "name is unclear", requiredChange: "rename it", evidenceRefs: ["c-1:src/a.ts"] };
const advisoryTwo = { id: "A2", target: "src/a.ts:9", problem: "comment is stale", requiredChange: "update it", evidenceRefs: ["check-1:output", "c-1:answer"] };
const blockerOne = { id: "F1", target: "src/a.ts:3", problem: "empty input", requiredChange: "handle it", evidenceRefs: ["c-1:src/a.ts"] };
const approval = { schemaVersion: 1, candidateId: "c-1", decision: "approve", advisories: [advisoryOne] };
const revision = { schemaVersion: 1, candidateId: "c-1", decision: "revise", blockers: [blockerOne], advisories: [advisoryOne] };
const blockedVerdict = { schemaVersion: 1, candidateId: "c-1", decision: "blocked", reason: "no data", missingPrerequisites: ["dataset"] };

/** The recorded verdict of a submission that must be accepted, as a plain record. */
function recorded(submission: Record<string, unknown>): Record<string, unknown> {
  const res = validateGateDecision(submission, "c-1", keptPaths, keptChecks);
  assert.ok(res.ok, res.ok ? "" : res.error.message);
  return res.decision as Record<string, unknown>;
}

/** The message with which a submission is refused, or "accepted": a table of these shows every row of a failure at once. */
function outcome(submission: Record<string, unknown>): string {
  const res = validateGateDecision(submission, "c-1", keptPaths, keptChecks);
  return res.ok ? "accepted" : res.error.message;
}

test("an approval's answer text is recorded unchanged, as the last key", () => {
  const decision = recorded({ ...approval, reason: answerText });
  assert.equal(decision["reason"], answerText);
  assert.deepEqual(Object.keys(decision), ["schemaVersion", "candidateId", "decision", "advisories", "reason"]);
  assert.deepEqual(decision, { schemaVersion: 1, candidateId: "c-1", decision: "approve", advisories: [advisoryOne], reason: answerText });
});

test("a revision's answer text is recorded unchanged, as the last key", () => {
  const decision = recorded({ ...revision, reason: answerText });
  assert.equal(decision["reason"], answerText);
  assert.deepEqual(Object.keys(decision), ["schemaVersion", "candidateId", "decision", "blockers", "advisories", "reason"]);
  assert.deepEqual(decision, { schemaVersion: 1, candidateId: "c-1", decision: "revise", blockers: [blockerOne], advisories: [advisoryOne], reason: answerText });
});

test("an answer text of one character or of blanks only is kept as given", () => {
  const texts = [" ", "x", "\n", "  padded  "];
  assert.deepEqual(texts.map((text) => recorded({ ...approval, reason: text })["reason"]), texts);
  assert.deepEqual(texts.map((text) => recorded({ ...revision, reason: text })["reason"]), texts);
});

test("a long answer text is recorded whole", () => {
  // Longer than any bound of this extension on a text (a result's 8,000 characters, a tool result's 24,000).
  const long = Array.from({ length: 2000 }, (_, i) => `${i}: question "${i}" — answered ✓, 50 characters or so.\n`).join("");
  assert.ok(long.length > 100_000);
  for (const submission of [approval, revision]) {
    const kept = recorded({ ...submission, reason: long })["reason"];
    assert.equal(typeof kept, "string", submission.decision);
    assert.equal((kept as string).length, long.length, submission.decision);
    assert.ok(kept === long, `${submission.decision}: the recorded text differs from the one sent`);
  }
});

test("an approval and a revision without an answer text, or with an empty one, are recorded as before, without the key", () => {
  for (const [what, extra] of [["without the key", {}], ["with an empty string", { reason: "" }]] as const) {
    const approved = recorded({ ...approval, ...extra });
    assert.deepEqual(approved, { schemaVersion: 1, candidateId: "c-1", decision: "approve", advisories: [advisoryOne] }, what);
    assert.deepEqual(Object.keys(approved), ["schemaVersion", "candidateId", "decision", "advisories"], what);
    assert.equal(Object.hasOwn(approved, "reason"), false, what);
    const revised = recorded({ ...revision, ...extra });
    assert.deepEqual(revised, { schemaVersion: 1, candidateId: "c-1", decision: "revise", blockers: [blockerOne], advisories: [advisoryOne] }, what);
    assert.deepEqual(Object.keys(revised), ["schemaVersion", "candidateId", "decision", "blockers", "advisories"], what);
    assert.equal(Object.hasOwn(revised, "reason"), false, what);
  }
});

test("an approval or a revision whose answer text is not a string is refused", () => {
  const refused: [string, unknown][] = [
    ["a number", 7],
    ["zero", 0],
    ["false", false],
    ["an object", { text: "fine" }],
    ["an array", ["fine"]],
    ["null", null],
  ];
  const message = "GATE_PROTOCOL_ERROR: reason must be a string";
  assert.deepEqual(refused.map(([what, reason]) => [what, outcome({ ...approval, reason })]), refused.map(([what]) => [what, message]));
  assert.deepEqual(refused.map(([what, reason]) => [what, outcome({ ...revision, reason })]), refused.map(([what]) => [what, message]));
});

test("a blocked verdict's advisories are recorded in order, as the last key", () => {
  const decision = recorded({ ...blockedVerdict, advisories: [advisoryOne, advisoryTwo] });
  assert.deepEqual(decision["advisories"], [advisoryOne, advisoryTwo]);
  assert.deepEqual(Object.keys(decision), ["schemaVersion", "candidateId", "decision", "reason", "missingPrerequisites", "advisories"]);
  assert.deepEqual(decision, { schemaVersion: 1, candidateId: "c-1", decision: "blocked", reason: "no data", missingPrerequisites: ["dataset"], advisories: [advisoryOne, advisoryTwo] });
});

test("a blocked verdict without advisories, or with an empty list, is recorded as before, without the key", () => {
  // A null list is read as an absent one, as it is beside an approval and a revision.
  for (const [what, extra] of [["without the key", {}], ["with an empty list", { advisories: [] }], ["with null", { advisories: null }]] as const) {
    const decision = recorded({ ...blockedVerdict, ...extra });
    assert.deepEqual(decision, { schemaVersion: 1, candidateId: "c-1", decision: "blocked", reason: "no data", missingPrerequisites: ["dataset"] }, what);
    assert.deepEqual(Object.keys(decision), ["schemaVersion", "candidateId", "decision", "reason", "missingPrerequisites"], what);
    assert.equal(Object.hasOwn(decision, "advisories"), false, what);
  }
});

test("a blocked verdict whose advisories fail the check of findings is refused with that check's message", () => {
  const { problem: _problem, ...withoutProblem } = advisoryTwo;
  const refused: [string, unknown, string][] = [
    ["a string", "none", "GATE_PROTOCOL_ERROR: advisories must be an array"],
    ["an entry without a problem", [advisoryOne, withoutProblem], "GATE_PROTOCOL_ERROR: finding.problem must be nonempty"],
    ["two entries with one id", [advisoryOne, { ...advisoryTwo, id: "A1" }], "GATE_PROTOCOL_ERROR: finding ids must be unique"],
    ["an evidence reference to a file that is not the candidate's", [advisoryOne, { ...advisoryTwo, evidenceRefs: ["c-1:src/other.ts"] }], "GATE_PROTOCOL_ERROR: evidence ref c-1:src/other.ts does not resolve to the candidate view"],
  ];
  const expected = refused.map(([what, , message]) => [what, message]);
  assert.deepEqual(refused.map(([what, advisories]) => [what, outcome({ ...blockedVerdict, advisories })]), expected);
  // The same lists beside an approval are refused with the same messages: one check for both.
  assert.deepEqual(refused.map(([what, advisories]) => [what, outcome({ ...approval, advisories })]), expected);
});

test("a submission that is refused today keeps its message when a field the gate now reads is also at fault", () => {
  assert.equal(outcome({ ...approval, advisories: "none", reason: 7 }), "GATE_PROTOCOL_ERROR: advisories must be an array");
  assert.equal(outcome({ ...revision, blockers: [], reason: 7 }), "GATE_PROTOCOL_ERROR: revise requires at least one blocker");
  assert.equal(outcome({ ...revision, advisories: "none", reason: 7 }), "GATE_PROTOCOL_ERROR: advisories must be an array");
  assert.equal(outcome({ ...blockedVerdict, reason: "", advisories: "none" }), "GATE_PROTOCOL_ERROR: blocked requires a nonempty reason");
  assert.equal(outcome({ ...blockedVerdict, missingPrerequisites: [], advisories: "none" }), "GATE_PROTOCOL_ERROR: blocked requires missingPrerequisites");
  assert.equal(outcome({ ...blockedVerdict, missingPrerequisites: [""], advisories: "none" }), "GATE_PROTOCOL_ERROR: missingPrerequisites must be nonempty strings");
});
