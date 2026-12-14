import assert from "node:assert/strict";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { SessionManager } from "@earendil-works/pi-coding-agent";
import { filePreferences, PREFERENCE_FILE, SESSION_SETTING, PromptCachePreferences, type PreferenceStore } from "../settings.ts";

type Overrides = ReturnType<PreferenceStore["read"]>;

function memoryPreferences(): PreferenceStore {
  const files = new Map<string, Overrides>();
  return {
    read: path => ({ ...files.get(path) }),
    write: (path, overrides) => { files.set(path, { ...overrides }); },
    update(path, change) { this.write(path, change(this.read(path))); },
  };
}

for (const [name, makeStore] of [["memory", memoryPreferences], ["files", () => filePreferences]] as const) {
  test(`${name}: each provider inherits independently across scopes and sessions`, (t) => {
    const root = mkdtempSync(join(tmpdir(), "prompt-cache-settings-"));
    t.after(() => rmSync(root, { force: true, recursive: true }));
    const path = join(root, "global", PREFERENCE_FILE);
    const sessionManager = SessionManager.create(root, root);
    let trusted = true;
    const ctx = { cwd: root, sessionManager, isProjectTrusted: () => trusted };
    const storage = makeStore();
    const make = () => new PromptCachePreferences(storage, path, "long", entry => sessionManager.appendCustomEntry(SESSION_SETTING, entry));
    const config = make();
    const signal = new AbortController().signal;
    const first = "first-claude", second = "second-claude";
    assert.deepEqual(config.effective(ctx, second), { value: "long", origin: "managed" });
    assert.equal(config.request(ctx, second), undefined);

    config.apply(ctx, "global", [{ key: first, op: "set", value: "short" }, { key: second, op: "set", value: "long" }], signal);
    config.apply(ctx, "project", [{ key: first, op: "set", value: "long" }], signal);
    assert.deepEqual(config.effective(ctx, first), { value: "long", origin: "project" });
    assert.deepEqual(config.effective(ctx, second), { value: "long", origin: "global" });
    config.apply(ctx, "session", [{ key: first, op: "set", value: "short" }, { key: second, op: "set", value: "short" }], signal);
    assert.equal(config.request(ctx, first), "short");
    assert.deepEqual(config.effective(ctx, first), { value: "short", origin: "session" });
    const saved = sessionManager.getSessionFile();
    assert.ok(saved);
    // An actual resumed session keeps the overrides without replaying them into the prompt.
    sessionManager.appendMessage({ role: "user", content: [{ type: "text", text: "Persist this session" }], timestamp: 0 });
    sessionManager.appendMessage({ role: "assistant", provider: "first-claude", model: "local", api: "anthropic-messages", content: [{ type: "text", text: "ok" }], stopReason: "stop", timestamp: 1,
      usage: { input: 1, output: 1, totalTokens: 2, cacheRead: 0, cacheWrite: 0, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } } });
    assert.deepEqual(make().effective({ ...ctx, sessionManager: SessionManager.open(saved) }, first), { value: "short", origin: "session" });
    assert.deepEqual(make().effective({ ...ctx, sessionManager: SessionManager.inMemory(root) }, first), { value: "long", origin: "project" });
    config.apply(ctx, "session", [{ key: first, op: "inherit" }], signal);
    assert.deepEqual(config.effective(ctx, first), { value: "long", origin: "project" });
    assert.deepEqual(config.effective(ctx, second), { value: "short", origin: "session" });
    trusted = false;
    assert.deepEqual(config.effective(ctx, first), { value: "short", origin: "global" });
    assert.throws(() => config.apply(ctx, "project", [{ key: first, op: "inherit" }], signal), /not trusted/);
    trusted = true;
    assert.deepEqual(config.effective(ctx, first), { value: "long", origin: "project" });
  });
}

test("an unreadable or invalid project file cannot affect an untrusted session", (t) => {
  const root = mkdtempSync(join(tmpdir(), "prompt-cache-untrusted-"));
  t.after(() => rmSync(root, { force: true, recursive: true }));
  const ctx = { cwd: root, sessionManager: SessionManager.inMemory(root), isProjectTrusted: () => false };
  const config = new PromptCachePreferences(filePreferences, join(root, "global.json"), "long", () => {});
  const path = config.snapshot(ctx, ["fixture"]).targets.project;
  filePreferences.write(path, {});
  writeFileSync(path, '{"version":1,"providers":{"fixture":"forever"}}');
  assert.deepEqual(config.effective(ctx, "fixture"), { value: "long", origin: "managed" });
  assert.throws(() => config.effective({ ...ctx, isProjectTrusted: () => true }, "fixture"), /Invalid prompt-cache preferences/);
});
