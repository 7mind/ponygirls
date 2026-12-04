import assert from "node:assert/strict";
import test, { type TestContext } from "node:test";
import { mkdtemp, mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { CONFIG_DIR_NAME, createEventBus, SessionManager, type ExtensionAPI, type ExtensionContext } from "@earendil-works/pi-coding-agent";
import { PONY_ENTER, PONY_ORDER, collectPonyEntries } from "@ponygirls/pi-ui";
import codegraph from "./index.ts";
import { isolateAgentConfig } from "./test-fixtures.ts";

type Handler = (event: unknown, ctx: ExtensionContext) => unknown;

async function fixture(t: TestContext, launchDisabled = false) {
  const root = await mkdtemp(join(tmpdir(), "cg-settings-"));
  const agent = isolateAgentConfig(t, root);
  const config = join(root, CONFIG_DIR_NAME);
  await mkdir(config);
  const previous = process.env.SMIND_CODEGRAPH_DISABLED;
  if (launchDisabled) process.env.SMIND_CODEGRAPH_DISABLED = "1";
  else delete process.env.SMIND_CODEGRAPH_DISABLED;
  t.after(() => {
    if (previous === undefined) delete process.env.SMIND_CODEGRAPH_DISABLED;
    else process.env.SMIND_CODEGRAPH_DISABLED = previous;
  });
  let session = SessionManager.inMemory(root);
  let trusted = true;
  const notices: { text: string; level: string }[] = [];
  const handlers = new Map<string, Handler>();
  let command: ((args: string, ctx: ExtensionContext) => Promise<void>) | undefined;
  const commands: string[] = [];
  const events = createEventBus();
  codegraph({
    on: (event: string, handler: Handler) => handlers.set(event, handler),
    registerCommand(name: string, entry: { handler: typeof command }) { commands.push(name); command = entry.handler; },
    appendEntry(type: string, data: unknown) { session.appendCustomEntry(type, data); },
    events,
  } as unknown as ExtensionAPI);
  assert.ok(command);
  const ctx = {
    cwd: root, mode: "rpc", hasUI: true,
    get sessionManager() { return session; }, isProjectTrusted: () => trusted,
    ui: {
      custom: () => assert.fail("no TUI in RPC mode"),
      notify: (text: string, level: string) => notices.push({ text, level }),
    },
  } as unknown as ExtensionContext;
  const emit = (event: string, data: object = {}) => handlers.get(event)!({ type: event, ...data }, ctx);
  t.after(async () => {
    await emit("session_shutdown", { reason: "quit" });
    // This fixture owns the scratch directory and its Codegraph test files.
    await rm(root, { recursive: true, force: true });
  });
  return {
    global: join(agent, "codegraph.json"), project: join(config, "codegraph.json"), ctx, notices, emit, events, commands,
    trust: (value: boolean) => { trusted = value; },
    newSession: () => { session = SessionManager.inMemory(root); },
    cg: (args: string, context = ctx) => command!(args, context),
    async inventory() { return (await emit("before_agent_start") as { message: { content: string } }).message.content; },
    async preference(expected: string) {
      await command!("settings", ctx);
      assert.match(notices.at(-1)!.text, new RegExp(expected));
    },
  };
}

// Specified Behavioral-Active / Effectual-Group: scoped commands with real stores and native Pi session records.
test("Codegraph scopes resolve session, trusted project, global, then default; inherit clears only its scope", async (t) => {
  const f = await fixture(t);
  f.emit("session_start", { reason: "startup" });
  await f.preference("ON · default");
  await assert.rejects(readFile(f.global), { code: "ENOENT" });
  assert.match(await f.inventory(), /Codegraph project inventory/);

  await f.cg("global off");
  assert.match(f.notices.at(-1)!.text, /OFF · global/);
  assert.match(await f.inventory(), /automatic Codegraph preparation\/routing is off/);
  await f.cg("project on");
  await f.preference("ON · project");
  await f.cg("off");
  await f.preference("OFF · session");
  await f.emit("session_shutdown", { reason: "reload" });
  f.emit("session_start", { reason: "reload" });
  await f.preference("OFF · session");
  await f.emit("session_tree");
  await f.preference("OFF · session");

  await f.cg("inherit");
  await f.preference("ON · project");
  await f.cg("project inherit");
  await f.preference("OFF · global");
  await f.cg("on");
  await f.preference("ON · session");
  await f.emit("session_shutdown", { reason: "new" });
  f.newSession();
  f.emit("session_start", { reason: "new" });
  await f.preference("OFF · global");
  await f.cg("global inherit");
  await f.preference("ON · default");
  assert.deepEqual(JSON.parse(await readFile(f.global, "utf8")), { version: 2 });
  assert.deepEqual(JSON.parse(await readFile(f.project, "utf8")), { version: 1 });
});

test("an unreadable policy cannot start automation; an untrusted project policy is neither read nor written", async (t) => {
  const f = await fixture(t);
  const malformed = '{"enabled": bad}\n';
  await writeFile(f.project, malformed);
  f.trust(false);
  f.emit("session_start", { reason: "startup" });
  await f.preference("ON · default");
  await f.cg("project off");
  assert.match(f.notices.at(-1)!.text, /require a trusted project/);
  assert.equal(await readFile(f.project, "utf8"), malformed);

  f.trust(true);
  assert.match(await f.inventory(), /automatic Codegraph preparation\/routing is off/);
  assert.equal(f.notices.at(-1)!.level, "error");
  assert.match(f.notices.at(-1)!.text, /Invalid project toggle preferences/);
  const input = { projectPath: "./not canonicalized" };
  assert.equal(await f.emit("tool_call", { toolName: "mcp__codegraph__codegraph_explore", input }), undefined);
  assert.equal(input.projectPath, "./not canonicalized");
  assert.equal(await readFile(f.project, "utf8"), malformed);
  await writeFile(f.project, '{"version":1,"enabled":true}\n');
  assert.match(await f.inventory(), /Codegraph project inventory/, "a later agent start sees a repaired policy");
});

test("an aborted model run does not cancel the operator's /cg off command", async (t) => {
  const f = await fixture(t);
  f.emit("session_start", { reason: "startup" });
  await f.preference("ON · default");
  // Pi can dispatch a slash command while the aborted agent run is still draining.
  await f.cg("off", { ...f.ctx, signal: AbortSignal.abort() });
  assert.match(f.notices.at(-1)!.text, /OFF · session/);
  assert.match(await f.inventory(), /automatic Codegraph preparation\/routing is off/);
});

test("the launch veto survives all saved preferences and settings are text only outside the TUI", async (t) => {
  const f = await fixture(t, true);
  f.emit("session_start", { reason: "startup" });
  await f.cg("on");
  assert.match(f.notices.at(-1)!.text, /OFF · session preference ON.*SMIND_CODEGRAPH_DISABLED=1/);
  assert.match(await f.inventory(), /automatic Codegraph preparation\/routing is off/);
  const json = { ...f.ctx, mode: "json", hasUI: false } as ExtensionContext;
  const diagnostics = t.mock.method(console, "error", () => {});
  const stdout = t.mock.method(console, "log", () => {});
  await f.cg("settings", json);
  assert.equal(stdout.mock.calls.length, 0);
  assert.match(String(diagnostics.mock.calls[0]?.arguments[0]), /SMIND_CODEGRAPH_DISABLED=1/);
});

test("the /pony overview is offered one entry: the runtime's state with why automatic work is off, and status and settings by this extension's command", async (t) => {
  const f = await fixture(t);
  const [entry, ...others] = collectPonyEntries<ExtensionContext>(f.events);
  assert.deepEqual(others, []);
  assert.ok(entry);
  const { id, title, glyph, order, actions } = entry;
  assert.deepEqual({ id, title, glyph, order, actions }, { id: "codegraph", title: "Code index", glyph: "🕸️", order: PONY_ORDER.codegraph,
    actions: [{ key: PONY_ENTER, label: "status", command: "cg" }, { key: "s", label: "settings", command: "cg settings" }] });
  for (const action of actions) assert.ok(f.commands.includes(action.command.split(" ")[0]!), `${action.command} is a registered command`);
  const summary = () => entry.summary(f.ctx);
  assert.throws(summary, { message: "No active Codegraph session" }, "before its session starts there is nothing to report");

  f.emit("session_start", { reason: "startup" });
  assert.deepEqual(summary(), { state: { text: "indexing", state: "running" }, facts: [[]] }, "the projects are being checked");
  await f.inventory();
  assert.deepEqual(summary(), { state: { text: "idle · no projects", state: "settled" },
    facts: [[{ label: "Projects", value: [{ text: "none listed" }, { text: "/cg discover PATH finds them" }] }]] }, "the scratch directory is no checkout");

  const off = { text: "off", state: "settled" };
  await f.cg("off");
  assert.deepEqual(summary(), { state: { text: "off · session", state: "settled" }, facts: [[{ label: "Automatic", value: [off, { text: "session setting" }] }]] });
  await f.cg("inherit");
  await f.cg("global off");
  assert.deepEqual(summary(), { state: { text: "off · global", state: "settled" }, facts: [[{ label: "Automatic", value: [off, { text: "global setting" }] }]] });
  await f.cg("global inherit");
  await f.inventory();
  assert.deepEqual(summary().state, { text: "idle · no projects", state: "settled" }, "switched on again");

  // Settings that cannot be read switch automatic work off and are a fault the user has to clear.
  await writeFile(f.project, '{"enabled": bad}\n');
  await f.inventory();
  const unreadable = summary();
  assert.deepEqual(unreadable.state, { text: "off · settings unreadable", state: "attention" });
  assert.deepEqual(unreadable.facts.map((group) => group.map((fact) => fact.label)), [["Automatic"]]);
  assert.deepEqual(unreadable.facts[0]![0]!.value.slice(0, 2), [off, { text: "settings unreadable", state: "attention" }]);
  assert.match(unreadable.facts[0]![0]!.value[2]!.text, /^Invalid project toggle preferences in /);

  await f.emit("session_shutdown", { reason: "quit" });
  assert.throws(summary, { message: "No active Codegraph session" });
});

test("the /pony overview names the launch veto as the reason automatic work is off", async (t) => {
  const f = await fixture(t, true);
  f.emit("session_start", { reason: "startup" });
  await f.cg("on");
  const [entry] = collectPonyEntries<ExtensionContext>(f.events);
  assert.deepEqual(entry!.summary(f.ctx), { state: { text: "off · this launch", state: "settled" },
    facts: [[{ label: "Automatic", value: [{ text: "off", state: "settled" }, { text: "this launch (SMIND_CODEGRAPH_DISABLED=1)" }] }]] });
});
