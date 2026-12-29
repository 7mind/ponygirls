/**
 * Extension wiring against a minimal stand-in for pi's ExtensionAPI: the
 * binding never falls back silently, and waits honour the tool abort signal.
 */
import assert from "node:assert/strict";
import test from "node:test";
import { EventEmitter } from "node:events";
import { spawnSync } from "node:child_process";
import { Type, type TSchema } from "typebox";
import { childToolSpec, MAX_TOOL_SET_DESCRIPTION_CHARS } from "../src/tools.ts";
import { promptCacheWindowMs } from "../src/cache-window.ts";
import { HISTORY_CHANNEL, type HistoryFeed } from "../src/history.ts";
import { RUNS_CHANNEL, type RunFeed } from "../src/runs.ts";
import { existsSync, mkdtempSync, mkdirSync, renameSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, relative } from "node:path";
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { BORDER_ORDER, collectPonyEntries } from "@ponygirls/pi-ui";
import { CAPACITY_SESSION_SETTING } from "../src/capacity-settings.ts";
import { Supervisor, type WorkerPort } from "../src/supervisor.ts";
import { isUuid, profileIds } from "../../model-ids.ts";
import { parseNotices } from "../src/render.ts";
import { GateController } from "../src/gate.ts";
import { DEFAULT_LIMITS, type CapacitySnapshot } from "../src/scheduler.ts";
import { WorkerHandle } from "../src/worker-launch.ts";
import { validateInitializePayload } from "../src/protocol.ts";
import { nativeToolDefinition } from "../src/worker.ts";
import { mkSup } from "./ctl-worker.ts";

type Submission = { message: unknown; options: Parameters<ExtensionAPI["enqueueMessage"]>[1] };
type ToolExecute = (id: string, params: unknown, signal: AbortSignal | undefined, onUpdate: undefined, ctx: unknown) => Promise<{ content: Array<{ text: string }>; isError?: boolean }>;

type Handler = (event: unknown, ctx: unknown) => Promise<void>;

type Schema = { description?: string; properties?: Record<string, Schema>; items?: Schema; anyOf?: Schema[] };

async function loadExtension(agentDir: string): Promise<{ tools: Map<string, ToolExecute>; schemas: Map<string, Schema>; descriptions: Map<string, string>; commands: Map<string, string>; handlers: Map<string, Handler>; sent: Submission[]; ctx: unknown; events: EventEmitter; active: string[] }> {
  process.env["PI_CODING_AGENT_DIR"] = agentDir;
  process.env["PI_SUBAGENTS_SDK_ROOT"] = process.env["PI_SUBAGENTS_SDK_ROOT"] ?? "/nonexistent-sdk";
  const tools = new Map<string, ToolExecute>();
  const schemas = new Map<string, Schema>();
  const descriptions = new Map<string, string>();
  const commands = new Map<string, string>();
  const handlers = new Map<string, Handler>();
  const sent: Submission[] = [];
  const active: string[] = [];
  const events = new EventEmitter();
  const pi = {
    events: {
      on: (channel: string, handler: (value: unknown) => void) => { events.on(channel, handler); return () => { events.off(channel, handler); }; },
      emit: (channel: string, value: unknown) => { events.emit(channel, value); },
    },
    registerTool: (t: { name: string; execute: ToolExecute; parameters: Schema; description: string; defaultActive?: boolean }) => {
      tools.set(t.name, t.execute);
      schemas.set(t.name, t.parameters);
      descriptions.set(t.name, t.description);
      // As pi does: registering a tool declares it to the model unless it says otherwise.
      if (t.defaultActive !== false) active.push(t.name);
    },
    getActiveTools: () => [...active],
    setActiveTools: (names: string[]) => { active.splice(0, active.length, ...names); },
    registerCommand: (name: string, command: { description: string }) => { commands.set(name, command.description); },
    registerMessageRenderer: () => {},
    on: (event: string, h: Handler) => handlers.set(event, h),
    sendMessage: () => { throw new Error("legacy ingress must not be used"); },
    enqueueMessage: (message: unknown, options: Parameters<ExtensionAPI["enqueueMessage"]>[1]) => sent.push({ message, options }),
    getThinkingLevel: () => "low",
  };
  const mod = (await import("../index.ts")) as { default: (api: unknown) => void };
  mod.default(pi);
  const ctx = {
    sessionManager: { getSessionId: () => "sess-1", getEntries: () => [] },
    cwd: agentDir,
    model: { provider: "test", id: "model" },
    modelRegistry: {
      getAvailable: () => [],
      getRegisteredProviderConfig: () => undefined,
      getRegisteredNativeProvider: () => undefined,
    },
    ui: { notify: () => {}, setWidget: () => {}, theme: { fg: (_color: string, text: string) => text, bg: (_color: string, text: string) => text, bold: (text: string) => text } },
    isProjectTrusted: () => true,
  };
  return { tools, schemas, descriptions, commands, handlers, sent, ctx, events, active };
}

test("the extension registers the /agents command alone, with a description of at most 60 characters", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-command-"));
  try {
    const { commands } = await loadExtension(agentDir);
    assert.deepEqual([...commands.keys()], ["agents"]);
    assert.ok(commands.get("agents")!.length <= 60);
  } finally { rmSync(agentDir, { recursive: true, force: true }); }
});

