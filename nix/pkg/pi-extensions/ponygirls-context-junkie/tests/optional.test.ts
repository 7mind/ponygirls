import assert from "node:assert/strict";
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { createAgentSession, createEventBus, DefaultResourceLoader, SessionManager, type ExtensionUIContext, type ExtensionWidgetOptions, type KeybindingsManager as PiKeybindingsManager } from "@earendil-works/pi-coding-agent";
import { KeybindingsManager, TUI_KEYBINDINGS, type TUI, type TuiMouseEvent } from "@earendil-works/pi-tui";
import { renderLayoutFrame } from "@earendil-works/pi-tui/dist/layout.js";
import { BORDER_ORDER, PLAIN_THEME } from "@ponygirls/pi-ui";
import { ADMISSION_PROVIDER_CHANNEL, requestInventory } from "../../context-rules/bridge.ts";
import { observeAdmissions } from "./admission-fixture.ts";

const main = fileURLToPath(new URL("..", import.meta.url));
const sub = fileURLToPath(new URL("../../ponygirls-subagents", import.meta.url));

test("reloading either optional extension revokes the previous session's command and bridge bindings", async t => {
  const root = mkdtempSync(join(tmpdir(), "context-junkie-reload-")); t.after(() => rmSync(root, { recursive: true, force: true }));
  const cwd = join(root, "cwd"), agentDir = join(root, "agent"); mkdirSync(cwd); mkdirSync(agentDir);
  writeFileSync(join(agentDir, "context-junkie.json"), JSON.stringify({ version: 1, enabled: false }));
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = agentDir;
  t.after(() => { if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous; });
  const eventBus = createEventBus();
  let publications = 0;
  eventBus.on(ADMISSION_PROVIDER_CHANNEL, () => { publications++; });
  const resourceLoader = new DefaultResourceLoader({ cwd, agentDir, eventBus });
  await resourceLoader.reload();
  const sessionManager = SessionManager.inMemory(cwd);
  const binding = { rootSessionId: sessionManager.getSessionId(), cwd };
  const { session } = await createAgentSession({ cwd, agentDir, resourceLoader, sessionManager });
  t.after(() => session.dispose()); await session.bindExtensions({});
  for (const extensions of [[main], [sub], [main, sub], [sub, main], [sub], [main], []]) {
    writeFileSync(join(agentDir, "settings.json"), JSON.stringify({ extensions }));
    await session.reload();
    const commands = session.extensionRunner.getRegisteredCommands().map(c => c.name);
    assert.deepEqual(commands.filter(name => name === "agents" || name === "context-junkie").sort(), extensions.map(p => p === main ? "context-junkie" : "agents").sort());
    assert.equal(publications, 0);
    assert.deepEqual(requestInventory(eventBus, binding), extensions.includes(sub) ? [] : undefined);
    assert.equal(requestInventory(eventBus, { ...binding, cwd: root }), undefined);
  }
});

