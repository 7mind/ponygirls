/**
 * A real pi session from the pinned SDK, with a scripted model: pi's own loader, event bus, command
 * dispatch and runner around the overview and the extensions beside it. Nothing leaves the process.
 */
import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { TestContext } from "node:test";
import { createAssistantMessageEventStream, type AssistantMessage, type Usage } from "@earendil-works/pi-ai";
import {
  createAgentSession, DefaultResourceLoader, ModelRuntime, SessionManager, SettingsManager,
  type AgentSession, type ExtensionAPI, type ExtensionContext, type ExtensionError, type ExtensionFactory, type ExtensionUIContext,
} from "@earendil-works/pi-coding-agent";

export type NotifyLevel = "info" | "warning" | "error";
export type Notify = (message: string, level: NotifyLevel) => void;

/** How the session is bound: nobody watching (a print run), a client that is notified (RPC), or the terminal UI. */
export type SessionUi =
  | { mode: "print" }
  | { mode: "rpc"; notify: Notify }
  | { mode: "tui"; notify: Notify; custom: ExtensionUIContext["custom"] };

const PROVIDER = "pony-fixture";
const SCRIPTED_MODEL = "scripted";
const USAGE: Usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };

export interface Shortcut {
  description?: string;
  handler(ctx: ExtensionContext): Promise<void> | void;
}

export interface PiSession {
  session: AgentSession;
  /** The API object of the first extension, for what a test asks pi itself. */
  pi: ExtensionAPI;
  /** Every model request made so far. */
  requests: number;
  errors: ExtensionError[];
  /** The shortcuts the extensions registered, by key. */
  shortcuts: Map<string, Shortcut>;
  /** Until `release` is called, the scripted model starts its answer and does not finish it. */
  hold(): void;
  release(): void;
}

export interface PiSessionOptions {
  /** Extensions given as functions; they load in this order, after those of `extensionPaths`. */
  extensions: readonly ExtensionFactory[];
  /** Extension files and directories loaded the way pi loads them from settings. */
  extensionPaths: readonly string[];
  /** Names of prompt templates the session has besides its commands. */
  promptTemplates: readonly string[];
  ui: SessionUi;
}

export async function startPiSession(t: TestContext, options: PiSessionOptions): Promise<PiSession> {
  const { extensions, ui } = options;
  const dir = mkdtempSync(join(tmpdir(), "pony-"));
  const templates = join(dir, "prompt-templates");
  mkdirSync(templates);
  for (const name of options.promptTemplates) writeFileSync(join(templates, `${name}.md`), `Template ${name}: summarise the session.\n`);
  const previousAgentDir = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = dir;
  // One hook, registered before anything below can fail: the session, once there is one, is shut down
  // before its directory goes and the variable is put back.
  let shutdown: (() => Promise<void>) | null = null;
  t.after(async () => {
    try {
      if (shutdown !== null) await shutdown();
    } finally {
      if (previousAgentDir === undefined) delete process.env.PI_CODING_AGENT_DIR;
      else process.env.PI_CODING_AGENT_DIR = previousAgentDir;
      rmSync(dir, { recursive: true, force: true });
    }
  });
  const settingsManager = SettingsManager.inMemory({ compaction: { enabled: false }, retry: { enabled: false } });
  let api: ExtensionAPI | null = null;
  const loader = new DefaultResourceLoader({
    cwd: dir, agentDir: dir, settingsManager, noSkills: true, noThemes: true, noContextFiles: true, noPromptTemplates: true,
    additionalPromptTemplatePaths: [templates], additionalExtensionPaths: [...options.extensionPaths],
    extensionFactories: [(pi) => { api = pi; }, ...extensions],
  });
  await loader.reload();
  assert.deepEqual(loader.getExtensions().errors, []);

  const runtime = await ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, refreshOnCreate: false });
  const state = { requests: 0, holding: false, pending: [] as (() => void)[] };
  runtime.registerProvider(PROVIDER, {
    baseUrl: "http://fixture.invalid", apiKey: "fixture-only", api: "openai-completions",
    models: [{ id: SCRIPTED_MODEL, name: "Scripted", reasoning: false, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 100_000, maxTokens: 1000 }],
    streamSimple(model, _context, options) {
      state.requests += 1;
      const stream = createAssistantMessageEventStream();
      const message: AssistantMessage = {
        role: "assistant", content: [{ type: "text", text: "ok" }], api: model.api, provider: model.provider, model: model.id,
        usage: { ...USAGE, cost: { ...USAGE.cost } }, stopReason: "stop", timestamp: Date.now(),
      };
      let finished = false;
      const finish = (): void => {
        if (finished) return;
        finished = true;
        stream.push({ type: "done", reason: "stop", message });
        stream.end();
      };
      queueMicrotask(() => {
        stream.push({ type: "start", partial: message });
        if (!state.holding) { finish(); return; }
        state.pending.push(finish);
        options?.signal?.addEventListener("abort", finish, { once: true });
      });
      return stream;
    },
  });
  const model = runtime.getModel(PROVIDER, SCRIPTED_MODEL);
  assert.ok(model, "the scripted model is registered");
  const { session } = await createAgentSession({
    cwd: dir, agentDir: dir, modelRuntime: runtime, model, thinkingLevel: "off", settingsManager, resourceLoader: loader,
    sessionManager: SessionManager.create(dir, dir), tools: [],
  });
  const release = (): void => {
    state.holding = false;
    for (const finish of state.pending.splice(0)) finish();
  };
  // From here on there is a session to end, whatever fails below.
  shutdown = async (): Promise<void> => {
    release();
    try {
      // As pi does when it quits: extensions stop their timers and background work on this event.
      await session.extensionRunner.emit({ type: "session_shutdown", reason: "quit" });
      await session.abort();
    } finally {
      session.dispose();
    }
  };
  const errors: ExtensionError[] = [];
  await session.bindExtensions({
    mode: ui.mode,
    onError: (error) => { errors.push(error); },
    ...(ui.mode === "print" ? {} : { uiContext: {
      ...session.extensionRunner.getUIContext(),
      notify: (message: string, level?: NotifyLevel) => ui.notify(message, level ?? "info"),
      ...(ui.mode === "tui" ? { custom: ui.custom } : {}),
    } }),
  });
  assert.ok(api, "the first extension was loaded");
  const shortcuts = new Map<string, Shortcut>();
  for (const extension of loader.getExtensions().extensions) for (const [key, shortcut] of extension.shortcuts) shortcuts.set(key, shortcut);
  return {
    session, pi: api, errors, shortcuts,
    get requests() { return state.requests; },
    hold: () => { state.holding = true; },
    release,
  };
}
