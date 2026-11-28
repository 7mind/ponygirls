/**
 * The deployed environment of one run (README "What it starts"): the module rendered with the run's settings
 * (`render.nix`), then what the rendered units say, started by the driver itself in their units' order: the stack's
 * shared setup, Blabber's setup, `check-config` and `migrate`, the port check and `serve`, the proxy (nginx with the
 * rendered configuration). The database is the owned fixture's (`with-owned-postgres.py`, which started before the
 * driver). Every process is a child of the driver, recorded by its id in `pids/`, and ended by that id.
 */
import { spawn, type ChildProcess } from "node:child_process";
import { pbkdf2Sync, randomBytes } from "node:crypto";
import { appendFileSync, mkdirSync, readFileSync, writeFileSync, rmSync, readdirSync, statSync } from "node:fs";
import { connect, createServer } from "node:net";
import { join } from "node:path";
import { within } from "./deadline.ts";
import { type Secrets } from "./secrets.ts";

/** How long a start may take before the run fails (a deadline, never a wait). */
const START_DEADLINE_MS = 120_000;
/** How long a process has to end on TERM before it is killed. */
const STOP_DEADLINE_MS = 15_000;
const READY_LINE = "blabber: ready";
/** The PBKDF2 hash the shared account code reads (`blabber/scripts/pilot-server.sh`, `ponygirls.auth.Password`). */
const PBKDF2_ROUNDS = 600_000;
const PASSWORD_BYTES = 24;
/** The run's people with a declared login (two accounts); the operator is the stack's own administrator. */
export const DECLARED = ["alice", "bob"] as const;
export type Declared = (typeof DECLARED)[number];
export const UNIT_PREFIX = "u19";
export const HOSTNAME = "localhost";

export interface Rendering {
  proxyConfig: string; blabberConfig: string; package: string; webRoot: string;
  /** Part B: the client module's `blabber.json` of each client slot (a Pi session's agent directory and token file). */
  clients: Array<{ agentDir: string; tokenFile: string; settingsPath: string; settingsText: string }>;
  units: {
    servicesSetup: { start: string }; blabberSetup: { start: string };
    blabberMigrate: { pre: string; start: string }; blabber: { pre: string; start: string }; servicesProxy: { start: string };
  };
}
export interface Database { jdbcUrl: string; user: string; passwordFile: string; port: number }

/** A request line of the server's log (`blabber/http/Http.scala`): never a credential or a body. */
export interface RequestEvent { route: string; status: number; userId?: string; tokenId?: string; durationMs: number; at: number }

/** A command line of a unit (systemd's quoting as these units use it: words, single or double quoted). */
export function words(command: string): string[] {
  const out: string[] = [];
  const pattern = /'([^']*)'|"([^"]*)"|(\S+)/g;
  for (let match = pattern.exec(command); match !== null; match = pattern.exec(command)) out.push(match[1] ?? match[2] ?? match[3]!);
  return out;
}

export async function freePort(): Promise<number> {
  return new Promise((resolve, reject) => {
    const server = createServer();
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => {
      const address = server.address();
      if (address === null || typeof address === "string") { reject(new Error("no port")); return; }
      server.close(() => resolve(address.port));
    });
  });
}

