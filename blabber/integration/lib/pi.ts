/**
 * Real Pi sessions of part B (README "Agent sessions"): the flake's packaged `pi` with the packaged `ponygirls-blabber`
 * extension, each process a child of the driver with a directory of the run (its HOME, its agent directory with the
 * `blabber.json` the Home Manager client module rendered for it, its token file, its working directory), started with
 * a clean environment, talking to the scripted provider of the run (`provider.ts`) through its agent directory's
 * `models.json`. A session runs in RPC mode (JSON records on its standard streams), or, for the interface in a terminal,
 * inside a private tmux server of the run whose rendered screen the driver reads. Each process is recorded by its id in
 * `pids/` and ended by that id.
 */
import { spawn, type ChildProcess } from "node:child_process";
import { appendFileSync, existsSync, mkdirSync, readFileSync, writeFileSync, rmSync, watch } from "node:fs";
import { dirname, join } from "node:path";
import { within } from "./deadline.ts";
import { PROVIDER_NAME, type ScriptedProvider } from "./provider.ts";
import type { Secrets } from "./secrets.ts";

/** How long a Pi process has to end after its standard input closes (RPC) or its pane is told to quit, before TERM. */
const STOP_DEADLINE_MS = 15_000;
/** How long a command of the RPC protocol may take to be answered. */
const RESPONSE_DEADLINE_MS = 30_000;
/** The size of the terminal of a session in tmux. */
export const TERMINAL = { columns: 120, rows: 40 } as const;
/** How often the rendered screen is read while a scenario waits for something on it (the screen gives no event). */
const SCREEN_READ_MS = 200;

/** Resolves once `path` exists: armed on its directory's events before whatever creates it starts. */
function created(path: string, ms: number, message: string): Promise<void> {
  const watcher = watch(dirname(path));
  const appeared = new Promise<void>((resolve, reject) => {
    watcher.on("change", () => { if (existsSync(path)) resolve(); });
    watcher.on("error", reject);
  });
  return within(appeared, ms, message).finally(() => watcher.close());
}

/** A session's directory of the run: rendered by `render.nix` (the client module's `blabber.json`). */
export interface ClientSlot { home: string; agentDir: string; tokenFile: string; work: string; settingsPath: string; settingsText: string }
export interface PiTools { pi: string; extension: string; tmux: string }

/** One record a Pi process in RPC mode wrote on its standard output. */
export type RpcRecord = Record<string, unknown> & { type: string };

class Process {
  readonly exited: Promise<number | null>;
  done = false;
  constructor(readonly child: ChildProcess, private readonly pidFile: string) {
    writeFileSync(pidFile, `${child.pid}\n`);
    this.exited = new Promise((resolve) => child.once("exit", (code, signal) => { this.done = true; resolve(code ?? (signal === null ? null : -1)); }));
  }
  private stopping: Promise<void> | null = null;
  /** A stop in progress is awaited, never repeated. */
  stop(gentle: () => void): Promise<void> {
    return this.stopping ??= (async () => {
      if (!this.done) {
        gentle();
        const ended = await within(this.exited, STOP_DEADLINE_MS, "stop").then(() => true, () => false);
        if (!ended) {
          process.kill(this.child.pid!, "SIGTERM");
          const terminated = await within(this.exited, STOP_DEADLINE_MS, "TERM").then(() => true, () => false);
          if (!terminated) { process.kill(this.child.pid!, "SIGKILL"); await this.exited; }
        }
      }
      rmSync(this.pidFile, { force: true });
    })();
  }
}

export abstract class PiSession {
  private stopping: Promise<void> | null = null;
  constructor(readonly name: string, readonly model: string, readonly slot: ClientSlot) {}
  /** Ends the session; a stop in progress is awaited, never repeated. */
  stop(): Promise<void> { return this.stopping ??= this.end(); }
  protected abstract end(): Promise<void>;
}

/** A Pi session in RPC mode: commands as JSON records on its standard input, its records read from its output. */
export class RpcSession extends PiSession {
  readonly records: RpcRecord[] = [];
  /** When the driver read each record (`Date.now()`), by the record's index. */
  readonly times: number[] = [];
  private waiters: Array<() => void> = [];
  private counter = 0;
  private process!: Process;

  constructor(name: string, model: string, slot: ClientSlot, private readonly log: string, private readonly secrets: Secrets) { super(name, model, slot); }

