import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import test from "node:test";
import { CONFIG_DIR_NAME, createAgentSession, DefaultResourceLoader, ModelRuntime, SessionManager, SettingsManager } from "@earendil-works/pi-coding-agent";
import { requestPromptCachePreference } from "../../prompt-cache-preference.ts";
import { filePreferences, PREFERENCE_FILE, SESSION_SETTING } from "../settings.ts";

const MODEL = "fixture-claude";
const TEXT = "fixture answer";
const LONG_CACHE = { type: "ephemeral", ttl: "1h" };
const SHORT_CACHE = { type: "ephemeral" };
const answer = [
  { type: "message_start", message: { id: "msg_fixture", type: "message", role: "assistant", model: MODEL, content: [], stop_reason: null, stop_sequence: null, usage: { input_tokens: 10, output_tokens: 0 } } },
  { type: "content_block_start", index: 0, content_block: { type: "text", text: "" } },
  { type: "content_block_delta", index: 0, delta: { type: "text_delta", text: TEXT } },
  { type: "content_block_stop", index: 0 },
  { type: "message_delta", delta: { stop_reason: "end_turn", stop_sequence: null }, usage: { output_tokens: 2 } },
  { type: "message_stop" },
].map(event => `event: ${event.type}\ndata: ${JSON.stringify(event)}\n\n`).join("");

// Read only the cache controls, at the transport boundary after the real adapter serializes a request.
function controls(raw: string): unknown[] {
  const result: unknown[] = [];
  JSON.parse(raw, (key, value: unknown) => {
    if (key === "cache_control") result.push(value);
    return value;
  });
  return result;
}

test("the loaded extension applies scoped preferences to the actual routed provider on the next wire request", async (t) => {
  const root = mkdtempSync(join(tmpdir(), "prompt-cache-wire-"));
  t.after(() => rmSync(root, { force: true, recursive: true }));
  const previous = process.env["PI_CODING_AGENT_DIR"];
  const retention = process.env["PI_CACHE_RETENTION"];
  process.env["PI_CODING_AGENT_DIR"] = root;
  process.env["PI_CACHE_RETENTION"] = "long";
  t.after(() => {
    if (previous === undefined) delete process.env["PI_CODING_AGENT_DIR"]; else process.env["PI_CODING_AGENT_DIR"] = previous;
    if (retention === undefined) delete process.env["PI_CACHE_RETENTION"]; else process.env["PI_CACHE_RETENTION"] = retention;
  });
  const requests: { path: string | undefined; controls: unknown[] }[] = [];
  const server = createServer(async (req, res) => {
    const chunks: Buffer[] = [];
    for await (const chunk of req) chunks.push(Buffer.from(chunk));
    requests.push({ path: req.url, controls: controls(Buffer.concat(chunks).toString("utf8")) });
    res.writeHead(200, { "content-type": "text/event-stream" });
    res.end(answer);
  });
  await new Promise<void>(done => server.listen(0, "127.0.0.1", done));
  t.after(async () => { server.closeAllConnections(); await new Promise<void>(done => server.close(() => done())); });
  const address = server.address();
  assert.ok(address !== null && typeof address !== "string");
  const runtime = await ModelRuntime.create({ authPath: join(root, "auth.json"), modelsPath: null, allowModelNetwork: false });
  for (const provider of ["first", "second"]) {
    runtime.registerProvider(provider, {
      api: "anthropic-messages", baseUrl: `http://127.0.0.1:${address.port}/${provider}`, apiKey: "fixture-only",
      models: [{ id: MODEL, name: "Fixture", reasoning: false, input: ["text"], contextWindow: 80_000, maxTokens: 1024,
        cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 } }],
    });
  }
  const first = runtime.getModel("first", MODEL), second = runtime.getModel("second", MODEL);
  assert.ok(first); assert.ok(second);
  runtime.registerVirtualModel({ provider: "router", id: "auto", name: "Fixture Router", route: () => ({ model: first, thinkingLevel: "off" }) });
  const routed = runtime.getModel("router", "auto");
  assert.ok(routed);
  filePreferences.write(join(root, CONFIG_DIR_NAME, PREFERENCE_FILE), { first: "short", router: "long" });
  const settings = SettingsManager.inMemory({ compaction: { enabled: false }, cacheWarming: "off", retry: { enabled: false } });
  settings.setProjectTrusted(true);
  const workerPreferences: unknown[] = [];
  const loader = new DefaultResourceLoader({ cwd: root, agentDir: root, settingsManager: settings,
    additionalExtensionPaths: [resolve(import.meta.dirname, "../index.ts")],
    extensionFactories: [pi => { pi.on("prompt_cache_request", (event, ctx) => {
      workerPreferences.push(requestPromptCachePreference(pi.events, event.model.provider, ctx));
    }); }],
    noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true });
  await loader.reload();
  assert.deepEqual(loader.getExtensions().errors, []);
  const manager = SessionManager.inMemory(root);
  const { session } = await createAgentSession({ cwd: root, agentDir: root, modelRuntime: runtime, model: routed, thinkingLevel: "off",
    settingsManager: settings, resourceLoader: loader, sessionManager: manager, tools: [] });
  t.after(async () => { await session.abort(); session.dispose(); });
  const errors: unknown[] = [];
  await session.bindExtensions({ mode: "rpc", onError: error => errors.push(error) });

  await session.prompt("Project selects short for the first provider.");
  manager.appendCustomEntry(SESSION_SETTING, { version: 1, sessionId: manager.getSessionId(), providers: { first: "long" } });
  await session.prompt("The session now selects long for the first provider.");
  await session.setModel(second);
  await session.prompt("Only this provider can override its managed default.");
  filePreferences.write(join(root, PREFERENCE_FILE), { second: "short" });
  await session.prompt("A saved global setting is picked up on the next request.");
  assert.deepEqual(errors, []);
  assert.deepEqual(workerPreferences, ["short", "long", undefined, "short"], "the worker preference resolves through the loaded extension for the same provider");
  assert.deepEqual(requests.map(request => request.path), ["/first/v1/messages?beta=true", "/first/v1/messages?beta=true", "/second/v1/messages?beta=true", "/second/v1/messages?beta=true"]);
  for (const [index, expected] of [SHORT_CACHE, LONG_CACHE, LONG_CACHE, SHORT_CACHE].entries()) {
    const sent = requests[index]!.controls;
    assert.ok(sent.length > 0);
    for (const control of sent) assert.deepEqual(control, expected);
  }
  assert.equal(session.getLastAssistantText(), TEXT);
});