test("Pi dispatches the branch badge to the existing pane without a model request", { timeout: 10000 }, async t => {
  const root = mkdtempSync(join(tmpdir(), "context-junkie-badge-"));
  const cwd = join(root, "cwd"), agentDir = join(root, "agent"), native = join(cwd, "AGENTS.md");
  mkdirSync(cwd); mkdirSync(agentDir); writeFileSync(native, "NATIVE");
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = agentDir;
  t.after(() => {
    if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous;
    rmSync(root, { recursive: true, force: true });
  });
  const eventBus = createEventBus(), bridge = observeAdmissions(eventBus);
  const resourceLoader = new DefaultResourceLoader({
    cwd, agentDir, eventBus, additionalExtensionPaths: [main],
    agentsFilesOverride: ({ agentsFiles }) => ({ agentsFiles: agentsFiles.filter(file => file.path === native) }),
  });
  await resourceLoader.reload();
  assert.deepEqual(resourceLoader.getExtensions().errors, []);
  const sessionManager = SessionManager.inMemory(cwd);
  sessionManager.appendMessage({ role: "user", content: "Branch before discovery", timestamp: 1 });
  const before = sessionManager.getLeafId(); assert.ok(before);
  const binding = { rootSessionId: sessionManager.getSessionId(), cwd };
  const { session } = await createAgentSession({ cwd, agentDir, resourceLoader, sessionManager });
  t.after(() => session.dispose());
  let inferences = 0;
  session.agent.streamFunction = () => { inferences++; throw new Error("Unexpected model request"); };
  const widgets = new Map<string, { factory: NonNullable<Parameters<ExtensionUIContext["setWidget"]>[1]>; options?: ExtensionWidgetOptions }>();
  const views: string[] = [], notices: string[] = [], errors: unknown[] = [];
  let viewReady: ((text: string) => void) | undefined;
  let save = false;
  let cleared = 0;
  const tui = { requestRender() {} } as TUI;
  const theme = PLAIN_THEME as ExtensionUIContext["theme"];
  const keys = new KeybindingsManager(TUI_KEYBINDINGS, {}) as PiKeybindingsManager;
  const ui: Pick<ExtensionUIContext, "setWidget" | "custom" | "notify"> = {
    setWidget(key, content, options) {
      if (content === undefined) { widgets.delete(key); cleared++; }
      else if (typeof content === "function") widgets.set(key, { factory: content, options });
    },
    custom<T>(factory: Parameters<ExtensionUIContext["custom"]>[0]): Promise<T> {
      const closed = Promise.withResolvers<T>();
      const component = factory(tui, theme, keys, result => closed.resolve(result as T));
      assert.ok(!(component instanceof Promise));
      const width = Math.max(112, native.length + 16);
      const text = renderLayoutFrame(component, width, 25, () => {}).lines.join("\n");
      views.push(text);
      if (save) { save = false; component.handleInput?.(" "); component.handleInput?.("\x13"); }
      else component.handleInput?.("\x1b");
      viewReady?.(text);
      return closed.promise;
    },
    notify(message) { notices.push(message); },
  };
  await session.bindExtensions({ mode: "tui", uiContext: ui as ExtensionUIContext, onError: error => errors.push(error) });
  const badge = () => {
    const entry = widgets.get("context-junkie"); assert.ok(entry);
    assert.deepEqual(entry.options, { placement: "borderBottomLeft", order: BORDER_ORDER.contextJunkie });
    return entry.factory(tui, theme);
  };
  const assertDisabled = () => {
    assert.equal(widgets.has("context-junkie"), false);
    assert.notEqual(bridge.read(binding)?.grants.nested, true);
    assert.notEqual(bridge.read(binding)?.grants.worktree, true);
    assert.notEqual(bridge.read(binding)?.grants.parent, true);
    assert.notEqual(bridge.read(binding)?.grants.global, true);
  };
  assert.equal(badge().render(80)[0].trim(), "🗑️");
  await session.prompt("/context-junkie");
  assert.match(views.at(-1)!, /Context junkie enabled\s+inherit\s+on · default/);
  writeFileSync(join(agentDir, "context-junkie-defaults.json"), JSON.stringify({ version: 1, enabled: false }));
  await session.reload();
  assertDisabled();
  await session.prompt("/context-junkie");
  assert.match(views.at(-1)!, /Context junkie enabled\s+inherit\s+off · managed/);
  save = true;
  await session.prompt("/context-junkie");
  assert.equal(badge().render(80)[0].trim(), "🗑️");
  assert.deepEqual(bridge.read(binding), { mainFiles: [], grants: { nested: true, worktree: true, parent: true, global: true } });
  await session.prompt("/context-junkie off");
  assertDisabled();
  const entries = [...sessionManager.getEntries()];
  await session.prompt("/context-junkie on trailing");
  assert.match(notices.at(-1)!, /^Usage:/);
  assert.deepEqual(sessionManager.getEntries(), entries);
  assertDisabled();
  assert.equal(existsSync(join(agentDir, "context-junkie.json")), false);
  await session.prompt("/context-junkie project on");
  assert.match(notices.at(-1)!, /trusted project/);
  assert.equal(existsSync(join(cwd, ".pi", "context-junkie.json")), false);
  await session.prompt("/context-junkie default on");
  assertDisabled();
  await session.reload();
  assertDisabled();
  await session.prompt("/context-junkie inherit");
  assert.equal(badge().render(80)[0].trim(), "🗑️");
  await session.prompt("/context-junkie global inherit");
  assertDisabled();
  await session.prompt("/context-junkie ON");
  const snapshots = ["one", "two"].map(name => ({ path: join(cwd, name, "AGENTS.md"), content: name }));
  sessionManager.appendCustomEntry("context-junkie.nested", { sessionId: binding.rootSessionId, cwd, files: [...snapshots, snapshots[0]] });
  const after = sessionManager.getLeafId(); assert.ok(after);
  const beforeReload = cleared;
  await session.reload();
  assert.equal(cleared, beforeReload + 1);
  assert.equal(badge().render(80)[0].trim(), "🗑️ 2");
  assert.equal(badge().renderCompact?.(80), "🗑️");
  await session.navigateTree(before, { summarize: false });
  assert.equal(badge().render(80)[0].trim(), "🗑️");
  await session.navigateTree(after, { summarize: false });
  assert.equal(badge().render(80)[0].trim(), "🗑️ 2");
  await session.prompt("/context-junkie status");
  const expected = views.at(-1)!;
  assert.match(expected, /Main — current context files \(3\)/);
  assert.ok(expected.includes(native));
  const mouse: TuiMouseEvent = { type: "press", button: "left", x: 1, y: 0, screenX: 5, screenY: 24, width: 80, height: 25, shift: false, alt: false, ctrl: false };
  assert.equal(badge().handleMouse?.(mouse), undefined);
  const clicked = Promise.withResolvers<string>(); viewReady = clicked.resolve;
  assert.deepEqual(badge().handleMouse?.({ ...mouse, type: "click" }), { handled: true });
  assert.equal(await clicked.promise, expected);
  viewReady = undefined;
  await session.prompt("/context-junkie off");
  assertDisabled();
  await session.prompt("/context-junkie status");
  assert.match(views.at(-1)!, /Main — current context files \(3\)/);
  for (const path of [native, ...snapshots.map(file => file.path)]) assert.ok(views.at(-1)!.includes(path));
  writeFileSync(join(agentDir, "context-junkie.json"), JSON.stringify({ version: 1, mainNested: false }));
  await session.reload();
  assertDisabled();
  await session.prompt("/context-junkie on");
  assert.equal(badge().render(80)[0].trim(), "🗑️ 2");
  await session.prompt("/context-junkie status");
  assert.match(views.at(-1)!, /Main: auto-discover nested AGENTS\.md\s+inherit\s+off · global/);
  assert.match(views.at(-1)!, /Main — current context files \(3\)/);
  assert.equal(inferences, 0);
  assert.deepEqual(sessionManager.getEntries().filter(entry => entry.type === "message"), entries.filter(entry => entry.type === "message"));
  assert.deepEqual(errors, []);
});
