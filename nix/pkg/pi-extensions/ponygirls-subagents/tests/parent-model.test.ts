/** Effectual/Good-Communication regressions: parent registration, request auth, lifecycle, and SDK transport. */
import assert from "node:assert/strict";
import test from "node:test";
import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { until } from "./fake-worker.ts";
import { ANSWER, FIRST_KEY, HEADER_SECRET, MODEL, PROVIDER, SECOND_KEY, parentModel as fixture, terminal } from "./parent-model-fixture.ts";

test("portable auth supports tool continuations with known cumulative usage", async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) { t.skip("PI_SUBAGENTS_SDK_ROOT unset"); return; }
  const f = await fixture(t, "tool", "api-key");
  const child = await f.sup.spawn("governor", { taskName: "tool", message: "Read probe.txt.", profile: "reader", model: { provider: PROVIDER, id: MODEL, thinkingLevel: "high" } }, "tool");
  for (const view of [child, f.sup.list("governor")[0]!, f.sup.read("governor", child.agentId, "status", 0, 10, null).status]) {
    assert.equal(view.model, `${PROVIDER}/${MODEL}`);
    assert.equal(view.requestedThinkingLevel, "high");
    assert.equal(view.thinkingLevel, "off");
  }
  const result = await terminal(f.sup, child.agentId, child.taskRunId, 1);
  assert.equal(result.outcome, "succeeded", result.detail);
  assert.equal(f.requests.length, 2);
  assert.equal(f.sup.list("governor")[0]!.usage.inputTokens, 24);
  assert.equal(f.sup.list("governor")[0]!.usage.outputTokens, 8);
  assert.equal(f.sup.list("governor")[0]!.usage.unknown, false);
});

test("retention for the admitted provider applies to the next request of a resident worker", async (t) => {
  let cacheRetention: "long" | "short" = "long";
  const f = await fixture(t, {
    tool: () => undefined, highUsageAt: null,
    configure: () => ({ workerCacheRetention: (provider) => provider === PROVIDER ? cacheRetention : undefined }),
  }, "api-key");
  const child = await f.sup.spawn("governor", { taskName: "retention", message: "Reply briefly.", profile: "reader" }, "retention");
  const first = await terminal(f.sup, child.agentId, child.taskRunId, 1);
  assert.equal(first.outcome, "succeeded", first.detail);
  cacheRetention = "short";
  const next = await f.sup.sendMessage("governor", child.agentId, "task", "Reply again.", {}, "retention-again");
  assert.ok(next.taskRunId);
  const second = await terminal(f.sup, child.agentId, next.taskRunId, 2);
  assert.equal(second.outcome, "succeeded", second.detail);
  assert.deepEqual(f.requests.map((request) => request.cacheRetention), ["24h", undefined]);
  const streams = f.admissions.filter((admission) => admission.reason === "stream");
  assert.equal(streams.length, 2);
  assert.equal(streams[0]!.workerInstanceId, streams[1]!.workerInstanceId);
});

test("missing parent auth fails before transport without leaking provider errors", async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) { t.skip("PI_SUBAGENTS_SDK_ROOT unset"); return; }
  const f = await fixture(t, "text", "api-key");
  f.source.resolveAuth = async () => ({ ok: false, error: FIRST_KEY });
  const child = await f.sup.spawn("governor", { taskName: "missing-auth", message: "Reply briefly.", profile: "reader" }, "missing-auth");
  const result = await terminal(f.sup, child.agentId, child.taskRunId, 1);
  assert.equal(result.outcome, "failed");
  assert.match(result.detail!, /authentication is unavailable/);
  assert.equal(JSON.stringify(result).includes(FIRST_KEY), false);
  assert.equal(f.requests.length, 0);
  assert.equal(f.sup.list("governor")[0]!.usage.inputTokens, 0);
  assert.equal(f.sup.list("governor")[0]!.usage.unknown, false);
});

test("closing a worker during auth resolution fences the late private credentials", async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) { t.skip("PI_SUBAGENTS_SDK_ROOT unset"); return; }
  const f = await fixture(t, "text", "api-key");
  let release!: () => void;
  const blocked = new Promise<void>((resolve) => { release = resolve; });
  let entered = false;
  const resolve = f.source.resolveAuth;
  f.source.resolveAuth = async (selected) => { entered = true; await blocked; return resolve(selected); };
  const child = await f.sup.spawn("governor", { taskName: "closing", message: "Reply briefly.", profile: "reader" }, "closing");
  await until(() => entered, 10_000);
  await f.sup.close("governor", child.agentId, "close");
  release();
  await until(() => f.admissions.some((response) => response.reason === "auth"), 10_000);
  const response = f.admissions.find((response) => response.reason === "auth")!;
  assert.equal(response.ok, false);
  assert.equal(response.auth, undefined);
  assert.equal(f.requests.length, 0);
});