/** Resolves once a TCP connection to the port succeeds; fails at the deadline or when `alive` says the process ended. */
async function listening(port: number, alive: () => boolean, what: string): Promise<void> {
  const deadline = Date.now() + START_DEADLINE_MS;
  for (;;) {
    if (!alive()) throw new Error(`${what} ended before it listened`);
    const open = await new Promise<boolean>((resolve) => {
      const socket = connect({ host: "127.0.0.1", port }, () => { socket.destroy(); resolve(true); });
      socket.once("error", () => resolve(false));
    });
    if (open) return;
    if (Date.now() > deadline) throw new Error(`${what} did not listen within its deadline`);
    // The process gives no other signal of its bind: a connection is attempted again after a short pause.
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
}

class Owned {
  readonly child: ChildProcess;
  exited: Promise<number | null>;
  done = false;
  constructor(readonly name: string, child: ChildProcess, private readonly pidDir: string) {
    this.child = child;
    writeFileSync(join(pidDir, name), `${child.pid}\n`);
    this.exited = new Promise((resolve) => child.once("exit", (code, signal) => { this.done = true; resolve(code ?? (signal === null ? null : -1)); }));
  }
  private stopping: Promise<void> | null = null;
  /** TERM to the recorded id, then KILL after the deadline; a stop in progress is awaited, never repeated. */
  stop(): Promise<void> {
    return this.stopping ??= (async () => {
      if (!this.done) {
        process.kill(this.child.pid!, "SIGTERM");
        const ended = await within(this.exited, STOP_DEADLINE_MS, "TERM").then(() => true, () => false);
        if (!ended) { process.kill(this.child.pid!, "SIGKILL"); await this.exited; }
      }
      rmSync(join(this.pidDir, this.name), { force: true });
    })();
  }
}

export class Environment {
  readonly runDir: string;
  readonly logs: string;
  readonly ports: { listener: number; backend: number };
  readonly origin: string;
  rendering!: Rendering;
  readonly passwords = new Map<string, string>();
  /** Every request line of the server, across restarts, in order. */
  readonly requests: RequestEvent[] = [];
  private server: Owned | null = null;
  private proxy: Owned | null = null;
  /** The commands `capture` runs to their end, while they run. */
  private readonly running = new Set<Owned>();
  private stopping: Promise<void> | null = null;
  private readonly pidDir: string;
  private readyWaiters: Array<() => void> = [];
  private requestWaiters: Array<() => void> = [];
  private closed = false;

  private constructor(runDir: string, ports: { listener: number; backend: number },
    private readonly database: Database, private readonly secrets: Secrets, private readonly repository: string, private readonly nix: string) {
    this.runDir = runDir;
    this.logs = join(runDir, "logs");
    this.pidDir = join(runDir, "pids");
    this.ports = ports;
    this.origin = `http://${HOSTNAME}:${ports.listener}`;
  }

  get stateDirectory(): string { return join(this.runDir, "state"); }
  get credentials(): string { return join(this.stateDirectory, "credentials"); }
  get databaseInfo(): Database { return this.database; }
  get webRoot(): string { return this.rendering.webRoot; }

  /** The environment of this run, not started yet: the driver holds it before anything of it runs (its `stop` ends what
   * `start` started so far and forbids every later start). */
  static async create(runDir: string, database: Database, secrets: Secrets, repository: string, nix: string): Promise<Environment> {
    const ports = { listener: await freePort(), backend: await freePort() };
    return new Environment(runDir, ports, database, secrets, repository, nix);
  }

  /** Renders the module for this run and starts the stack. */
  async start(): Promise<void> {
    for (const dir of ["logs", "pids", "state", "accounts"]) mkdirSync(join(this.runDir, dir), { recursive: true, mode: 0o700 });
    await this.render();
    await this.boot();
  }

  private async render(): Promise<void> {
    const users: Record<string, unknown> = {};
    for (const id of DECLARED) {
      const password = randomBytes(PASSWORD_BYTES).toString("base64url");
      this.secrets.add(password);
      this.passwords.set(id, password);
      const salt = randomBytes(16);
      const key = pbkdf2Sync(password, salt, PBKDF2_ROUNDS, 32, "sha256");
      const file = join(this.runDir, "accounts", `${id}.pbkdf2`);
      writeFileSync(file, `pbkdf2-sha256$${PBKDF2_ROUNDS}$${salt.toString("base64")}$${key.toString("base64")}\n`, { mode: 0o600 });
      users[id] = { type: "human", displayName: id === "alice" ? "Alice" : "Bob", login: id, passwordHashFile: file, admin: false };
    }
    const unused = { searxng: await freePort(), crawl4ai: await freePort(), redis: await freePort() };
    const settings = {
      home: process.env.HOME, unitPrefix: UNIT_PREFIX, stateDirectory: this.stateDirectory, hostname: HOSTNAME,
      ports: { searxng: await freePort(), crawl4ai: await freePort(), haystack: await freePort(), manure: await freePort(), static: await freePort(), blabber: this.ports.listener },
      unusedBackendPorts: unused,
      blabber: {
        port: this.ports.backend,
        database: { jdbcUrl: this.database.jdbcUrl, user: this.database.user, passwordFile: this.database.passwordFile, readinessUnit: null },
        users,
        // Imperative accounts on (U19: "with imperative accounts on"): sign-up with approval, invitations.
        accounts: { enable: true, signup: { enable: true }, enrollment: { enable: true } },
        // A person may turn indexing off and on (the account transport's scenario); the example allows neither.
        indexing: { allowOptOut: true, allowOptIn: true },
        // The retention sweep's interval, the run's short value (Q206's scenario waits for one sweep).
        retention: { sweepIntervalMs: RETENTION_SWEEP_MS },
      },
    };
    // Part B's client slots: one Pi session each, its HOME, agent directory and token file under `sessions/NN/`.
    Object.assign(settings, {
      clientEndpoint: this.origin,
      clientSlots: Array.from({ length: CLIENT_SLOTS }, (_, index) => {
        const dir = join(this.runDir, "sessions", String(index + 1).padStart(2, "0"));
        return { agentDir: join(dir, "home", ".pi", "agent"), tokenFile: join(dir, "token") };
      }),
    });
    const settingsFile = join(this.runDir, "settings.json");
    writeFileSync(settingsFile, JSON.stringify(settings, null, 2) + "\n");
    const expression = `import ${this.repository}/blabber/integration/render.nix { root = ${this.repository}; settingsFile = ${settingsFile}; }`;
    const out = await this.capture([this.nix, "build", "--impure", "--no-link", "--print-out-paths", "--expr", expression], "render");
    this.rendering = JSON.parse(readFileSync(out.trim(), "utf8")) as Rendering;
    writeFileSync(join(this.runDir, "rendering.json"), JSON.stringify(this.rendering, null, 2) + "\n");
  }

  /** Runs a command to its end; its output goes to the log `name`. Fails on a non-zero exit. Returns its stdout. */
  async capture(command: string[], name: string): Promise<string> {
    if (this.closed) throw new Error(`the environment is ending: ${name} is not started`);
    const log = join(this.logs, `${name}.log`);
    appendFileSync(log, `$ ${command.map((word) => word.length > 120 ? word.slice(0, 120) + "…" : word).join(" ")}\n`);
    const child = spawn(command[0]!, command.slice(1), { stdio: ["ignore", "pipe", "pipe"] });
    // Recorded while it runs, so that the environment's stop ends it too.
    const owned = new Owned(`run-${name}`, child, this.pidDir);
    this.running.add(owned);
    let stdout = "";
    child.stdout.on("data", (chunk: Buffer) => { stdout += chunk.toString("utf8"); appendFileSync(log, chunk); });
    child.stderr.on("data", (chunk: Buffer) => appendFileSync(log, chunk));
    const code = await new Promise<number | null>((resolve) => child.once("close", (status) => resolve(status)));
    this.running.delete(owned);
    await owned.stop();
    if (code !== 0) throw new Error(`${name}: ${command[0]!.split("/").pop()} exited ${code} (logs/${name}.log)`);
    return stdout;
  }

  private async boot(): Promise<void> {
    const units = this.rendering.units;
    await this.capture(words(units.servicesSetup.start), "setup");
    await this.capture(words(units.blabberSetup.start), "setup");
    const operator = readFileSync(join(this.credentials, "blabber-operator.password"), "utf8").trim();
    this.secrets.add(operator);
    this.passwords.set("operator", operator);
    await this.capture(words(units.blabberMigrate.pre), "migrate");
    await this.capture(words(units.blabberMigrate.start), "migrate");
    await this.startServer();
    await this.startProxy();
  }

  /** The unit `…-blabber`: its port check, then `serve`, until the server's own ready line. */
  async startServer(): Promise<void> {
    if (this.closed) throw new Error("the environment is ending: the server is not started again");
    if (this.server !== null && !this.server.done) throw new Error("the server runs already");
    const units = this.rendering.units;
    await this.capture(words(units.blabber.pre), "server-start-check");
    if (this.closed) throw new Error("the environment is ending: the server is not started again");
    const command = words(units.blabber.start);
    const child = spawn(command[0]!, command.slice(1), { stdio: ["ignore", "pipe", "pipe"] });
    const log = join(this.logs, "server.log");
    appendFileSync(log, `--- serve started ${new Date().toISOString()}\n`);
    let pending = "";
    let ready = false;
    child.stdout!.on("data", (chunk: Buffer) => {
      appendFileSync(log, chunk);
      pending += chunk.toString("utf8");
      const lines = pending.split("\n");
      pending = lines.pop()!;
      for (const line of lines) {
        if (line === READY_LINE) { ready = true; for (const wake of this.readyWaiters.splice(0)) wake(); continue; }
        if (!line.startsWith("{")) continue;
        try {
          const event = JSON.parse(line) as RequestEvent;
          if (typeof event.route === "string") { this.requests.push({ ...event, at: Date.now() }); for (const wake of [...this.requestWaiters]) wake(); }
        } catch { /* a line that is not a request line stays in the log only */ }
      }
    });
    child.stderr!.on("data", (chunk: Buffer) => appendFileSync(log, chunk));
    this.server = new Owned("server", child, this.pidDir);
    const owned = this.server;
    let wake: (() => void) | null = null;
    const readied = new Promise<void>((resolve) => { if (ready) resolve(); else { wake = resolve; this.readyWaiters.push(resolve); } });
    const ended = owned.exited.then((code) => { if (!ready) throw new Error(`serve ended before it was ready (exit ${code}; logs/server.log)`); });
    try {
      await within(Promise.race([readied, ended.then(() => new Promise<never>(() => undefined))]), START_DEADLINE_MS, "serve: no ready line within its deadline (logs/server.log)");
    } finally {
      this.readyWaiters = this.readyWaiters.filter((waiter) => waiter !== wake);
    }
  }

  /** Stops `serve` as the unit's stop would (TERM to its process), and waits for its exit. */
  async stopServer(): Promise<number | null> {
    if (this.server === null) throw new Error("no server");
    const owned = this.server;
    await owned.stop();
    appendFileSync(join(this.logs, "server.log"), `--- serve ended ${new Date().toISOString()}\n`);
    return owned.exited;
  }

  /** Resolves with the first request line from index `from` on that satisfies `test`; fails at the deadline. */
  async request(test: (event: RequestEvent) => boolean, ms: number, what: string, from = 0): Promise<RequestEvent> {
    const find = () => this.requests.slice(from).find(test);
    if (find() !== undefined) return find()!;
    let wake: (() => void) | null = null;
    const found = new Promise<RequestEvent>((resolve) => {
      wake = () => { const event = find(); if (event !== undefined) resolve(event); };
      this.requestWaiters.push(wake);
    });
    try { return await within(found, ms, `no request line of the server within ${ms / 1000} s: ${what}`); } finally { this.requestWaiters = this.requestWaiters.filter((waiter) => waiter !== wake); }
  }

  get serverRunning(): boolean { return this.server !== null && !this.server.done; }

  private async startProxy(): Promise<void> {
    if (this.closed) throw new Error("the environment is ending: the proxy is not started");
    mkdirSync(join(this.stateDirectory, "nginx"), { recursive: true });
    const command = words(this.rendering.units.servicesProxy.start);
    const child = spawn(command[0]!, command.slice(1), { stdio: ["ignore", "pipe", "pipe"] });
    const log = join(this.logs, "proxy.log");
    child.stdout!.on("data", (chunk: Buffer) => appendFileSync(log, chunk));
    child.stderr!.on("data", (chunk: Buffer) => appendFileSync(log, chunk));
    this.proxy = new Owned("proxy", child, this.pidDir);
    const owned = this.proxy;
    await listening(this.ports.listener, () => !owned.done, "the proxy");
  }

  /** Ends a command in progress, the proxy and the server, in that order, by their recorded ids; nothing is started after
   * it. A stop in progress is awaited, never repeated. */
  stop(): Promise<void> {
    this.closed = true;
    return this.stopping ??= (async () => {
      for (const owned of [...this.running]) await owned.stop();
      if (this.proxy !== null) await this.proxy.stop();
      if (this.server !== null) await this.server.stop();
    })();
  }

  /** Every file of the packaged web root, as paths of the page (`/index.html`, `/assets/…`). */
  webRootFiles(): string[] {
    const out: string[] = [];
    const walk = (dir: string, prefix: string) => {
      for (const name of readdirSync(dir).sort()) {
        const path = join(dir, name);
        if (statSync(path).isDirectory()) walk(path, `${prefix}/${name}`); else out.push(`${prefix}/${name}`);
      }
    };
    walk(this.rendering.webRoot, "");
    return out;
  }
}

/** How many Pi sessions a run can start (each needs its own rendered `blabber.json`). */
export const CLIENT_SLOTS = 40;

/** The retention sweep's interval in this run (`retention.sweepIntervalMs`). */
export const RETENTION_SWEEP_MS = 2000;
