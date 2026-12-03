/**
 * A gate or a review as a governing tool takes it, and the controller's input it becomes: a reviewer's provider and
 * model id become its model, one reviewer a panel of one, and everything else is handed on for the controller to check.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { normalizeGateSpec } from "../src/gate.ts";
import { defaultSupervisorPolicy } from "../src/policy.ts";
import { specificationInput, type SpecificationArgument } from "../src/tools.ts";

const opus = { provider: "anthropic", id: "claude-opus-5" };
const sol = { provider: "openai-codex", id: "gpt-6.2-sol" };
const thrown = (argument: unknown): string => {
  try { specificationInput(argument as SpecificationArgument); } catch (e) { return `${(e as { code?: string }).code}: ${(e as Error).message}`; }
  return "accepted";
};

test("one reviewer named beside the rubric is a panel of one", () => {
  assert.deepEqual(specificationInput({ provider: "anthropic", model: "claude-opus-5", thinkingLevel: "high", prompt: "rubric" }), { reviewers: [{ model: opus, thinkingLevel: "high" }], prompt: "rubric" });
});

test("a panel keeps its order and each reviewer's own rubric; rounds, checks and promised outputs are handed on", () => {
  const argument: SpecificationArgument = {
    reviewers: [{ provider: "openai-codex", model: "gpt-6.2-sol", thinkingLevel: "low", prompt: "Windows" }, { provider: "anthropic", model: "claude-opus-5", thinkingLevel: "high" }],
    prompt: "shared", maxRounds: null, checks: [{ id: "tests", command: "npm test", timeoutMs: 1000 }], promisedOutputs: ["docs/A.md"],
  };
  const before = JSON.stringify(argument);
  assert.deepEqual(specificationInput(argument), {
    reviewers: [{ model: sol, thinkingLevel: "low", prompt: "Windows" }, { model: opus, thinkingLevel: "high" }],
    prompt: "shared", maxRounds: null, checks: [{ id: "tests", command: "npm test", timeoutMs: 1000 }], promisedOutputs: ["docs/A.md"],
  });
  assert.equal(JSON.stringify(argument), before, "the argument is not changed");
});

test("the controller accepts what the conversion yields and refuses what is left for it to check", () => {
  const policy = defaultSupervisorPolicy();
  policy.allowedModels = [opus, sol];
  const one = { provider: "anthropic", model: "claude-opus-5", thinkingLevel: "high" };
  const normalized = normalizeGateSpec(specificationInput({ reviewers: [one, { provider: "openai-codex", model: "gpt-6.2-sol", thinkingLevel: "low", prompt: "own" }], prompt: "shared" }), policy);
  assert.ok(normalized.ok);
  assert.deepEqual(normalized.spec.reviewers, [{ model: opus, thinkingLevel: "high", prompt: "shared" }, { model: sol, thinkingLevel: "low", prompt: "own" }]);
  const single = normalizeGateSpec(specificationInput({ ...one, prompt: "rubric", maxRounds: 2 }), policy);
  assert.ok(single.ok);
  assert.deepEqual([single.spec.reviewers, single.spec.maxRounds], [[{ model: opus, thinkingLevel: "high", prompt: "rubric" }], 2]);
  const refused = (argument: SpecificationArgument, mode: "gate" | "review" = "gate"): string => {
    const result = normalizeGateSpec(specificationInput(argument), policy, mode);
    assert.equal(result.ok, false);
    return result.ok ? "" : `${result.error.code}: ${result.error.message}`;
  };
  assert.match(refused(one), /INVALID: reviewer.prompt required/);
  assert.match(refused({ ...one, provider: "other", prompt: "p" }), /POLICY_DENIED: reviewer model other\/claude-opus-5 not in root allowlist/);
  assert.match(refused({ ...one, prompt: "p", maxRounds: 0 }), /INVALID: gate.maxRounds must be a positive integer or null/);
  assert.match(refused({ ...one, prompt: "p", checks: [] }, "review"), /INVALID: review does not accept gate rounds, checks, or promised outputs/, "a review with what only a gate has");
});

test("who reviews is checked in the words of the declaration, before the controller sees it", () => {
  const one = { provider: "anthropic", model: "claude-opus-5", thinkingLevel: "high", prompt: "p" };
  assert.match(thrown({ ...one, reviewers: [one] }), /INVALID: pass provider, model and thinkingLevel for one reviewer, or reviewers for a panel, not both/);
  // A thinking level beside a panel is not a shared one: each reviewer of a panel carries its own.
  assert.match(thrown({ thinkingLevel: "high", prompt: "p", reviewers: [one] }), /INVALID: pass provider, model and thinkingLevel for one reviewer, or reviewers for a panel, not both/);
  assert.match(thrown({ prompt: "p" }), /INVALID: name one reviewer by provider, model and thinkingLevel, or a panel as a nonempty list of reviewers/);
  assert.match(thrown({ prompt: "p", reviewers: [] }), /INVALID: name one reviewer/);
  assert.match(thrown({ prompt: "p", reviewers: one }), /INVALID: name one reviewer/, "a panel that is not a list");
  for (const key of ["provider", "model", "thinkingLevel"] as const) {
    assert.match(thrown({ ...one, [key]: undefined }), /INVALID: one reviewer must carry provider, model and thinkingLevel, each a nonempty string/, `one reviewer without ${key}`);
    assert.match(thrown({ prompt: "p", reviewers: [one, { ...one, [key]: "" }] }), /INVALID: a reviewer of the panel must carry provider, model and thinkingLevel, each a nonempty string/, `a panel reviewer with an empty ${key}`);
  }
  // The shape before this one: the model as an object, with the thinking level beside it or in it.
  assert.match(thrown({ model: opus, thinkingLevel: "high", prompt: "p" }), /INVALID: one reviewer must carry provider, model and thinkingLevel/);
  assert.match(thrown({ prompt: "p", reviewers: [{ model: { ...opus, thinkingLevel: "high" } }] }), /INVALID: a reviewer of the panel must carry provider, model and thinkingLevel/);
  assert.match(thrown({ prompt: "p", reviewers: [null] }), /INVALID: a reviewer of the panel must carry provider, model and thinkingLevel/);
  assert.match(thrown(null), /INVALID: review configuration must be an object/);
  assert.match(thrown("anthropic/claude-opus-5"), /INVALID: review configuration must be an object/);
});