test("parent registrations cannot bypass the explicit model allowlist or custom-stream boundary", async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) { t.skip("PI_SUBAGENTS_SDK_ROOT unset"); return; }
  const f = await fixture(t, "text", "api-key");
  f.policy.allowedModels = [];
  await assert.rejects(f.sup.spawn("governor", { taskName: "denied", message: "Reply.", profile: "reader", model: { provider: PROVIDER, id: MODEL } }, "denied"), { code: "POLICY_DENIED" });
  f.registry.registerProvider(PROVIDER, { ...f.registry.getRegisteredProviderConfig(PROVIDER)!, streamSimple: () => { throw new Error("must not execute"); } });
  await assert.rejects(f.sup.spawn("governor", { taskName: "custom", message: "Reply.", profile: "reader" }, "custom"), { code: "MODEL_UNAVAILABLE" });
  assert.equal(f.sup.admissionScheduler.agentsCreatedCount, 0);
  assert.equal(f.requests.length, 0);
});

for (const overrideEndpoint of [false, true, "rotating"] as const) test(`parent auth survives automatic compaction (endpoint override: ${overrideEndpoint})`, async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) { t.skip("PI_SUBAGENTS_SDK_ROOT unset"); return; }
  const f = await fixture(t, {
    tool: () => undefined, highUsageAt: 2,
    configure: () => ({ workerCacheRetention: () => "long" }),
  }, "api-key");
  let resolutions = 0;
  const resolve = f.source.resolveAuth;
  f.source.resolveAuth = async (selected) => {
    const auth = await resolve(selected);
    if (auth.ok && overrideEndpoint === "rotating") {
      resolutions++;
      return { ...auth, apiKey: `parent-key-${resolutions}`, headers: { "X-Parent-Only": `parent-header-${resolutions}` }, baseUrl: `${f.model.baseUrl}/tenant-${resolutions}` };
    }
    return auth.ok && overrideEndpoint ? { ...auth, baseUrl: `${f.model.baseUrl}/tenant` } : auth;
  };
  const child = await f.sup.spawn("governor", { taskName: "compact", message: "Reply briefly.", profile: "reader" }, "compact");
  assert.equal((await terminal(f.sup, child.agentId, child.taskRunId, 1)).outcome, "succeeded");
  const next = await f.sup.sendMessage("governor", child.agentId, "task", "Reply again.", {}, "compact-again");
  assert.ok(next.taskRunId);
  assert.equal((await terminal(f.sup, child.agentId, next.taskRunId, 2)).outcome, "succeeded");
  if (overrideEndpoint === "rotating") {
    assert.ok(f.requests.every((request) => {
      const scope = request.path!.match(/\/tenant-(\d+)\//)![1];
      return request.key === `Bearer parent-key-${scope}` && request.header === `parent-header-${scope}`;
    }), "each resolved endpoint must receive only its own credential/header pair");
  } else assert.ok(f.requests.every((request) => request.path === (overrideEndpoint ? "/v1/tenant/chat/completions" : "/v1/chat/completions")));
  const entries = readdirSync(join(f.sessionsDir, child.agentId)).filter((name) => name.endsWith(".jsonl")).flatMap((name) => readFileSync(join(f.sessionsDir, child.agentId, name), "utf8").trim().split("\n").map((line) => JSON.parse(line) as { type: string }));
  assert.ok(entries.some((entry) => entry.type === "compaction"), `SDK must persist a real compaction summary; HTTP calls=${f.requests.length}, admissions=${JSON.stringify(f.admissions.map(({ reason, ok, error }) => ({ reason, ok, error })))}`);
  assert.ok(f.requests.length >= 3, "summary must reach stock transport");
  assert.deepEqual(f.requests.map((request) => request.cacheRetention), ["24h", "24h", ...f.requests.slice(2).map(() => undefined)], "compaction requests keep their explicit no-cache setting");
});

