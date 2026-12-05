/**
 * A real pi session from the pinned SDK, with a scripted model: pi's own loader, event bus, command dispatch and
 * runner around the extension and the overview beside it. Nothing leaves the process.
 */
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { TestContext } from "node:test";
import { createAssistantMessageEventStream, type AssistantMessage, type Usage } from "@earendil-works/pi-ai";
import {
  createAgentSession, DefaultResourceLoader, ModelRuntime, SessionManager, SettingsManager,
  type AgentSession, type ExtensionAPI, type ExtensionError, type ExtensionFactory, type ExtensionUIContext,
} from "@earendil-works/pi-coding-agent";

export type NotifyLevel = "info" | "warning" | "error";
export type Notify = (message: string, level: NotifyLevel) => void;

/** How the session is bound: a client that is notified (RPC), or the terminal UI. */
export type SessionUi =
  | { mode: "rpc"; notify: Notify }
  | { mode: "tui"; notify: Notify; custom: ExtensionUIContext["custom"] };

const PROVIDER = "chronicle-fixture";
const SCRIPTED_MODEL = "scripted";
const USAGE: Usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };

export interface PiSession {
  session: AgentSession;
  /** The API object of the first extension, for what a test asks pi itself. */
  pi: ExtensionAPI;
  /** Everything the model was sent, one text per request: the system prompt, the messages and the tools. */
  sent: string[];
  errors: ExtensionError[];
}

export interface PiSessionOptions {
  /** Extensions given as functions; they load in this order, after those of `extensionPaths`. */
  extensions: readonly ExtensionFactory[];
  /** Extension files and directories loaded the way pi loads them from settings. */
  extensionPaths: readonly string[];
  ui: SessionUi;
}

export async function startPiSession(t: TestContext, options: PiSessionOptions): Promise<PiSession> {
  const { extensions, ui } = options;
  const dir = mkdtempSync(join(tmpdir(), "pi-session-"));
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
    additionalExtensionPaths: [...options.extensionPaths],
    extensionFactories: [(pi) => { api = pi; }, ...extensions],
  });
  await loader.reload();
  assert.deepEqual(loader.getExtensions().errors, []);

  const runtime = await ModelRuntime.create({ authPath: join(dir, "auth.json"), modelsPath: null, refreshOnCreate: false });
  const sent: string[] = [];
  runtime.registerProvider(PROVIDER, {
    baseUrl: "http://fixture.invalid", apiKey: "fixture-only", api: "openai-completions",
    models: [{ id: SCRIPTED_MODEL, name: "Scripted", reasoning: false, input: ["text"], cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 }, contextWindow: 100_000, maxTokens: 1000 }],
    streamSimple(model, context) {
      sent.push(JSON.stringify(context));
      const stream = createAssistantMessageEventStream();
      const message: AssistantMessage = {
        role: "assistant", content: [{ type: "text", text: "ok" }], api: model.api, provider: model.provider, model: model.id,
        usage: { ...USAGE, cost: { ...USAGE.cost } }, stopReason: "stop", timestamp: Date.now(),
      };
      queueMicrotask(() => {
        stream.push({ type: "start", partial: message });
        stream.push({ type: "done", reason: "stop", message });
        stream.end();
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
  // From here on there is a session to end, whatever fails below.
  shutdown = async (): Promise<void> => {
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
    uiContext: {
      ...session.extensionRunner.getUIContext(),
      notify: (message: string, level?: NotifyLevel) => ui.notify(message, level ?? "info"),
      ...(ui.mode === "tui" ? { custom: ui.custom } : {}),
    },
  });
  assert.ok(api, "the first extension was loaded");
  return { session, pi: api, sent, errors };
}

export interface Pane {
  render(width: number): string[];
  handleInput(data: string): void;
  dispose?(): void;
}

export interface Terminal {
  custom: ExtensionUIContext["custom"];
  /** The pane the next command puts on screen. */
  next(): Promise<Pane>;
  /** Panes pi was told are finished. */
  closed(): number;
  /** Frames the panes asked for. */
  renders(): number;
}

export const ESC = "\x1b";

/** The part of pi's terminal UI a command uses: it mounts what the factory returns until `done` is called. */
export function terminal(t: TestContext, theme: unknown): Terminal {
  const mounted: Pane[] = [];
  const unclaimed: Pane[] = [];
  const waiting: ((pane: Pane) => void)[] = [];
  let closed = 0;
  let renders = 0;
  t.after(() => { for (const pane of mounted) pane.dispose?.(); });
  const tui = { terminal: { rows: 40 }, requestRender: () => { renders += 1; } };
  const keys = { matches: (data: string, action: string) => action === "tui.select.cancel" && data === ESC };
  const custom = (factory: (...deps: unknown[]) => Pane | Promise<Pane>): Promise<unknown> => new Promise((resolve, reject) => {
    Promise.resolve(factory(tui, theme, keys, (value: unknown) => { closed += 1; resolve(value); })).then((pane) => {
      mounted.push(pane);
      const claim = waiting.shift();
      if (claim === undefined) unclaimed.push(pane);
      else claim(pane);
    }, reject);
  });
  return {
    custom: custom as unknown as ExtensionUIContext["custom"],
    next: () => {
      const pane = unclaimed.shift();
      return pane === undefined ? new Promise((resolve) => { waiting.push(resolve); }) : Promise.resolve(pane);
    },
    closed: () => closed,
    renders: () => renders,
  };
}