  attach(process: Process): void {
    this.process = process;
    let pending = "";
    process.child.stdout!.on("data", (chunk: Buffer) => {
      pending += chunk.toString("utf8");
      // Records end with LF only (Pi's RPC framing); U+2028 inside a string is not a boundary.
      let index = pending.indexOf("\n");
      while (index >= 0) {
        const line = pending.slice(0, index).replace(/\r$/, "");
        pending = pending.slice(index + 1);
        index = pending.indexOf("\n");
        if (line === "") continue;
        appendFileSync(this.log, this.secrets.redact(line) + "\n");
        try { this.records.push(JSON.parse(line) as RpcRecord); this.times.push(Date.now()); } catch { continue; }
        for (const wake of [...this.waiters]) wake();
      }
    });
    process.child.stderr!.on("data", (chunk: Buffer) => appendFileSync(this.log, this.secrets.redact(`stderr: ${chunk.toString("utf8")}`)));
  }

  get exited(): Promise<number | null> { return this.process.exited; }

  /** Resolves with the first record from index `from` on that satisfies `test`; fails at the deadline or when Pi exits. */
  async record(test: (record: RpcRecord) => boolean, ms: number, what: string, from = 0): Promise<RpcRecord> {
    const find = () => this.records.slice(from).find(test);
    if (find() !== undefined) return find()!;
    let wake: (() => void) | null = null;
    const found = new Promise<RpcRecord>((resolve, reject) => {
      wake = () => { const record = find(); if (record !== undefined) resolve(record); };
      this.waiters.push(wake);
      void this.process.exited.then((code) => reject(new Error(`pi ${this.name} exited (${code}) before: ${what}`)));
    });
    try { return await within(found, ms, `${this.name}: not within ${ms / 1000} s: ${what}`); } finally { this.waiters = this.waiters.filter((waiter) => waiter !== wake); }
  }

  /** Sends one command and resolves with its response; a refused command fails. */
  async command(command: Record<string, unknown>, what: string): Promise<RpcRecord> {
    this.counter += 1;
    const id = `driver-${this.counter}`;
    const from = this.records.length;
    this.process.child.stdin!.write(JSON.stringify({ ...command, id }) + "\n");
    const response = await this.record((record) => record.type === "response" && record.id === id, RESPONSE_DEADLINE_MS, `the response to ${what}`, from);
    if (response.success !== true) throw new Error(`${this.name}: ${what} refused: ${String(response.error ?? "no reason")}`);
    return response;
  }

  /** A prompt as the user types it; for `/blabber …` the extension's command (answered `handled`). */
  async prompt(message: string, what: string): Promise<RpcRecord> { return this.command({ type: "prompt", message }, what); }

  /** The texts of the extension's interface notices (`ctx.ui.notify`) from index `from` on. */
  notices(from = 0): string[] {
    return this.records.slice(from).filter((record) => record.type === "extension_ui_request" && record.method === "notify").map((record) => String(record.message ?? ""));
  }

  /** Waits for a notice that contains `words`. */
  async notice(words: string, ms: number, from = 0): Promise<string> {
    const record = await this.record((record) => record.type === "extension_ui_request" && record.method === "notify" && String(record.message ?? "").includes(words), ms, `a notice with "${words}"`, from);
    return String(record.message);
  }

  /** Custom messages of `customType` Pi added to the session (`message_end` records), from index `from` on. */
  custom(customType: string, from = 0): Array<{ content: string; details: Record<string, unknown> }> {
    const out: Array<{ content: string; details: Record<string, unknown> }> = [];
    for (const record of this.records.slice(from)) {
      if (record.type !== "message_end") continue;
      const message = record.message as { role?: string; customType?: string; content?: unknown; details?: Record<string, unknown> } | undefined;
      if (message?.customType !== customType) continue;
      const content = typeof message.content === "string" ? message.content : Array.isArray(message.content) ? message.content.map((part) => (part as { text?: string }).text ?? "").join("\n") : "";
      out.push({ content, details: message.details ?? {} });
    }
    return out;
  }

  protected async end(): Promise<void> { await this.process.stop(() => this.process.child.stdin!.end()); }
}

/** A Pi session in its terminal interface, in a private tmux server of the run (inside the namespaces). */
export class TerminalSession extends PiSession {
  private server!: Process;
  constructor(name: string, model: string, slot: ClientSlot, private readonly tmux: string, private readonly socket: string, private readonly secrets: Secrets) { super(name, model, slot); }

  attachServer(server: Process): void { this.server = server; }