test("root model exemption follows model selection without another governing tool call", async (t) => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-root-model-"));
  const supervisors: Supervisor[] = [];
  const list = Supervisor.prototype.listWithCapacity;
  t.mock.method(Supervisor.prototype, "listWithCapacity", function (this: Supervisor, ...args: Parameters<Supervisor["listWithCapacity"]>) {
    supervisors.push(this);
    return list.apply(this, args);
  });
  const { tools, handlers, ctx } = await loadExtension(agentDir);
  const context = ctx as { model: { provider: string; id: string }; modelRegistry: { getAvailable: () => { provider: string; id: string }[] } };
  const older = { provider: "openai-codex", id: "gpt-6.1-sol" };
  const latest = { ...older, id: "gpt-6.2-sol" };
  context.model = older;
  context.modelRegistry.getAvailable = () => [older, latest];
  try {
    await handlers.get("session_start")!({}, ctx);
    await tools.get("list_agents")!("bind-root-model", {}, undefined, undefined, ctx);
    assert.equal(supervisors.length, 1);
    const supervisor = supervisors[0]!;
    assert.doesNotThrow(() => supervisor.assertLatestModel(older));
    context.model = latest;
    const select = handlers.get("model_select");
    if (select) await select({ model: latest, previousModel: older, source: "set" }, ctx);
    assert.throws(() => supervisor.assertLatestModel(older), /POLICY_DENIED.*older generation/);
    context.model = older;
    await handlers.get("session_start")!({ reason: "reload" }, ctx);
    assert.doesNotThrow(() => supervisor.assertLatestModel(older));
  } finally {
    await handlers.get("session_shutdown")!({ reason: "quit" }, ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

type BadgeWidget = { render(width: number): string[]; renderCompact(width: number): string; handleMouse(event: { type: string; button: string }): { handled: boolean } | undefined };
type WidgetCall = { key: string; factory: ((tui: unknown, theme: unknown) => BadgeWidget) | undefined; options: unknown };

test("the border badge shows for at least one agent, is styled by the theme at each render, and opens /agents on a click", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-badge-"));
  const { tools, handlers, ctx } = await loadExtension(agentDir);
  const published: WidgetCall[] = [];
  const notices: string[] = [];
  // One theme object whose colours change, as pi's does on a theme switch.
  let palette = "dark";
  const theme = { fg: (color: string, text: string) => `<${palette}:${color}>${text}</>`, bg: (color: string, text: string) => `<bg:${color}>${text}</>`, bold: (text: string) => `<bold>${text}</>` };
  const ui = (ctx as { ui: { setWidget: (...call: [string, WidgetCall["factory"], unknown]) => void; notify: (text: string) => void; theme: typeof theme } }).ui;
  ui.setWidget = (key, factory, options) => { published.push({ key, factory, options }); };
  ui.notify = (text) => { notices.push(text); };
  ui.theme = theme;
  const until = async (done: () => boolean): Promise<void> => {
    const deadline = Date.now() + 10_000;
    while (!done() && Date.now() < deadline) await new Promise((resolve) => setTimeout(resolve, 10));
  };
  const unstyled = (text: string | undefined): string | undefined => text?.replace(/<[^>]*>/g, "");
  try {
    await handlers.get("session_start")!({}, ctx);
    await until(() => published.length > 0);
    assert.deepEqual([...published], [{ key: "agents", factory: undefined, options: undefined }], "no agents, no badge");
    // The fixture model is unavailable: the child ends failed, so the tree is one settled agent.
    await tools.get("spawn_agent")!("badge-child", { task_name: "badge-child", message: "unused", profile: "reader", isolation: "none" }, undefined, undefined, ctx);
    await until(() => unstyled(published.at(-1)!.factory?.({}, theme).render(80)[0]) === " 👥 1 ");
    const last = published.at(-1)!;
    assert.equal(last.key, "agents");
    assert.deepEqual(last.options, { placement: "borderBottomLeft", order: BORDER_ORDER.agents });
    // Mounted after a theme switch: nothing styled when the badge was published may remain.
    palette = "dim";
    const badge = last.factory!({}, theme);
    assert.deepEqual(badge.render(80), [" 👥 <dim:muted>1</> "], "no background chip; the count in the settled colour");
    assert.equal(badge.renderCompact(80), "👥<dim:muted>1</>");
    palette = "light";
    assert.deepEqual(badge.render(80), [" 👥 <light:muted>1</> "], "a theme switch restyles the mounted badge");
    assert.equal(badge.renderCompact(80), "👥<light:muted>1</>");
    assert.equal(badge.handleMouse({ type: "click", button: "right" }), undefined);
    assert.deepEqual(badge.handleMouse({ type: "click", button: "left" }), { handled: true });
    // This stand-in has no TUI, so /agents reports the tree instead of opening the pane.
    await until(() => notices.some((text) => text.startsWith("agents 1\n")));
    assert.ok(notices.some((text) => text.startsWith("agents 1\n")), `a left click opens /agents: ${JSON.stringify(notices)}`);
  } finally {
    await handlers.get("session_shutdown")!({}, ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
  assert.equal(published.at(-1)!.factory, undefined, "shutdown clears the badge");
});

test("the /pony overview is offered one entry: the session's agents as the badge classifies them, and the pane by this extension's command", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-pony-"));
  const { tools, commands, handlers, ctx, events } = await loadExtension(agentDir);
  const entries = collectPonyEntries<unknown>(events);
  try {
    assert.equal(entries.length, 1, "the tree and settings share one overview entry");
    const entry = entries[0]!;
    for (const action of entry.actions) assert.ok(commands.has(action.command.split(" ")[0]!), `${action.command} is a registered command`);

    // A session that is not bound cannot report, and reading its summary makes neither a store nor a supervisor.
    assert.throws(() => entry.summary(ctx), { message: "Subagents are unavailable for this session" });
    assert.equal(existsSync(join(agentDir, "subagents")), false);

    const capacityInOverview = async (): Promise<CapacitySnapshot> => {
      const report = await tools.get("list_agents")!("capacity-for-pony", {}, undefined, undefined, ctx);
      assert.equal(report.isError, undefined);
      const { capacity } = JSON.parse(report.content[0]!.text) as { capacity: CapacitySnapshot };
      const shown = entry.summary(ctx).facts.flat().find(fact => fact.label === "Capacity");
      assert.deepEqual(shown?.value.map(segment => segment.text.match(/^\d+\/\d+/)?.[0]), [
        `${capacity.runnable}/${capacity.limits.maxRunnable}`,
        `${capacity.resident}/${capacity.limits.maxResidentWorkers}`,
        `${capacity.open}/${capacity.limits.maxOpenAgents}`,
      ]);
      return capacity;
    };
    await handlers.get("session_start")!({}, ctx);
    assert.equal((await capacityInOverview()).open, 0);

    // The fixture model is unavailable: the child ends failed.
    await tools.get("spawn_agent")!("pony-child", { task_name: "pony-child", message: "unused", profile: "reader", isolation: "none" }, undefined, undefined, ctx);
    const deadline = Date.now() + 10_000;
    while (entry.summary(ctx).state.text !== "1 settled" && Date.now() < deadline) await new Promise((resolve) => setTimeout(resolve, 10));
    assert.equal(entry.summary(ctx).state.state, "settled");
    assert.equal((await capacityInOverview()).open, 1);
  } finally {
    await handlers.get("session_shutdown")!({}, ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
  assert.throws(() => entries[0]!.summary(ctx), { message: "Subagents are unavailable for this session" }, "a session that was shut down is not bound");
});

test("the /pony overview's entry reports a store that can no longer be written", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-pony-store-"));
  const { tools, handlers, ctx, events } = await loadExtension(agentDir);
  const journal = join(agentDir, "subagents", "sess-1", "journal.log");
  try {
    await handlers.get("session_start")!({}, ctx);
    renameSync(journal, `${journal}.kept`);
    symlinkSync("/dev/full", journal);
    const refused = await tools.get("spawn_agent")!("pony-refused", { task_name: "pony-refused", message: "unused", profile: "reader", isolation: "none" }, undefined, undefined, ctx);
    assert.match(refused.content[0]!.text, /STORE_FAILED.*ENOSPC/);
    assert.deepEqual(collectPonyEntries<unknown>(events)[0]!.summary(ctx), { state: { text: "storage failed", state: "error" }, facts: [[
      { label: "Error", value: [{ text: "journal unavailable after a failed durability barrier: ENOSPC: no space left on…", state: "error" }] },
    ]] });
  } finally {
    await handlers.get("session_shutdown")!({}, ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("the open-agent cap written in the spawn_agent and close_agent descriptions is the scheduler's default", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-capacity-tools-"));
  try {
    const { descriptions } = await loadExtension(agentDir);
    // Regression: close_agent named a default cap of its own (32) after the scheduler's default had moved to 48.
    assert.match(descriptions.get("close_agent")!, new RegExp(`\\(default cap ${DEFAULT_LIMITS.maxOpenAgents}\\)`));
    const cap = new RegExp(`default ${DEFAULT_LIMITS.maxOpenAgents}-agent cap`);
    assert.match(descriptions.get("spawn_agent")!, cap);
    assert.match(childToolSpec<TSchema>(Type, "spawn_agent", "worktree").description, cap);
  } finally { rmSync(agentDir, { recursive: true, force: true }); }
});

test("policy loading defaults to latest generations only and requires a boolean to opt out", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-model-policy-"));
  const priorDir = process.env["PI_CODING_AGENT_DIR"];
  process.env["PI_CODING_AGENT_DIR"] = agentDir;
  try {
    const { loadPolicy } = await import("../index.ts");
    const path = join(agentDir, "subagents-policy.json");
    assert.equal(loadPolicy().policy.latestModelsOnly, true);
    writeFileSync(path, JSON.stringify({ allowedModels: null }));
    assert.equal(loadPolicy().policy.latestModelsOnly, true);
    writeFileSync(path, JSON.stringify({ latestModelsOnly: false }));
    assert.equal(loadPolicy().policy.latestModelsOnly, false);
    writeFileSync(path, JSON.stringify({ latestModelsOnly: "false" }));
    assert.throws(() => loadPolicy(), /POLICY_DENIED.*latestModelsOnly must be a boolean/);
  } finally {
    if (priorDir === undefined) delete process.env["PI_CODING_AGENT_DIR"];
    else process.env["PI_CODING_AGENT_DIR"] = priorDir;
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("list_agents reports the scheduler limits configured in the policy file", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-limits-"));
  try {
    writeFileSync(join(agentDir, "subagents-policy.json"), JSON.stringify({ maxRunnable: 6, maxResidentWorkers: 12, maxOpenAgents: 40 }));
    const { tools, ctx } = await loadExtension(agentDir);
    const res = await tools.get("list_agents")!("limits", {}, undefined, undefined, ctx);
    assert.equal(res.isError, undefined, res.content[0]!.text);
    const report = JSON.parse(res.content[0]!.text) as { agents: unknown[]; capacity: { runnable: number; limits: Record<string, number> } };
    assert.deepEqual(report.agents, []);
    assert.equal(report.capacity.runnable, 0);
    assert.deepEqual(report.capacity.limits, { maxRunnable: 6, maxResidentWorkers: 12, maxOpenAgents: 40 });
  } finally { rmSync(agentDir, { recursive: true, force: true }); }
});

test("an SDK without retained ingress is rejected before delegation or legacy fallback", async () => {
  const mod = await import("../index.ts");
  const unsupported = { sendMessage() { throw new Error("legacy ingress must not be used"); } } as unknown as ExtensionAPI;
  assert.throws(() => mod.default(unsupported), /UNSUPPORTED_SDK.*retained-ingress/);
});

test("a corrupt root store is reported, never replaced by an empty in-memory store", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-ext-"));
  try {
    const root = join(agentDir, "subagents", "sess-1");
    mkdirSync(root, { recursive: true });
    writeFileSync(join(root, "MANIFEST.json"), "{garbage");
    const { tools, ctx } = await loadExtension(agentDir);
    const res = await tools.get("list_agents")!("t1", {}, undefined, undefined, ctx);
    assert.equal(res.isError, true);
    assert.match(res.content[0]!.text, /RECOVERY_CORRUPT/);
  } finally {
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("wait_agent returns promptly when its tool call is aborted", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-ext-"));
  try {
    const { tools, ctx } = await loadExtension(agentDir);
    const controller = new AbortController();
    const started = Date.now();
    const pending = tools.get("wait_agent")!("t2", { condition: "activity", cursor: 1_000_000, timeout_ms: 60_000 }, controller.signal, undefined, ctx);
    setTimeout(() => controller.abort(), 100);
    const res = await pending;
    assert.ok(Date.now() - started < 5_000, "the wait outlived its abort");
    assert.match(res.content[0]!.text, /"reason":"input"/);
  } finally {
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("wait_agent uses the governing request's short retention even in a process with a long default", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-cache-window-"));
  const before = process.env["PI_CACHE_RETENTION"];
  process.env["PI_CACHE_RETENTION"] = "long";
  const { tools, handlers, ctx } = await loadExtension(agentDir);
  try {
    await handlers.get("session_start")!({}, ctx);
    // The governing model's request started long enough ago to leave this much of its cache window.
    const leftMs = 400;
    const askedMs = 5_000;
    // As pi does: an event reaches the handler the extension registered for it, if it registered one.
    await handlers.get("prompt_cache_request")?.({ startedAt: Date.now() - (promptCacheWindowMs("short") - leftMs), cacheRetention: "short" }, ctx);
    const started = Date.now();
    const res = await tools.get("wait_agent")!("t-cache", { condition: "activity", cursor: 1_000_000, timeout_ms: askedMs }, undefined, undefined, ctx);
    const waited = Date.now() - started;
    assert.match(res.content[0]!.text, /"reason":"timeout"/);
    assert.ok(waited < askedMs - 1_000, `the wait outlasted the cache window: it took ${waited} ms with ${leftMs} ms of the window left`);
    assert.ok(waited >= leftMs - 20, `the wait ended after ${waited} ms, before the ${leftMs} ms left of the window`);
  } finally {
    if (before === undefined) delete process.env["PI_CACHE_RETENTION"];
    else process.env["PI_CACHE_RETENTION"] = before;
    await handlers.get("session_shutdown")!({ reason: "quit" }, ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("wait_agent lasts as asked when the governing session's cache entries live an hour", async (t) => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-cache-window-long-"));
  const before = process.env["PI_CACHE_RETENTION"];
  process.env["PI_CACHE_RETENTION"] = "long";
  t.after(() => {
    if (before === undefined) delete process.env["PI_CACHE_RETENTION"];
    else process.env["PI_CACHE_RETENTION"] = before;
    rmSync(agentDir, { recursive: true, force: true });
  });
  const { tools, handlers, ctx } = await loadExtension(agentDir);
  await handlers.get("session_start")!({}, ctx);
  t.after(() => handlers.get("session_shutdown")!({ reason: "quit" }, ctx));
  const askedMs = 600;
  // The same start as leaves 100 ms of the short window: with long retention most of an hour is left.
  await handlers.get("prompt_cache_request")?.({ startedAt: Date.now() - (promptCacheWindowMs(undefined) - 100), cacheRetention: undefined }, ctx);
  const started = Date.now();
  const res = await tools.get("wait_agent")!("t-cache-long", { condition: "activity", cursor: 1_000_000, timeout_ms: askedMs }, undefined, undefined, ctx);
  assert.match(res.content[0]!.text, /"reason":"timeout"/);
  assert.ok(Date.now() - started >= askedMs - 20, `the wait ended after ${Date.now() - started} ms, before the ${askedMs} ms asked`);
});

test("a reload handoff that is never reattached retires its supervisor lease", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-reload-timeout-"));
  let replacement: Awaited<ReturnType<typeof loadExtension>> | null = null;
  try {
    const first = await loadExtension(agentDir);
    await first.handlers.get("session_start")!({}, first.ctx);
    await first.handlers.get("session_shutdown")!({ reason: "reload" }, first.ctx);
    const { RELOAD_HANDOFF_TIMEOUT_MS } = await import("../index.ts");
    t.mock.timers.tick(RELOAD_HANDOFF_TIMEOUT_MS);
    replacement = await loadExtension(agentDir);
    await replacement.handlers.get("session_start")!({}, replacement.ctx);
    const result = await replacement.tools.get("list_agents")!("after-timeout", {}, undefined, undefined, replacement.ctx);
    assert.equal(result.isError, undefined, result.content[0]!.text);
  } finally {
    if (replacement) await replacement.handlers.get("session_shutdown")!({ reason: "quit" }, replacement.ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("spawn schema stays bounded and stable across equivalent catalogs, including long names and defaults", async t => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-tool-catalog-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const describe = async (names: string[], defaultToolSets: string[]) => {
    const toolSets = Object.fromEntries(names.map(name => [name, ["*"]]));
    writeFileSync(join(dir, "subagents-policy.json"), JSON.stringify({ toolSets, defaultToolSets, nesting: true, maxDepth: 2 }));
    const ext = await loadExtension(dir);
    const selection = ext.schemas.get("spawn_agent")!.properties!["tools"]!;
    assert.ok(selection.description!.length <= MAX_TOOL_SET_DESCRIPTION_CHARS);
    return selection;
  };
  const names = ["a".repeat(5000), ...Array.from({ length: 500 }, (_, i) => `tool-${i}`)];
  const initial = await describe(names, names);
  names.reverse();
  assert.deepEqual(await describe(names, names), initial);
  const baseline = await describe(["docs", "issues"], ["docs"]);
  assert.notEqual((await describe(["docs", "issues"], ["issues"])).description, baseline.description);
  const renamed = await describe(["docs", "commits"], ["docs"]);
  assert.notEqual(renamed.description, baseline.description);

  const { loadPolicy } = await import("../index.ts");
  const { sup, byAgent } = mkSup({ policy: p => Object.assign(p, loadPolicy().policy) });
  t.after(() => sup.shutdown());
  const child = await sup.spawn("governor", { taskName: "parent", message: "work", profile: "reader" }, "parent");
  const init = validateInitializePayload(byAgent(child.agentId)[0]!.init);
  assert.ok(init.ok && init.value.tools.includes("spawn_agent"));
  const nested = nativeToolDefinition<TSchema>(Type, init.value, "spawn_agent").parameters as Schema;
  assert.deepEqual(nested.properties!["tools"], renamed);
});

test("incoming policy fingerprint replaces a supervisor retained under an earlier tool contract", async t => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-tools-reload-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const first = await loadExtension(dir);
  await first.handlers.get("session_start")!({}, first.ctx);
  await first.handlers.get("session_shutdown")!({ reason: "reload" }, first.ctx);
  // The outgoing version did not see the change when it chose to retain this tree.
  writeFileSync(join(dir, "subagents-policy.json"), JSON.stringify({ toolSets: { incoming: ["*"] } }));
  const second = await loadExtension(dir);
  t.after(() => second.handlers.get("session_shutdown")!({ reason: "quit" }, second.ctx));
  await second.handlers.get("session_start")!({ reason: "reload" }, second.ctx);
  const result = await second.tools.get("spawn_agent")!("unknown", { task_name: "test", profile: "reader", message: "work", tools: ["missing"] }, undefined, undefined, second.ctx);
  assert.equal(result.isError, true);
  assert.match(result.content[0]!.text, /INVALID.*incoming/);
});

test("a policy-changing reload replaces the supervisor and applies new limits", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-policy-reload-"));
  let second: Awaited<ReturnType<typeof loadExtension>> | null = null;
  try {
    const first = await loadExtension(agentDir);
    await first.handlers.get("session_start")!({}, first.ctx);
    const before = await first.tools.get("list_agents")!("before-policy-reload", {}, undefined, undefined, first.ctx);
    assert.deepEqual((JSON.parse(before.content[0]!.text) as { capacity: { limits: Record<string, number> } }).capacity.limits,
      { maxRunnable: 16, maxResidentWorkers: 24, maxOpenAgents: 48 });
    writeFileSync(join(agentDir, "subagents-policy.json"), JSON.stringify({ maxRunnable: 6, maxResidentWorkers: 12, maxOpenAgents: 40 }));
    await first.handlers.get("session_shutdown")!({ reason: "reload" }, first.ctx);

    second = await loadExtension(agentDir);
    await second.handlers.get("session_start")!({}, second.ctx);
    const after = await second.tools.get("list_agents")!("after-policy-reload", {}, undefined, undefined, second.ctx);
    assert.deepEqual((JSON.parse(after.content[0]!.text) as { capacity: { limits: Record<string, number> } }).capacity.limits,
      { maxRunnable: 6, maxResidentWorkers: 12, maxOpenAgents: 40 });
  } finally {
    if (second) await second.handlers.get("session_shutdown")!({ reason: "quit" }, second.ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("a same-policy reload keeps the retained limits when another session's save conflicts", async (t) => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-capacity-reload-"));
  t.after(() => rmSync(agentDir, { recursive: true, force: true }));
  const policy = { maxRunnable: 3, maxResidentWorkers: 8, maxOpenAgents: 12 };
  writeFileSync(join(agentDir, "subagents-policy.json"), JSON.stringify(policy));
  const warnings: string[] = [];
  const context = (extension: Awaited<ReturnType<typeof loadExtension>>) => {
    const ctx = extension.ctx as { ui: object };
    return {
      ...ctx,
      sessionManager: { getSessionId: () => "sess-1", getEntries: () => [{
        type: "custom", customType: CAPACITY_SESSION_SETTING, data: { version: 1, sessionId: "sess-1", limits: { maxRunnable: 7 } },
      }] },
      ui: { ...ctx.ui, notify: (text: string, level: string) => { if (level === "warning") warnings.push(text); } },
    };
  };
  const first = await loadExtension(agentDir);
  const oldCtx = context(first);
  await first.handlers.get("session_start")!({}, oldCtx);
  const before = await first.tools.get("list_agents")!("before-conflict", {}, undefined, undefined, oldCtx);
  assert.equal(before.isError, undefined);
  const limits = (result: typeof before): CapacitySnapshot["limits"] => (JSON.parse(result.content[0]!.text) as { capacity: CapacitySnapshot }).capacity.limits;
  assert.equal(limits(before).maxRunnable, 7);
  // Valid for a different session without the local runnable override.
  writeFileSync(join(agentDir, "subagents-limits.json"), JSON.stringify({ version: 1, limits: { maxResidentWorkers: 5 } }));
  await first.handlers.get("session_shutdown")!({ reason: "reload" }, oldCtx);
  const second = await loadExtension(agentDir);
  const newCtx = context(second);
  t.after(() => second.handlers.get("session_shutdown")!({ reason: "quit" }, newCtx));
  await second.handlers.get("session_start")!({ reason: "reload" }, newCtx);
  const after = await second.tools.get("list_agents")!("after-conflict", {}, undefined, undefined, newCtx);
  assert.equal(after.isError, undefined, after.content[0]!.text);
  assert.deepEqual(limits(after), limits(before));
  assert.ok(warnings.some(text => text.includes("maxResidentWorkers")), "invalid new preferences are reported");
});

test("history bridge is current-root scoped and old capabilities stay revoked after same-policy reload", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-history-bridge-"));
  const first = await loadExtension(agentDir); let second: Awaited<ReturnType<typeof loadExtension>> | null = null;
  const feeds: HistoryFeed[] = [];
  const request = (extension: typeof first, rootSessionId: string) => extension.events.emit(HISTORY_CHANNEL, { rootSessionId, respond: (feed: HistoryFeed) => feeds.push(feed) });
  try {
    request(first, "sess-1"); assert.equal(feeds.length, 0);
    await first.handlers.get("session_start")!({}, first.ctx);
    request(first, "foreign"); assert.equal(feeds.length, 0);
    request(first, "sess-1"); assert.equal(feeds.length, 1); assert.deepEqual(feeds[0]!.sources(), []);
    await first.handlers.get("session_shutdown")!({ reason: "reload" }, first.ctx);
    assert.throws(() => feeds[0]!.sources(), /revoked/);
    second = await loadExtension(agentDir); await second.handlers.get("session_start")!({}, second.ctx);
    request(first, "sess-1"); assert.equal(feeds.length, 1, "detached bridge cannot grant another capability");
    request(second, "sess-1"); assert.equal(feeds.length, 2); assert.deepEqual(feeds[1]!.sources(), []);
    assert.throws(() => feeds[0]!.subscribe(() => {}), /revoked/);
    await assert.rejects(feeds[0]!.read("unused", 0, 1), /revoked/);
  } finally {
    if (second) await second.handlers.get("session_shutdown")!({ reason: "quit" }, second.ctx);
    else await first.handlers.get("session_shutdown")!({ reason: "quit" }, first.ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("run discovery works before or after attachment and capabilities expire on reload", async t => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-run-feed-"));
  let extension = await loadExtension(dir);
  t.after(async () => {
    await extension.handlers.get("session_shutdown")!({ reason: "quit" }, extension.ctx);
    rmSync(dir, { recursive: true, force: true });
  });
  const feeds: RunFeed[] = [];
  const request = (rootSessionId: string) => extension.events.emit(RUNS_CHANNEL, { rootSessionId, respond: (feed: RunFeed) => feeds.push(feed) });
  extension.events.on(`${RUNS_CHANNEL}:ready`, ({ rootSessionId }) => request(rootSessionId));
  request("sess-1");
  assert.equal(feeds.length, 0);
  await extension.handlers.get("session_start")!({}, extension.ctx);
  request("foreign");
  assert.equal(feeds.length, 1);
  const first = feeds[0]!;
  const cursor = first.watermark();
  await extension.tools.get("spawn_agent")!("call-1", { task_name: "probe", message: "private brief", profile: "reader", isolation: "none" }, undefined, undefined, extension.ctx);
  const assignment = first.read(cursor, 256).events.find(e => e.kind === "agent.spawned");
  assert.ok(assignment?.kind === "agent.spawned");
  assert.deepEqual(assignment.origin, { requestId: "tool:call-1", from: "governor", fromTaskRunId: null });
  assert.equal(assignment.rootSessionId, "sess-1");
  await extension.handlers.get("session_shutdown")!({ reason: "reload" }, extension.ctx);
  request("sess-1");
  assert.equal(feeds.length, 1);
  extension = await loadExtension(dir);
  await extension.handlers.get("session_start")!({ reason: "reload" }, extension.ctx);
  request("sess-1");
  assert.deepEqual(feeds[1]!.read(cursor, 256).events.find(e => e.kind === "agent.spawned"), assignment);
  assert.throws(() => first.read(cursor, 1), /revoked/);
  assert.throws(() => first.subscribe(() => {}), /revoked/);
  assert.throws(() => first.writing(), /revoked/);
  assert.throws(() => first.watermark(), /revoked/);
});

test("direct SDK disposal revokes the run feed cleanly without logging observer errors or throwing on discovery", async t => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-run-dispose-"));
  const extension = await loadExtension(dir);
  const sessionManager = (extension.ctx as { sessionManager: { getSessionId: () => string } }).sessionManager;
  t.after(async () => {
    sessionManager.getSessionId = () => "sess-1";
    await extension.handlers.get("session_shutdown")!({ reason: "quit" }, extension.ctx);
    rmSync(dir, { recursive: true, force: true });
  });
  await extension.handlers.get("session_start")!({}, extension.ctx);
  const feeds: RunFeed[] = [];
  const request = () => extension.events.emit(RUNS_CHANNEL, { rootSessionId: "sess-1", respond: (feed: RunFeed) => feeds.push(feed) });
  request();
  assert.equal(feeds.length, 1);
  const feed = feeds[0]!;
  let wakes = 0;
  feed.subscribe(() => { wakes++; });
  const logged = t.mock.method(console, "error", () => {});
  // Queue a commit notification, then simulate direct SDK disposal invalidating ctx before the microtask drains.
  await extension.tools.get("spawn_agent")!("call-dispose", { task_name: "probe", message: "brief", profile: "reader", isolation: "none" }, undefined, undefined, extension.ctx);
  wakes = 0;
  const runtime = (globalThis as Record<symbol, unknown>)[Symbol.for("ponygirls.subagents.process-runtime.v1")] as {
    bindings: Map<string, { supervisor: { runStore: { append(kind: string, body: Record<string, unknown>): void } } }>;
  };
  runtime.bindings.get(join(dir, "subagents", "sess-1"))!.supervisor.runStore.append("tool.outcome", { operationId: "disposed" });
  sessionManager.getSessionId = () => { throw new Error("This extension ctx is stale after session replacement or reload."); };
  assert.doesNotThrow(request);
  assert.equal(feeds.length, 1);
  assert.throws(() => feed.watermark(), /STALE_GENERATION.*revoked/);
  assert.throws(() => feed.writing(), /STALE_GENERATION.*revoked/);
  assert.throws(() => feed.read(0, 1), /STALE_GENERATION.*revoked/);
  assert.throws(() => feed.subscribe(() => {}), /STALE_GENERATION.*revoked/);
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(wakes, 0);
  assert.equal(logged.mock.callCount(), 0);
});

test("an incompatible retained pre-bridge binding fails clearly without cancelling its retirement timer", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-history-upgrade-"));
  const first = await loadExtension(agentDir);
  await first.handlers.get("session_start")!({}, first.ctx);
  await first.handlers.get("session_shutdown")!({ reason: "reload" }, first.ctx);
  const runtime = (globalThis as Record<symbol, unknown>)[Symbol.for("ponygirls.subagents.process-runtime.v1")] as {
    bindings: Map<string, { historyAbort?: AbortController; handoffTimer: unknown }>;
  };
  const binding = runtime.bindings.get(join(agentDir, "subagents", "sess-1"))!;
  const abort = binding.historyAbort; const timer = binding.handoffTimer; delete binding.historyAbort;
  const second = await loadExtension(agentDir);
  try {
    const result = await second.tools.get("list_agents")!("upgrade", {}, undefined, undefined, second.ctx);
    assert.equal(result.isError, true); assert.match(result.content[0]!.text, /UPGRADE_RESTART_REQUIRED/);
    assert.equal(binding.handoffTimer, timer, "old runtime must retain its own retirement path");
  } finally {
    binding.historyAbort = abort;
    await second.handlers.get("session_start")!({}, second.ctx);
    await second.handlers.get("session_shutdown")!({ reason: "quit" }, second.ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("governing controls, worker questions, notices and resumed sessions agree on typed references", async t => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-tool-refs-"));
  writeFileSync(join(dir, "subagents-policy.json"), JSON.stringify({ allowedModels: null }));
  const calls: Parameters<WorkerPort["setToolRequestHandler"]>[0][] = [];
  const events: Parameters<WorkerPort["setEventHandler"]>[0][] = [];
  t.mock.method(WorkerHandle.prototype, "setToolRequestHandler", (handler: typeof calls[number]) => calls.push(handler));
  t.mock.method(WorkerHandle.prototype, "setEventHandler", (handler: typeof events[number]) => events.push(handler));
  t.mock.method(WorkerHandle.prototype, "launch", async () => {});
  t.mock.method(WorkerHandle.prototype, "request", async () => ({ ok: true, materialized: false }));
  let ext = await loadExtension(dir);
  const ids = profileIds(dir, "sess-1");
  let request = 0;
  const invoke = async (tool: string, args: object, failure?: RegExp) => {
    const result = await ext.tools.get(tool)!(String(++request), args, undefined, undefined, ext.ctx);
    const text = result.content[0]!.text;
    if (failure) {
      assert.equal(result.isError, true);
      assert.match(text, failure);
      return;
    }
    assert.equal(result.isError, undefined, text);
    return JSON.parse(text);
  };
  try {
    const ordinary = { task_name: "a", profile: "reader", message: "work" };
    const a = await invoke("spawn_agent", ordinary);
    const b = await invoke("spawn_agent", { ...ordinary, task_name: "b", gate: { model: { provider: "p", id: "m" }, thinkingLevel: "low", prompt: "review" } });
    const agent = ids.resolve("agent", a.agentId), run = ids.resolve("run", a.taskRunId);
    assert.ok(isUuid(agent) && isUuid(run));
    assert.match(a.agentId, /^[1-9]\d*$/);
    assert.match(a.taskRunId, /^[1-9]\d*$/);
    const gate = { action: "set_limits", max_rounds: 2 };
    await invoke("manage_gate", { ...gate, target: b.agentId }, /^NOT_FOUND:/);
    assert.equal((await invoke("manage_gate", { ...gate, target: b.taskRunId })).taskRunId, b.taskRunId);
    const foreign = profileIds(dir, "other").short("agent", agent);
    await invoke("interrupt_agent", { target: foreign }, /^NOT_FOUND:/);
    const question = await calls[0]!({ tool: "send_message", args: { target: "parent", mode: "note", request_reply: true, message: "question" }, toolCallId: "ask", usage: null }, { taskRunId: run, executionGeneration: 1 });
    assert.equal(question.isError, false);
    const { messageId } = JSON.parse(String(question.content));
    const nativeMessage = ids.resolve("message", messageId);
    assert.ok(isUuid(nativeMessage));
    const notice = JSON.stringify(ext.sent.at(-1)!.message);
    assert.ok(!notice.includes(agent) && !notice.includes(nativeMessage));
    assert.ok(notice.includes(`(${a.agentId})`));
    assert.match(notice, new RegExp(`\\b${messageId}\\b`));
    const { agents } = await invoke("list_agents", {});
    assert.equal(agents[0].id, a.agentId);
    assert.equal(agents[0].openQuestion.messageId, messageId);
    assert.equal(agents[1].gateTaskRunId, b.taskRunId);
    assert.equal(agents[2].managedGateFor, b.taskRunId);
    const targets = [{ agentId: a.agentId, taskRunId: a.taskRunId }];
    const waiting = await invoke("wait_agent", { targets, condition: "all_settled" });
    assert.equal(waiting.messages[0].messageId, messageId);
    assert.equal(waiting.messages[0].from, a.agentId);
    assert.equal(waiting.messages[0].replyTo, null);
    assert.deepEqual(waiting.joinTaskRunIds, [a.taskRunId]);
    assert.match(waiting.joinToken, /^[1-9]\d*$/);
    const answer = { mode: "note", reply_to: messageId, message: "answer" };
    // Regression: a reply naming B and A's question was delivered to A even though B was the target.
    await invoke("send_message", { ...answer, target: b.agentId }, /^NOT_FOUND:/);
    await invoke("send_message", { ...answer, target: a.agentId, reply_to: a.taskRunId }, /^NOT_FOUND:/);
    const reply = await invoke("send_message", { ...answer, target: agent });
    assert.match(reply.messageId, /^[1-9]\d*$/);
    await invoke("send_message", { ...answer, target: a.agentId, reply_to: nativeMessage }, /^NOT_FOUND:/);
    const previous = (await invoke("interrupt_agent", { target: b.agentId })).previous;
    assert.equal(previous.id, b.agentId);
    assert.equal(previous.currentTaskRunId, b.taskRunId);
    events[1]!({ kind: "settled", taskRunId: ids.resolve("run", b.taskRunId), executionGeneration: 1, detail: { status: "interrupted" } });
    events[0]!({ kind: "settled", taskRunId: run, executionGeneration: 1, detail: { status: "succeeded", lastAssistantText: agent } });
    const joined = await invoke("wait_agent", { targets, condition: "all_settled" });
    assert.equal(joined.reason, "settled");
    assert.ok(!JSON.stringify(joined.events).includes(agent));
    assert.ok(ext.sent.some(({ message }) => parseNotices((message as { content: { text: string }[] }).content[0]!.text)
      .some(n => n.kind === "ended" && n.taskRunId === a.taskRunId)));
    assert.equal((await invoke("close_agent", { target: agent })).closed, a.agentId);
    await ext.handlers.get("session_shutdown")!({ reason: "quit" }, ext.ctx);
    ext = await loadExtension(dir);
    await ext.handlers.get("session_start")!({ reason: "resume" }, ext.ctx);
    for (const [target, task_run_id] of [[agent, run], [a.agentId, a.taskRunId]]) {
      const page = await invoke("read_agent", { target, task_run_id, view: "result" });
      assert.equal(page.status.id, a.agentId);
      assert.equal(page.result.taskRunId, a.taskRunId);
      assert.equal(page.result.text, agent);
    }
  } finally {
    await ext.handlers.get("session_shutdown")!({ reason: "quit" }, ext.ctx);
    rmSync(dir, { recursive: true, force: true });
  }
});

test("governing list views return plain text with the JSON tree's agent references across reload", async t => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-list-reload-"));
  const root = join(dir, "subagents", "sess-1");
  const { FileRunStore } = await import("../src/store.ts");
  const { sup, workers } = mkSup({ dir: root, rootId: "sess-1", store: new FileRunStore(root, "sess-1") });
  const run = await sup.spawn("governor", { taskName: "unit", profile: "reader", message: "work" }, "spawn");
  workers[0]!.settle();
  await sup.serialized(() => {});
  await sup.shutdown();
  let ext = await loadExtension(dir);
  t.after(async () => {
    await ext.handlers.get("session_shutdown")!({ reason: "quit" }, ext.ctx);
    rmSync(dir, { recursive: true, force: true });
  });
  const list = async (args: object) => {
    const result = await ext.tools.get("list_agents")!("list", args, undefined, undefined, ext.ctx);
    assert.equal(result.isError, undefined, result.content[0]!.text);
    return result.content[0]!.text;
  };
  await ext.handlers.get("session_start")!({}, ext.ctx);
  for (const args of [{ cursor: 0 }, { view: "units", limit: 1 }]) {
    const reply = await ext.tools.get("list_agents")!("bounds", args, undefined, undefined, ext.ctx);
    assert.equal(reply.isError, true);
    assert.match(reply.content[0]!.text, /^INVALID:/);
  }
  const id = JSON.parse(await list({})).agents[0].id;
  assert.equal(profileIds(dir, "sess-1").resolve("agent", id), run.agentId);
  const units = await list({ view: "units" });
  const history = await list({ view: "history", limit: 1 });
  assert.equal(units.split(" ")[0], id);
  assert.equal(history.split(" ")[1], id);
  assert.equal(history.split("\n").length, 2);
  await ext.handlers.get("session_shutdown")!({ reason: "reload" }, ext.ctx);
  ext = await loadExtension(dir);
  await ext.handlers.get("session_start")!({ reason: "reload" }, ext.ctx);
  assert.equal(await list({ view: "units" }), units);
  assert.equal(await list({ view: "history", limit: 1 }), history);
});

test("notices already in the journal are not redelivered when a session is attached again", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-ext-"));
  try {
    const { FileRunStore } = await import("../src/store.ts");
    const store = new FileRunStore(join(agentDir, "subagents", "sess-1"), "sess-1");
    store.append("mailbox.accepted", { messageId: "m-old", from: "child-1", to: "governor", mode: "note", text: "delivered before the restart", requestReply: false });
    store.append("task.terminal", { agentId: "child-1", taskRunId: "t-old", outcome: "succeeded" });
    const { handlers, sent, ctx } = await loadExtension(agentDir);
    await handlers.get("session_start")!({}, ctx);
    await handlers.get("input")!({}, ctx);
    assert.deepEqual(sent, [], "old notices were delivered again");
  } finally {
    rmSync(agentDir, { recursive: true, force: true });
  }
});

// Regression: a terminal event after the governing run ends must not wait for input.
test("an idle child's startup failure is displayed without another user message", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-ext-"));
  const { tools, handlers, sent, ctx } = await loadExtension(agentDir);
  try {
    await handlers.get("session_start")!({}, ctx);
    await tools.get("spawn_agent")!("notice-child", { task_name: "notice-child", message: "unused", profile: "reader", isolation: "none" }, undefined, undefined, ctx);
    const outcome = async (): Promise<string | null> => {
      const result = await tools.get("list_agents")!("notice-status", {}, undefined, undefined, ctx);
      return (JSON.parse(result.content[0]!.text) as { agents: { taskOutcome: string | null }[] }).agents[0]!.taskOutcome;
    };
    const deadline = Date.now() + 10_000;
    while (await outcome() === null && Date.now() < deadline) await new Promise((resolve) => setTimeout(resolve, 10));
    assert.equal(await outcome(), "failed", "the unavailable fixture model must produce a terminal event");
    await new Promise((resolve) => setImmediate(resolve));
    assert.ok(sent.some((s) => JSON.stringify(s.message).includes("ended failed")), "terminal notice was not delivered without user input");
    assert.deepEqual(sent.map((s) => s.options), [{ triggerTurn: true, deliverAs: "steer" }], "actionable delivery must resume the governor at the next safe model boundary");
  } finally {
    await handlers.get("session_shutdown")!({}, ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("children can be handed only the skills and context files pi loaded for the current run", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-ext-"));
  try {
    const { tools, handlers, ctx } = await loadExtension(agentDir);
    await handlers.get("session_start")!({}, ctx);
    const spawn = (params: Record<string, unknown>) => tools.get("spawn_agent")!("t-spawn", { task_name: "k", message: "m", profile: "reader", ...params }, undefined, undefined, ctx);
    const before = await spawn({ all_skills: true });
    assert.match(before.content[0]!.text, /INVALID: the governing session's skills and context files are unavailable/);
    await handlers.get("before_agent_start")!({
      systemPromptOptions: {
        cwd: agentDir,
        contextFiles: [{ path: "/proj/AGENTS.md", content: "rules" }],
        skills: [{ name: "tdd", description: "d", filePath: "/s/tdd/SKILL.md", baseDir: "/s/tdd", sourceInfo: {}, disableModelInvocation: false }],
      },
    }, ctx);
    const unknownSkill = await spawn({ skills: ["nope"] });
    assert.match(unknownSkill.content[0]!.text, /unknown skill\(s\): "nope"; available: "tdd"/);
    const unknownFile = await spawn({ context_files: ["/other/AGENTS.md"] });
    assert.match(unknownFile.content[0]!.text, /unknown context file\(s\): "\/other\/AGENTS.md"; available: "\/proj\/AGENTS.md"/);
    const malformed = await spawn({ skills: "tdd" });
    assert.match(malformed.content[0]!.text, /INVALID: skills must be a list of names/);
    const both = await spawn({ skills: ["tdd"], all_skills: true });
    assert.match(both.content[0]!.text, /INVALID: pass either skills or all_skills, not both/);
  } finally {
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("a gate policy override reaches every gate schema and refuses unsafe timers", async () => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-check-policy-"));
  const path = join(dir, "subagents-policy.json");
  try {
    const ceiling = 7654321;
    writeFileSync(path, JSON.stringify({ gateCheckTimeoutCeilingMs: ceiling }));
    const { schemas } = await loadExtension(dir);
    for (const tool of ["spawn_agent", "manage_gate", "send_message"]) {
      const check = schemas.get(tool)!.properties!["gate"]!.properties!["checks"]!.items!;
      assert.equal((check.properties!["timeoutMs"] as { maximum: number }).maximum, ceiling);
    }
    const { loadPolicy } = await import("../index.ts");
    for (const value of [0, 0.1, null, "1000", 2147483648]) {
      writeFileSync(path, JSON.stringify({ gateCheckTimeoutCeilingMs: value }));
      assert.throws(() => loadPolicy(), /POLICY_DENIED.*gateCheckTimeoutCeilingMs/);
    }
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("the governing model is told about gate checks and promised outputs", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-ext-"));
  try {
    const { schemas } = await loadExtension(agentDir);
    for (const tool of ["spawn_agent", "manage_gate", "send_message"]) {
      const gate = schemas.get(tool)!.properties!["gate"]!;
      const check = gate.properties!["checks"]!.items!;
      assert.deepEqual(Object.keys(check.properties!).sort(), ["command", "digest", "id", "timeoutMs"], tool);
      assert.ok(gate.properties!["promisedOutputs"], `${tool} lacks promisedOutputs`);
    }
  } finally {
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("the governing send_message forwards the spawn gate schema and does not expose it to children", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-followup-schema-"));
  const { schemas, tools, handlers, ctx } = await loadExtension(agentDir);
  try {
    assert.deepEqual(schemas.get("send_message")!.properties!["gate"], schemas.get("spawn_agent")!.properties!["gate"]);
    assert.equal((childToolSpec<TSchema>(Type, "send_message", "worktree").parameters as Schema).properties?.["gate"], undefined);
    const result = await tools.get("send_message")!("id", {
      target: "missing", mode: "note", message: "not a task", gate: { model: { provider: "p", id: "m" }, thinkingLevel: "low", prompt: "rubric" },
    }, undefined, undefined, ctx);
    assert.equal(result.isError, true);
    assert.match(result.content[0]!.text, /INVALID: gate requires mode=task/);
  } finally {
    await handlers.get("session_shutdown")!({}, ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("review panels and advisory dispatch are exposed by the governing schemas", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-ext-"));
  try {
    const { schemas } = await loadExtension(agentDir);
    const spawn = schemas.get("spawn_agent")!.properties!;
    for (const review of [spawn["gate"]!, spawn["review"]!, schemas.get("manage_gate")!.properties!["gate"]!]) {
      assert.ok(review.properties!["prompt"]);
      assert.ok(review.properties!["model"]);
      const slot = review.properties!["reviewers"]!.items!.properties!;
      const advisory = review === spawn["review"];
      assert.deepEqual(Object.keys(slot).sort(), advisory ? ["model", "prompt", "run", "thinkingLevel"] : ["model", "prompt", "retain", "run", "thinkingLevel"]);
      assert.equal(!!review.properties!["retain"], !advisory);
    }
    assert.equal(spawn["review"]!.properties!["maxRounds"], undefined);
    assert.equal(spawn["review"]!.properties!["checks"], undefined);
    assert.equal(spawn["review"]!.properties!["promisedOutputs"], undefined);
  } finally {
    rmSync(agentDir, { recursive: true, force: true });
  }
});

const CORE_TOOLS = ["spawn_agent", "send_message", "list_agents", "read_agent", "wait_agent", "interrupt_agent", "close_agent"];

test("manage_gate is declared from the session's first gated or reviewed run on", async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-gate-controls-"));
  // What a spawn or a follow-up does is the supervisor's (tests/gate-lifecycle.test.ts, tests/gated-followup.test.ts);
  // here only what the tools do with its outcome.
  const spawned = t.mock.method(Supervisor.prototype, "spawn", async () => ({ agentId: "agent", taskRunId: "run" }));
  const sent = t.mock.method(Supervisor.prototype, "sendMessage", async () => ({ messageId: "message", taskRunId: "run" }));
  const specification = { model: { provider: "test", id: "model" }, thinkingLevel: "low", prompt: "rubric" };
  const session = async (name: string) => {
    const agentDir = join(dir, name);
    mkdirSync(agentDir);
    const extension = await loadExtension(agentDir);
    const ctx = { ...(extension.ctx as object), sessionManager: { getSessionId: () => `sess-${name}`, getEntries: () => [] } };
    assert.ok(extension.tools.has("manage_gate"), "it is registered");
    assert.deepEqual(extension.active, CORE_TOOLS, "the tools declared when the extension loads");
    await extension.handlers.get("session_start")!({}, ctx);
    assert.deepEqual(extension.active, CORE_TOOLS, "a session whose store holds no gated run");
    return {
      spawn: (extra: Record<string, unknown>) => extension.tools.get("spawn_agent")!("spawn", { task_name: "k", message: "m", profile: "reader", ...extra }, undefined, undefined, ctx),
      send: (extra: Record<string, unknown>) => extension.tools.get("send_message")!("send", { target: "agent", mode: "task", message: "next", ...extra }, undefined, undefined, ctx),
      active: extension.active,
      close: () => extension.handlers.get("session_shutdown")!({ reason: "quit" }, ctx),
    };
  };
  const refuse = async () => { throw new Error("INVALID: refused by the stand-in"); };
  try {
    const gated = await session("gated");
    assert.notEqual((await gated.spawn({})).isError, true);
    assert.deepEqual(gated.active, CORE_TOOLS, "a spawn without a gate or a review");
    spawned.mock.mockImplementationOnce(refuse);
    assert.equal((await gated.spawn({ gate: specification })).isError, true);
    assert.deepEqual(gated.active, CORE_TOOLS, "a spawn with a gate that was refused");
    assert.notEqual((await gated.spawn({ gate: specification })).isError, true);
    assert.deepEqual(gated.active, [...CORE_TOOLS, "manage_gate"], "a spawn with a gate declares it and changes nothing else");
    assert.notEqual((await gated.spawn({ gate: specification })).isError, true);
    assert.deepEqual(gated.active, [...CORE_TOOLS, "manage_gate"], "it is declared once");
    await gated.close();

    const reviewed = await session("reviewed");
    assert.notEqual((await reviewed.spawn({ review: specification })).isError, true);
    assert.deepEqual(reviewed.active, [...CORE_TOOLS, "manage_gate"], "a spawn with an advisory review");
    await reviewed.close();

    const followup = await session("followup");
    assert.notEqual((await followup.send({})).isError, true);
    assert.deepEqual(followup.active, CORE_TOOLS, "a follow-up without a gate");
    sent.mock.mockImplementationOnce(refuse);
    assert.equal((await followup.send({ gate: specification })).isError, true);
    assert.deepEqual(followup.active, CORE_TOOLS, "a gated follow-up that was refused");
    assert.notEqual((await followup.send({ gate: specification })).isError, true);
    assert.deepEqual(followup.active, [...CORE_TOOLS, "manage_gate"], "a gated follow-up");
    await followup.close();
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("opening a session whose store holds a gated or reviewed run declares manage_gate", async (t) => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-gate-controls-"));
  // Whether the store holds one is the controller's (tests/gate-lifecycle.test.ts).
  const holds = t.mock.method(GateController.prototype, "hasTasks", () => true);
  const { handlers, ctx, active } = await loadExtension(agentDir);
  try {
    assert.deepEqual(active, CORE_TOOLS, "before the session is bound");
    await handlers.get("session_start")!({}, ctx);
    assert.equal(holds.mock.callCount(), 1);
    assert.deepEqual(active, [...CORE_TOOLS, "manage_gate"]);
    await handlers.get("session_start")!({ reason: "reload" }, ctx);
    assert.deepEqual(active, [...CORE_TOOLS, "manage_gate"], "a reload keeps it, once");
  } finally {
    await handlers.get("session_shutdown")!({ reason: "quit" }, ctx);
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("spawn_agent validates workspace_path even with a stale workspaceRoots key in the policy file", async () => {
  const agentDir = mkdtempSync(join(tmpdir(), "subagents-ext-"));
  try {
    writeFileSync(join(agentDir, "subagents-policy.json"), JSON.stringify({ workspaceRoots: ["relative/root"] }));
    const { tools, schemas, ctx, handlers } = await loadExtension(agentDir);
    try {
      assert.ok(schemas.get("spawn_agent")!.properties!["workspace_path"]);
      const res = await tools.get("spawn_agent")!("prepared", { task_name: "prepared", message: "m", profile: "writer", workspace_path: "relative/worktree" }, undefined, undefined, ctx);
      assert.equal(res.isError, true);
      assert.match(res.content[0]!.text, /INVALID: workspace_path must be an absolute path/);
    } finally {
      await handlers.get("session_shutdown")!({ reason: "quit" }, ctx);
    }
  } finally {
    rmSync(agentDir, { recursive: true, force: true });
  }
});

test("repo_path is exposed only by the governing schema and mapped to source selection", async () => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-repo-tool-"));
  const agentDir = join(dir, "agent");
  const projects = join(dir, "projects");
  const repo = join(projects, "child");
  mkdirSync(agentDir);
  mkdirSync(repo, { recursive: true });
  const git = (...args: string[]): string => {
    const result = spawnSync("git", ["-C", repo, "-c", "core.hooksPath=/dev/null", "-c", "commit.gpgsign=false", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", ...args], { encoding: "utf8" });
    assert.equal(result.status, 0, result.stderr);
    return result.stdout.trim();
  };
  writeFileSync(join(repo, "file.txt"), "base\n");
  git("init", "-q");
  git("add", "file.txt");
  git("commit", "-qm", "base");
  writeFileSync(join(repo, "file.txt"), "dirty source\n");
  const registrations = git("worktree", "list", "--porcelain");
  const extension = await loadExtension(agentDir);
  const ctx = { ...(extension.ctx as object), cwd: projects };
  try {
    assert.ok(extension.schemas.get("spawn_agent")!.properties!["repo_path"]);
    const childSchema = childToolSpec<TSchema>(Type, "spawn_agent", "worktree").parameters as Schema;
    assert.equal(childSchema.properties!["repo_path"], undefined);
    const spawn = extension.tools.get("spawn_agent")!;
    const relative = await spawn("relative", { task_name: "relative", message: "m", profile: "writer", repo_path: "child" }, undefined, undefined, ctx);
    assert.equal(relative.isError, true);
    assert.match(relative.content[0]!.text, /INVALID: repo_path must be an absolute path/);
    const selected = await spawn("selected", { task_name: "selected", message: "m", profile: "writer", repo_path: repo }, undefined, undefined, ctx);
    assert.equal(selected.isError, true);
    assert.match(selected.content[0]!.text, /CONFLICT: checkout has uncommitted changes; supply an explicit base_commit/);
    assert.equal(git("worktree", "list", "--porcelain"), registrations);
    const status = await extension.tools.get("list_agents")!("status", {}, undefined, undefined, ctx);
    assert.deepEqual((JSON.parse(status.content[0]!.text) as { agents: unknown[] }).agents, []);
  } finally {
    await extension.handlers.get("session_shutdown")!({ reason: "quit" }, ctx);
    rmSync(dir, { recursive: true, force: true });
  }
});

test("the supervisor the extension builds gives workers the governing session's compaction settings: settings.json, the trusted project's file, the defaults file", async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-worker-compaction-wiring-"));
  const agentDir = join(dir, "agent");
  const project = join(dir, "project");
  mkdirSync(agentDir);
  mkdirSync(join(project, ".pi"), { recursive: true });
  const supervisors: Supervisor[] = [];
  const list = Supervisor.prototype.listWithCapacity;
  t.mock.method(Supervisor.prototype, "listWithCapacity", function (this: Supervisor, ...args: Parameters<Supervisor["listWithCapacity"]>) {
    supervisors.push(this);
    return list.apply(this, args);
  });
  const extension = await loadExtension(agentDir);
  let trusted = false;
  const ctx = { ...(extension.ctx as object), cwd: project, isProjectTrusted: () => trusted };
  const governingCall = () => extension.tools.get("list_agents")!("governing-call", {}, undefined, undefined, ctx);
  const wide = { provider: "gateway", id: "wide-1", thinkingLevel: "off" };
  const narrow = { provider: "gateway", id: "narrow-1", thinkingLevel: "off" };
  try {
    await governingCall();
    assert.equal(supervisors.length, 1);
    const supervisor = supervisors[0]!;
    assert.deepEqual(supervisor.workerCompactionFor(wide), { reserveTokens: 16384, keepRecentTokens: 20000 }, "no files: what Pi resolves from nothing");

    writeFileSync(join(agentDir, "settings.json"), JSON.stringify({ compaction: { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000,
      modelOverrides: { "gateway/narrow-1": { reserveTokens: 50000 } } } }));
    writeFileSync(join(agentDir, "compaction-defaults.json"), JSON.stringify({ version: 1, compactAtTokens: { "wide-1": 750000 } }));
    writeFileSync(join(project, ".pi", "settings.json"), JSON.stringify({ compaction: { thinkingLevel: "low" } }));
    // Read at each call, for the model asked about; the project is not trusted yet.
    assert.deepEqual(supervisor.workerCompactionFor(wide), { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000, compactAtTokens: 750000 });
    assert.deepEqual(supervisor.workerCompactionFor(narrow), { reserveTokens: 50000, keepRecentTokens: 20000, summaryTokens: 30000 });

    // The project's trust is what the governing session's context said at its last call, not a context read at a launch.
    trusted = true;
    assert.deepEqual(supervisor.workerCompactionFor(wide), { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000, compactAtTokens: 750000 });
    await governingCall();
    assert.deepEqual(supervisor.workerCompactionFor(wide), { reserveTokens: 100000, keepRecentTokens: 20000, summaryTokens: 30000, thinkingLevel: "low", compactAtTokens: 750000 });

    writeFileSync(join(agentDir, "compaction-defaults.json"), "{");
    assert.throws(() => supervisor.workerCompactionFor(wide), (error: Error) => error.message.includes(join(agentDir, "compaction-defaults.json")));
    writeFileSync(join(agentDir, "compaction-defaults.json"), JSON.stringify({ version: 1, compactAtTokens: {} }));
    writeFileSync(join(agentDir, "settings.json"), "{");
    assert.throws(() => supervisor.workerCompactionFor(wide), (error: Error) => error.message.includes(join(agentDir, "settings.json")));
  } finally {
    await extension.handlers.get("session_shutdown")!({ reason: "quit" }, ctx);
    rmSync(dir, { recursive: true, force: true });
  }
});

test("the port reads both files in the agent directory as Pi resolves it: a relative PI_CODING_AGENT_DIR is taken from the working directory", async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-worker-compaction-agent-dir-"));
  const agentDir = join(dir, "agent");
  mkdirSync(agentDir);
  writeFileSync(join(agentDir, "settings.json"), JSON.stringify({ compaction: { reserveTokens: 100000 } }));
  writeFileSync(join(agentDir, "compaction-defaults.json"), JSON.stringify({ version: 1, compactAtTokens: { "wide-1": 750000 } }));
  const supervisors: Supervisor[] = [];
  const list = Supervisor.prototype.listWithCapacity;
  t.mock.method(Supervisor.prototype, "listWithCapacity", function (this: Supervisor, ...args: Parameters<Supervisor["listWithCapacity"]>) {
    supervisors.push(this);
    return list.apply(this, args);
  });
  const given = relative(process.cwd(), agentDir);
  assert.notEqual(given, agentDir, "the variable holds a relative path");
  const extension = await loadExtension(given);
  const ctx = { ...(extension.ctx as object), cwd: dir };
  try {
    await extension.tools.get("list_agents")!("governing-call", {}, undefined, undefined, ctx);
    assert.equal(supervisors.length, 1);
    assert.deepEqual(supervisors[0]!.workerCompactionFor({ provider: "gateway", id: "wide-1", thinkingLevel: "off" }),
      { reserveTokens: 100000, keepRecentTokens: 20000, compactAtTokens: 750000 });
  } finally {
    await extension.handlers.get("session_shutdown")!({ reason: "quit" }, ctx);
    rmSync(dir, { recursive: true, force: true });
  }
});

test("the supervisor the extension builds tells each launched worker the governing session's trust in its project as the last governing tool call recorded it", async (t) => {
  const dir = mkdtempSync(join(tmpdir(), "subagents-worker-trust-wiring-"));
  const agentDir = join(dir, "agent");
  const project = join(dir, "project");
  mkdirSync(agentDir);
  mkdirSync(project);
  // No worker process is made: the handle's launch is a stand-in, and its initialize request is recorded and refused.
  const initialized: Array<Record<string, unknown>> = [];
  t.mock.method(WorkerHandle.prototype, "launch", async () => {});
  t.mock.method(WorkerHandle.prototype, "request", async (operation: string, payload: unknown) => {
    assert.equal(operation, "initialize", "a worker that was refused its session is asked nothing else");
    initialized.push(payload as Record<string, unknown>);
    return { ok: false, message: "the stand-in makes no session" };
  });
  const extension = await loadExtension(agentDir);
  // A context object of its own for each call, as Pi gives one: the decision is the one of the call's context.
  const context = (trusted: boolean) => ({ ...(extension.ctx as object), cwd: project, isProjectTrusted: () => trusted });
  const told = (): unknown[] => initialized.map((payload) => payload["projectTrusted"]);
  // spawn_agent is a governing tool call: it records its context's decision before its worker is launched.
  const spawn = async (name: string, trusted: boolean): Promise<void> => {
    const launched = initialized.length;
    await extension.tools.get("spawn_agent")!(name, { task_name: name, message: "unused", profile: "reader", isolation: "none" }, undefined, undefined, context(trusted));
    assert.equal(initialized.length, launched + 1, `one launch for ${name}`);
    assert.equal(initialized.at(-1)!["workdir"], project);
  };
  try {
    await spawn("untrusted", false);
    assert.deepEqual(told(), [false]);
    await spawn("trusted", true);
    assert.deepEqual(told(), [false, true]);
    await spawn("untrusted-again", false);
    assert.deepEqual(told(), [false, true, false]);
  } finally {
    await extension.handlers.get("session_shutdown")!({ reason: "quit" }, context(false));
    rmSync(dir, { recursive: true, force: true });
  }
});

for (const [recorded, attached] of [[true, false], [false, true]] as const) {
  test(`a retained binding attached again after a reload records its new context's decision (recorded ${String(recorded)}, attached ${String(attached)}): a launch that no governing tool call precedes is told ${String(attached)}`, async (t) => {
    const dir = mkdtempSync(join(tmpdir(), "subagents-worker-trust-attach-"));
    const agentDir = join(dir, "agent");
    const project = join(dir, "project");
    mkdirSync(agentDir);
    mkdirSync(project);
    // No worker process is made: the handle's launch is a stand-in, and its initialize request is recorded and refused.
    const initialized: Array<Record<string, unknown>> = [];
    t.mock.method(WorkerHandle.prototype, "launch", async () => {});
    t.mock.method(WorkerHandle.prototype, "request", async (operation: string, payload: unknown) => {
      assert.equal(operation, "initialize", "a worker that was refused its session is asked nothing else");
      initialized.push(payload as Record<string, unknown>);
      return { ok: false, message: "the stand-in makes no session" };
    });
    const supervisors: Supervisor[] = [];
    const list = Supervisor.prototype.listWithCapacity;
    t.mock.method(Supervisor.prototype, "listWithCapacity", function (this: Supervisor, ...args: Parameters<Supervisor["listWithCapacity"]>) {
      supervisors.push(this);
      return list.apply(this, args);
    });
    type Extension = Awaited<ReturnType<typeof loadExtension>>;
    const context = (extension: Extension, trusted: boolean) => ({ ...(extension.ctx as object), cwd: project, isProjectTrusted: () => trusted });
    const first = await loadExtension(agentDir);
    let second: Extension | null = null;
    try {
      await first.handlers.get("session_start")!({}, context(first, recorded));
      // The one governing tool call of this test, before the reload: it gives the supervisor the extension built.
      await first.tools.get("list_agents")!("before-reload", {}, undefined, undefined, context(first, recorded));
      assert.equal(supervisors.length, 1);
      const supervisor = supervisors[0]!;
      // The supervisor's own spawn launches a worker without a governing tool call of the extension.
      const launch = (name: string) => assert.rejects(
        () => supervisor.spawn("governor", { taskName: name, message: "unused", profile: "reader", isolation: "none" }, name),
        /worker initialize rejected: the stand-in makes no session/);
      await launch("before-reload");

      // A reload with an unchanged policy keeps the binding; the newly loaded extension attaches it to its context.
      await first.handlers.get("session_shutdown")!({ reason: "reload" }, context(first, recorded));
      second = await loadExtension(agentDir);
      await second.handlers.get("session_start")!({}, context(second, attached));
      await launch("after-reload");
      assert.equal(supervisors.length, 1, "no governing tool call was made after the reload");
      assert.deepEqual(initialized.map((payload) => [payload["workdir"], payload["projectTrusted"]]), [[project, recorded], [project, attached]]);
    } finally {
      if (second) await second.handlers.get("session_shutdown")!({ reason: "quit" }, context(second, attached));
      else await first.handlers.get("session_shutdown")!({ reason: "quit" }, context(first, recorded));
      rmSync(dir, { recursive: true, force: true });
    }
  });
}
