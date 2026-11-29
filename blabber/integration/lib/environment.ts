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
import { raw } from "./http.ts";
import { scriptedEmbeddingConfig } from "../../contract-suite/src/embedding/endpoint.ts";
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

/** The commands of Blabber's units for one configuration (`render.nix`): setup, migrate (`check-config`, `migrate`), and
 * the `…-blabber` unit's port check and `serve`. */
export interface BlabberUnits {
  blabberSetup: { start: string }; blabberMigrate: { pre: string; start: string }; blabber: { pre: string; start: string };
}
/** Which `serve` runs: the rendered unit as rendered, or another configuration or executable of the run (part C). */
export interface ServerUnit { label: string; units: BlabberUnits; executable: string | null }

export interface Rendering {
  proxyConfig: string; blabberConfig: string; package: string; webRoot: string;
  /** Part C: the module rendered again with the run's scripted embedding endpoint as `retrieval.embedding`. */
  semantic: { blabberConfig: string; units: BlabberUnits };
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

/** The pilot's port (README "Isolation"): never a port of the run. */
export const PILOT_PORT = 47333;
const RESERVED_PORTS = "/proc/sys/net/ipv4/ip_local_reserved_ports";

/** Fails unless the run's network namespace reserves the pilot's port (namespace.sh), so that no automatic port
 * assignment of the run (every `listen(0)`, the contract suite's endpoint's included, and every connect) returns it. */
export function requirePilotPortReserved(): void {
  const reserved = readFileSync(RESERVED_PORTS, "utf8").trim().split(",").filter((entry) => entry !== "").some((entry) => {
    const [low, high] = entry.split("-").map(Number);
    return low! <= PILOT_PORT && PILOT_PORT <= (high ?? low!);
  });
  if (!reserved) throw new Error(`the run's network namespace does not reserve the pilot's port ${PILOT_PORT} (${RESERVED_PORTS})`);
}

/** Fails when a port the run allocated is the pilot's (an independent check of the reservation). */
export function requireNotPilotPort(port: number, what: string): void {
  if (port === PILOT_PORT) throw new Error(`${what}: the port allocated is the pilot's ${PILOT_PORT}`);
}

export async function freePort(): Promise<number> {
  const port = await new Promise<number>((resolve, reject) => {
    const server = createServer();
    server.once("error", reject);
    server.listen(0, "127.0.0.1", () => {
      const address = server.address();
      if (address === null || typeof address === "string") { reject(new Error("no port")); return; }
      server.close(() => resolve(address.port));
    });
  });
  requireNotPilotPort(port, "a free port");
  return port;
}

/** What a command printed and how it ended (`Environment.attempt`). */
export interface Outcome { code: number | null; stdout: string; stderr: string }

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

export class Owned {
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
  /** The unit `serve` runs as now (null before the first start). */
  private serving: ServerUnit | null = null;
  private proxy: Owned | null = null;
  /** The commands `capture` runs to their end, while they run. */
  private readonly running = new Set<Owned>();
  private stopping: Promise<void> | null = null;
  private readonly pidDir: string;
  private readyWaiters: Array<() => void> = [];
  private requestWaiters: Array<() => void> = [];
  private closed = false;
  /** Set while the work of a scenario that passed its limit is abandoned: every command and start refuses (`abandon`). */
  private abandonedBy: string | null = null;