  async tmuxCommand(args: string[]): Promise<string> {
    const child = spawn(this.tmux, ["-S", this.socket, ...args], { stdio: ["ignore", "pipe", "pipe"], env: { PATH: process.env.PATH ?? "/usr/bin:/bin" } });
    let out = "", err = "";
    child.stdout.on("data", (chunk: Buffer) => { out += chunk.toString("utf8"); });
    child.stderr.on("data", (chunk: Buffer) => { err += chunk.toString("utf8"); });
    const code = await new Promise<number | null>((resolve) => child.once("close", resolve));
    if (code !== 0) throw new Error(`tmux ${args[0]} exited ${code}: ${this.secrets.redact(err.trim()).slice(0, 200)}`);
    return out;
  }

  /** The rendered screen, as text (one line per row). */
  async screen(): Promise<string> { return this.tmuxCommand(["capture-pane", "-p", "-t", "pi"]); }

  /** Waits until the rendered screen satisfies `test`; returns that screen. */
  async until(test: (screen: string) => boolean, ms: number, what: string): Promise<string> {
    const deadline = Date.now() + ms;
    for (;;) {
      const screen = await this.screen();
      if (test(screen)) return screen;
      if (Date.now() > deadline) throw new Error(`${this.name}: the screen did not show ${what} within ${ms / 1000} s`);
      await new Promise((resolve) => setTimeout(resolve, SCREEN_READ_MS));
    }
  }

  /** Types `text` (literally) into the pane; `enter` presses Enter after it. */
  async type(text: string, enter: boolean): Promise<void> {
    await this.tmuxCommand(["send-keys", "-t", "pi", "-l", text]);
    if (enter) await this.tmuxCommand(["send-keys", "-t", "pi", "Enter"]);
  }
  async key(name: string): Promise<void> { await this.tmuxCommand(["send-keys", "-t", "pi", name]); }

  /** The id of Pi's process (the pane's), as tmux reported it. */
  pane: number | null = null;

  /** Ends the tmux server (its `kill-server` hangs Pi's terminal up; then TERM and KILL to the server's recorded id),
   * then Pi by the id tmux reported, should it have outlived its terminal. */
  protected async end(): Promise<void> {
    await this.server.stop(() => { void this.tmuxCommand(["kill-server"]).catch(() => undefined); });
    if (this.pane === null) return;
    // A process that ended but is not reaped yet (its parent, the tmux server, is gone) counts as ended.
    const alive = (): boolean => {
      try { const stat = readFileSync(`/proc/${this.pane}/stat`, "utf8"); return stat.slice(stat.lastIndexOf(")") + 2, stat.lastIndexOf(")") + 3) !== "Z"; } catch { return false; }
    };
    for (const signal of ["SIGTERM", "SIGKILL"] as const) {
      if (!alive()) return;
      process.kill(this.pane, signal);
      const deadline = Date.now() + STOP_DEADLINE_MS;
      while (alive() && Date.now() < deadline) await new Promise((resolve) => setTimeout(resolve, SCREEN_READ_MS));
    }
  }
}

/** The run's Pi sessions: their slots, their processes; every one ended when its scenario ends. */
export class Sessions {
  private used = 0;
  private live: PiSession[] = [];
  private closed = false;
  /** Set while the work of a scenario that passed its limit is abandoned: no new session (`World.abandon`). */
  private abandonedBy: string | null = null;

  constructor(private readonly runDir: string, private readonly tools: PiTools, private readonly slots: ClientSlot[],
    private readonly provider: ScriptedProvider, private readonly secrets: Secrets) {}

  abandon(scenario: string): void { this.abandonedBy = scenario; }
  resume(): void { this.abandonedBy = null; }
  private refuseAbandoned(name: string): void {
    if (this.abandonedBy !== null) throw new Error(`the session ${name}: refused, the work of ${this.abandonedBy} is abandoned (it passed its limit)`);
  }

  /** Sessions not ended yet: none between scenarios. */
  get running(): number { return this.live.length; }

  private nextSlot(name: string): ClientSlot {
    if (this.closed) throw new Error("the run is ending: no new session");
    this.refuseAbandoned(name);
    const slot = this.slots[this.used];
    if (slot === undefined) throw new Error(`no client slot left for ${name} (render.nix renders ${this.slots.length})`);
    this.used += 1;
    for (const dir of [slot.home, slot.agentDir, slot.work]) mkdirSync(dir, { recursive: true, mode: 0o700 });
    return slot;
  }