test("the worker accepts only the endpoint approved by resolved parent auth", async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) { t.skip("PI_SUBAGENTS_SDK_ROOT unset"); return; }
  const f = await fixture(t, "text", "api-key");
  const resolve = f.source.resolveAuth;
  f.source.resolveAuth = async (selected) => {
    const auth = await resolve(selected);
    return auth.ok ? { ...auth, baseUrl: `${f.model.baseUrl}/tenant` } : auth;
  };
  const child = await f.sup.spawn("governor", { taskName: "parent-endpoint", message: "Reply briefly.", profile: "reader" }, "endpoint");
  const result = await terminal(f.sup, child.agentId, child.taskRunId, 1);
  assert.equal(result.outcome, "succeeded", result.detail);
  assert.equal(f.requests.length, 1);
  assert.equal(f.requests[0]!.path, "/v1/tenant/chat/completions");
});

test("stored OAuth is resolved by the parent rather than shadowing the worker adapter", { timeout: 30_000 }, async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) { t.skip("PI_SUBAGENTS_SDK_ROOT unset"); return; }
  const f = await fixture(t, "text", "oauth");
  const parent = await f.registry.complete(f.model, { messages: [{ role: "user", content: "positive control", timestamp: Date.now() }] }, { maxTokens: 32 });
  assert.equal(parent.content.some((part) => part.type === "text" && part.text === ANSWER), true, parent.errorMessage);
  const child = await f.sup.spawn("governor", { taskName: "parent-oauth", message: "Reply briefly.", profile: "reader", isolation: "none" }, "oauth");
  const result = await terminal(f.sup, child.agentId, child.taskRunId, 1);
  assert.equal(result.outcome, "succeeded", result.detail);
  assert.equal(f.requests.length, 2);
  assert.ok(f.requests.every((request) => request.key === `Bearer ${FIRST_KEY}`));
  assert.ok(f.authCalls > 0);
});

test("a provider usable in the parent also initializes in a worker and resolves fresh parent credentials per request", async (t) => {
  if (!process.env["PI_SUBAGENTS_SDK_ROOT"]) { t.skip("PI_SUBAGENTS_SDK_ROOT unset"); return; }
  const f = await fixture(t, "text", "api-key");
  const parent = await f.registry.complete(f.model, { messages: [{ role: "user", content: "parent positive control", timestamp: Date.now() }] });
  assert.equal(parent.content.filter((block) => block.type === "text").map((block) => block.text).join(""), ANSWER);
  const child = await f.sup.spawn("governor", { taskName: "child", message: "reply", profile: "reader" }, "spawn");
  const first = await terminal(f.sup, child.agentId, child.taskRunId, 1);
  assert.equal(first.outcome, "succeeded", first.detail);
  const firstAuthCalls = f.authCalls;
  assert.ok(firstAuthCalls > 0);
  await f.runtime.setRuntimeApiKey(PROVIDER, SECOND_KEY);
  const next = await f.sup.sendMessage("governor", child.agentId, "task", "reply again", {}, "again");
  assert.ok(next.taskRunId);
  const second = await terminal(f.sup, child.agentId, next.taskRunId, 2);
  assert.equal(second.outcome, "succeeded", second.detail);
  await until(() => f.store.loadCheckpoint(child.agentId)?.ref.generation === 2, 30_000);
  assert.equal(f.sup.read("governor", child.agentId, "result", 0, 100, next.taskRunId).result?.text, ANSWER);
  assert.deepEqual(f.requests.map((request) => request.key), [`Bearer ${FIRST_KEY}`, `Bearer ${FIRST_KEY}`, `Bearer ${SECOND_KEY}`]);
  assert.ok(f.requests.every((request) => request.header === HEADER_SECRET));
  assert.ok(f.authCalls > firstAuthCalls, "retained workers must resolve fresh parent credentials");
  assert.equal(f.sup.admissionScheduler.agentsCreatedCount, 1);
  assert.equal(f.sup.list("governor")[0]?.usage.unknown, false);
  const retained = JSON.stringify(f.store.readSince(0, Number.MAX_SAFE_INTEGER).records) + JSON.stringify(f.sup.list("governor")) + Buffer.from(f.store.loadCheckpoint(child.agentId)!.bytes).toString("utf8");
  for (const secret of [FIRST_KEY, SECOND_KEY, HEADER_SECRET]) assert.equal(retained.includes(secret), false, "credentials must not enter journal, public state, or native history");
});