  private constructor(runDir: string, ports: { listener: number; backend: number },
    private readonly database: Database, private readonly secrets: Secrets, private readonly repository: string, private readonly nix: string,
    private readonly embeddingPort: number) {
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
  static async create(runDir: string, database: Database, secrets: Secrets, repository: string, nix: string, embeddingPort: number): Promise<Environment> {
    requirePilotPortReserved();
    requireNotPilotPort(embeddingPort, "the embedding recorder");
    const ports = { listener: await freePort(), backend: await freePort() };
    return new Environment(runDir, ports, database, secrets, repository, nix, embeddingPort);
  }

  /** The rendered `…-blabber` unit as the module renders it: what every scenario finds running when it begins. */
  get rendered(): ServerUnit { return { label: "the rendered unit", units: this.rendering.units, executable: null }; }
  /** The module rendered with the run's scripted embedding endpoint (part C, search by meaning). */
  get semantic(): ServerUnit { return { label: "the rendering with the scripted embedding endpoint", units: this.rendering.semantic.units, executable: null }; }
  /** The rendered unit with another `blabber-server` executable (part C, the measurement). */
  withExecutable(label: string, executable: string): ServerUnit { return { label, units: this.rendering.units, executable }; }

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
    const credential = join(this.runDir, "accounts", "embedding-none.credential");
    writeFileSync(credential, "", { mode: 0o600 });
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
        // Small chunks, so that search by meaning's long bodies are cut into several (its markers in every chunk).
        retrieval: { maxChunkBytes: MAX_CHUNK_BYTES },
      },
      // Part C: what the second rendering adds, the run's scripted embedding endpoint (no credential: an empty file).
      semanticRetrieval: { embedding: scriptedEmbeddingConfig(this.embeddingPort, credential) },
    };
    // Part B's client slots: one Pi session each, its HOME, agent directory and token file under `sessions/NN/`.
    Object.assign(settings, {
      clientEndpoint: this.origin,
      clientSlots: Array.from({ length: CLIENT_SLOTS }, (_, index) => {
        const dir = join(this.runDir, "sessions", String(index + 1).padStart(2, "0"));
        return { agentDir: join(dir, "home", ".pi", "agent"), tokenFile: join(dir, "token") };
      }),
    });
    // Every port the rendering names, checked before anything is rendered or started.
    for (const [name, port] of Object.entries({ ...settings.ports, ...unused, backend: this.ports.backend, embedding: this.embeddingPort })) requireNotPilotPort(port, `the port ${name}`);
    const settingsFile = join(this.runDir, "settings.json");
    writeFileSync(settingsFile, JSON.stringify(settings, null, 2) + "\n");
    const expression = `import ${this.repository}/blabber/integration/render.nix { root = ${this.repository}; settingsFile = ${settingsFile}; }`;
    const out = await this.capture([this.nix, "build", "--impure", "--no-link", "--print-out-paths", "--expr", expression], "render");
    this.rendering = JSON.parse(readFileSync(out.trim(), "utf8")) as Rendering;
    writeFileSync(join(this.runDir, "rendering.json"), JSON.stringify(this.rendering, null, 2) + "\n");
  }

  /** Runs a command to its end; its output goes to the log `name`. Fails on a non-zero exit. Returns its stdout. */
  async capture(command: string[], name: string): Promise<string> {
    const outcome = await this.attempt(command, name);
    if (outcome.code !== 0) throw new Error(`${name}: ${command[0]!.split("/").pop()} exited ${outcome.code} (logs/${name}.log)`);
    return outcome.stdout;
  }

  /** From now on every command, start, stop and switch refuses, until `resume`: the driver abandons the work of a
   * scenario that passed its limit, so that what is still running of it cannot act on the environment any more. */
  abandon(scenario: string): void { this.abandonedBy = scenario; }
  resume(): void { this.abandonedBy = null; }
  private refuseAbandoned(what: string): void {
    if (this.abandonedBy !== null) throw new Error(`${what}: refused, the work of ${this.abandonedBy} is abandoned (it passed its limit)`);
  }

  /** Runs a command to its end, recorded while it runs; its output goes to the log `name`. Returns how it ended. */
  async attempt(command: string[], name: string): Promise<Outcome> {
    if (this.closed) throw new Error(`the environment is ending: ${name} is not started`);
    this.refuseAbandoned(name);
    const log = join(this.logs, `${name}.log`);
    appendFileSync(log, `$ ${command.map((word) => word.length > 120 ? word.slice(0, 120) + "…" : word).join(" ")}\n`);
    const child = spawn(command[0]!, command.slice(1), { stdio: ["ignore", "pipe", "pipe"] });
    // Recorded while it runs, so that the environment's stop ends it too.
    const owned = new Owned(`run-${name}`, child, this.pidDir);
    this.running.add(owned);
    let stdout = "", stderr = "";
    child.stdout.on("data", (chunk: Buffer) => { stdout += chunk.toString("utf8"); appendFileSync(log, chunk); });
    child.stderr.on("data", (chunk: Buffer) => { stderr += chunk.toString("utf8"); appendFileSync(log, chunk); });
    const code = await new Promise<number | null>((resolve) => child.once("close", (status) => resolve(status)));
    this.running.delete(owned);
    await owned.stop();
    return { code, stdout, stderr };
  }

  /** A process of the run that holds `port` on the loopback (as the pilot holds 47333), recorded by its id, until its
   * `stop`; the environment's stop ends it too. Resolves once it listens (its own line after the bind). */
  async holdPort(port: number): Promise<Owned> {
    if (this.closed) throw new Error("the environment is ending: no port is held");
    this.refuseAbandoned("the port holder");
    const program = `require("node:net").createServer().listen(${port}, "127.0.0.1", () => process.stdout.write("listening\\n"))`;
    const child = spawn(process.execPath, ["-e", program], { stdio: ["ignore", "pipe", "pipe"] });
    const owned = new Owned("port-holder", child, this.pidDir);
    this.running.add(owned);
    const log = join(this.logs, "port-holder.log");
    child.stderr!.on("data", (chunk: Buffer) => appendFileSync(log, chunk));
    const listened = new Promise<void>((resolve) => child.stdout!.on("data", (chunk: Buffer) => { if (chunk.toString("utf8").includes("listening")) resolve(); }));
    try {
      await within(Promise.race([listened, owned.exited.then((code) => { throw new Error(`the port holder ended before it listened (exit ${code}; logs/port-holder.log)`); })]), START_DEADLINE_MS, "the port holder did not listen within its deadline");
    } catch (error) {
      await owned.stop();
      this.running.delete(owned);
      throw error;
    }
    void owned.exited.then(() => this.running.delete(owned));
    return owned;
  }

  private async boot(): Promise<void> {
    await this.capture(words(this.rendering.units.servicesSetup.start), "setup");
    await this.prepare(this.rendered);
    const operator = readFileSync(join(this.credentials, "blabber-operator.password"), "utf8").trim();
    this.secrets.add(operator);
    this.passwords.set("operator", operator);
    await this.startServer();
    await this.startProxy();
  }

  /** Blabber's setup and migrate units of `unit`'s configuration, in their order (setup, `check-config`, `migrate`). */
  private async prepare(unit: ServerUnit): Promise<void> {
    await this.capture(words(unit.units.blabberSetup.start), "setup");
    await this.capture(words(unit.units.blabberMigrate.pre), "migrate");
    await this.capture(words(unit.units.blabberMigrate.start), "migrate");
  }

  /** The unit `…-blabber` as rendered: its port check, then `serve`, until the server's own ready line. */
  async startServer(): Promise<void> { await this.serve(this.rendered); }

  /** Stops `serve` if it runs, then starts `unit` with the units a changed configuration restarts (setup, migrate, then
   * the port check and `serve`), as Home Manager would after a switch. */
  async switchServer(unit: ServerUnit): Promise<void> {
    if (this.serverRunning) await this.stopServer();
    await this.prepare(unit);
    await this.serve(unit);
  }

  /** The unit `serve` runs as, or null while it does not run. */
  get runningUnit(): ServerUnit | null { return this.serverRunning ? this.serving : null; }

  /**
   * The environment every scenario is promised when it begins (README "Between scenarios"): the proxy running and
   * `serve` running as the rendered unit, answering through the proxy. Whatever a scenario left otherwise (the server
   * stopped, another configuration or executable, the proxy ended) is put back with the units' commands; the result is
   * checked with a request through the proxy that only the server answers 200. Fails when that cannot be done.
   */
  async restore(): Promise<string[]> {
    const done: string[] = [];
    const unit = this.runningUnit;
    if (unit !== null && (unit.units !== this.rendering.units || unit.executable !== null)) {
      await this.stopServer();
      await this.prepare(this.rendered);
      done.push(`stopped serve as ${unit.label}`);
    }
    if (!this.serverRunning) { await this.startServer(); done.push("started serve as the rendered unit"); }
    if (this.proxy === null || this.proxy.done) { await this.startProxy(); done.push("started the proxy"); }
    const answer = await raw(this.ports.listener, "GET", "/index.html", { Host: new URL(this.origin).host }, null);
    if (answer.status !== 200) throw new Error(`the page through the proxy answered ${answer.status} after the restoration`);
    return done;
  }

  private async serve(unit: ServerUnit): Promise<void> {
    if (this.closed) throw new Error("the environment is ending: the server is not started again");
    this.refuseAbandoned("serve");
    if (this.server !== null && !this.server.done) throw new Error("the server runs already");
    const check = await this.attempt(words(unit.units.blabber.pre), "server-start-check");
    if (check.code !== 0) throw new Error(`the port check of ${unit.label} refused the start (exit ${check.code}; logs/server-start-check.log)`);
    if (this.closed) throw new Error("the environment is ending: the server is not started again");
    // A start whose port check ended after its scenario was abandoned is refused here, before `serve` is spawned.
    this.refuseAbandoned("serve");
    const rendered = words(unit.units.blabber.start);
    const command = unit.executable === null ? rendered : [unit.executable, ...rendered.slice(1)];
    const child = spawn(command[0]!, command.slice(1), { stdio: ["ignore", "pipe", "pipe"] });
    const log = join(this.logs, "server.log");
    appendFileSync(log, `--- serve started ${new Date().toISOString()} as ${unit.label}\n`);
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
    this.serving = unit;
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
    this.refuseAbandoned("the stop of serve");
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

  /** Commands of the run in progress (a unit's command, the port holder): none between scenarios. */
  get commandsRunning(): number { return this.running.size; }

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

/** The largest chunk of a message body in the search index in this run (`retrieval.maxChunkBytes`). */
export const MAX_CHUNK_BYTES = 1024;

/** The retention sweep's interval in this run (`retention.sweepIntervalMs`). */
export const RETENTION_SWEEP_MS = 2000;