  /** The session's agent directory: the rendered `blabber.json`, the token file, the provider's model. */
  private prepare(slot: ClientSlot, model: string, token: string): void {
    writeFileSync(slot.settingsPath, slot.settingsText, { mode: 0o600 });
    writeFileSync(slot.tokenFile, `${token}\n`, { mode: 0o600 });
    // The scripted provider has no credential; Pi lists a model only when its provider has a key, so the key is a fixed
    // word of the run that the provider ignores (not a secret).
    writeFileSync(join(slot.agentDir, "models.json"), JSON.stringify({ providers: { [PROVIDER_NAME]: {
      baseUrl: this.provider.baseUrl, api: "openai-completions", apiKey: "no-key-scripted-provider",
      compat: { supportsUsageInStreaming: true, supportsDeveloperRole: false, supportsStore: false },
      models: [{ id: model, name: model, reasoning: false, input: ["text"], contextWindow: 200000, maxTokens: 8192, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 } }],
    } } }, null, 2) + "\n");
  }

  private environment(slot: ClientSlot): Record<string, string> {
    return { HOME: slot.home, PI_CODING_AGENT_DIR: slot.agentDir, PI_OFFLINE: "1", PATH: process.env.PATH ?? "/usr/bin:/bin", TMPDIR: "/tmp", LANG: "C.UTF-8" };
  }

  private arguments(model: string): string[] {
    return ["--offline", "--provider", PROVIDER_NAME, "--model", model, "--no-extensions", "--extension", this.tools.extension,
      "--no-skills", "--no-prompt-templates", "--no-context-files", "--no-mcp"];
  }

  /** A Pi session in RPC mode with `token` as its Blabber token; ready once Pi answers `get_state`. */
  async rpc(name: string, token: string): Promise<RpcSession> {
    const slot = this.nextSlot(name);
    const model = `model-${name}`;
    this.prepare(slot, model, token);
    const log = join(this.runDir, "logs", `pi-${name}.log`);
    const session = new RpcSession(name, model, slot, log, this.secrets);
    const child = spawn(this.tools.pi, ["--mode", "rpc", ...this.arguments(model)], { cwd: slot.work, env: this.environment(slot), stdio: ["pipe", "pipe", "pipe"] });
    session.attach(new Process(child, join(this.runDir, "pids", `pi-${name}`)));
    this.live.push(session);
    await session.command({ type: "get_state" }, "get_state");
    return session;
  }

  /** A Pi session in its terminal interface, in a private tmux server (its socket in the namespace's private /tmp). */
  async terminal(name: string, token: string): Promise<TerminalSession> {
    const slot = this.nextSlot(name);
    const model = `model-${name}`;
    this.prepare(slot, model, token);
    const socket = `/tmp/tmux-${name}.sock`;
    const config = join(slot.home, "tmux.conf");
    writeFileSync(config, "set -g status off\nset -g history-limit 2000\n");
    const session = new TerminalSession(name, model, slot, this.tools.tmux, socket, this.secrets);
    const socketCreated = created(socket, STOP_DEADLINE_MS, `tmux ${name}: no socket within ${STOP_DEADLINE_MS / 1000} s`);
    // The server in the foreground (-D), a child of the driver; its environment is the session's.
    const server = spawn(this.tools.tmux, ["-D", "-S", socket, "-f", config], { env: { ...this.environment(slot), TERM: "xterm-256color" }, stdio: ["ignore", "ignore", "pipe"] });
    session.attachServer(new Process(server, join(this.runDir, "pids", `tmux-${name}`)));
    this.live.push(session);
    const command = ["/usr/bin/env", "-i", ...Object.entries({ ...this.environment(slot), TERM: "xterm-256color", COLORTERM: "truecolor" }).map(([key, value]) => `${key}=${value}`),
      this.tools.pi, ...this.arguments(model)];
    // The server is ready once its socket exists (the file appears at its bind; it listens in the statement after):
    // waited for once, as an event of the directory, then one new-session, whose failure is the session's.
    await socketCreated;
    if (this.closed) throw new Error("the run is ending: no new session");
    this.refuseAbandoned(name);
    await session.tmuxCommand(["new-session", "-d", "-s", "pi", "-x", String(TERMINAL.columns), "-y", String(TERMINAL.rows), "-c", slot.work, "--", ...command]);
    session.pane = Number((await session.tmuxCommand(["display-message", "-p", "-t", "pi", "#{pane_pid}"])).trim());
    writeFileSync(join(this.runDir, "pids", `pi-${name}`), `${session.pane}\n`);
    return session;
  }

  /** Ends every session of the scenario (each by its recorded process), one after another; a session leaves the list
   * only once it ended, so that a second caller (the teardown after a signal) awaits the same stops. */
  async endAll(): Promise<void> {
    for (const session of [...this.live]) {
      await session.stop().catch(() => undefined);
      rmSync(join(this.runDir, "pids", `pi-${session.name}`), { force: true });
      this.live = this.live.filter((entry) => entry !== session);
    }
  }

  async close(): Promise<void> { this.closed = true; await this.endAll(); }
}
