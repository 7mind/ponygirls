import assert from "node:assert/strict";
import test from "node:test";
import type { Api, Model } from "@earendil-works/pi-ai";
import { cacheControl, providerControl } from "../capabilities.ts";

const model: Model<Api> = {
  id: "local-test-model", name: "Fixture", provider: "anthropic", api: "anthropic-messages", baseUrl: "https://api.anthropic.com",
  input: ["text"], reasoning: false, contextWindow: 80_000, maxTokens: 1024,
  cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 },
};

test("the retention claim follows the adapter and the model's compatibility flags", () => {
  const codex = { ...model, provider: "openai-codex", api: "openai-codex-responses" };
  const noLong = { ...model, compat: { supportsLongCacheRetention: false } };
  assert.equal(cacheControl(model), "1h");
  assert.equal(cacheControl({ ...model, api: "ai-gateway-anthropic-messages", provider: "ai-gateway-anthropic" }), "1h");
  const bridge = { ...model, api: "claude-code-stream-json", provider: "claude-code", baseUrl: "process://claude-code" };
  assert.equal(cacheControl(bridge), cacheControl(model));
  assert.equal(cacheControl({ ...bridge, compat: noLong.compat }), "unsupported");
  assert.equal(cacheControl(codex), "unsupported");
  assert.equal(cacheControl(noLong), "unsupported");
  assert.equal(cacheControl({ ...model, provider: "openai", api: "openai-responses" }), "24h");
  assert.equal(cacheControl({ ...model, provider: "openai", api: "openai-responses", compat: { supportsExplicitPromptCacheMode: true } }), "30m");
  assert.equal(cacheControl({ ...model, provider: "other-completions", api: "openai-completions" }), "unknown");
  assert.equal(providerControl([model, noLong]), "mixed");
  assert.equal(providerControl([codex]), "unsupported");
});
