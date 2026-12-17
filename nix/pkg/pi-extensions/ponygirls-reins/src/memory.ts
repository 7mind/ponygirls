import type { SessionEntry } from "@earendil-works/pi-coding-agent";
import type { JournalSource } from "@ponygirls/pi-settings";
import type { Clock, Connection, Credentials, Events, Session, Transport } from "./bridge.ts";
import type { Access, Overrides, Preferences, SettingsContext } from "./settings.ts";
import type { TokenFile } from "./configuration.ts";
import type { RemoteAction } from "./activity.ts";

export class MemoryTokenFile implements TokenFile {
  readonly files = new Map<string, string>();
  readPrivate(path: string): string {
    const value = this.files.get(path);
    if (value === undefined) throw new Error("No such private file");
    return value;
  }
}

export class MemoryPreferences implements Preferences {
  private readonly records = new Map<string, Overrides>();
  read(path: string): Overrides { return this.records.get(path) ?? {}; }
  update(path: string, change: (saved: Overrides) => Overrides): void {
    this.records.set(path, Object.freeze({ ...change(this.read(path)) }));
  }
}

export class MemorySession implements Session, SettingsContext {
  sessionId = "local";
  cwd = "/project";
  trusted = true;
  active = true;
  idle = true;
  label = "";
  flags: Access = { inbox: false, prompts: false };
  readonly prompts: string[] = [];
  readonly activity: RemoteAction[] = [];
  readonly entries: SessionEntry[] = [];
  readonly sessionManager: JournalSource = {
    getSessionId: () => this.sessionId,
    getHeader: () => this.entries,
    getEntryCount: () => this.entries.length,
    getEntries: () => [...this.entries],
  };
  isProjectTrusted(): boolean { return this.trusted; }
  appendEntry(customType: string, data: unknown): void {
    this.entries.push({ type: "custom", customType, data, id: String(this.entries.length),
      parentId: this.entries.at(-1)?.id ?? null, timestamp: new Date(this.entries.length).toISOString() });
  }
  current(): boolean { return this.active; }
  access(): Access { return this.flags; }
  name(): string { return this.label; }
  isIdle(): boolean { return this.idle; }
  offer(text: string): void { this.prompts.push(text); this.idle = false; }
  record(action: RemoteAction): void { this.activity.push(action); }
}

export class MemoryClock implements Clock {
  private time = 0;
  private readonly callbacks = new Set<{ interval: number; due: number; fn: () => void }>();
  now(): number { return this.time; }
  timestamp(): string { return new Date(this.time).toISOString(); }
  every(interval: number, fn: () => void): () => void {
    const task = { interval, due: this.time + interval, fn };
    this.callbacks.add(task);
    return () => this.callbacks.delete(task);
  }
  advance(ms: number): void {
    const end = this.time + ms;
    for (;;) {
      const first = [...this.callbacks].sort((a, b) => a.due - b.due)[0];
      if (!first || first.due > end) break;
      this.time = first.due;
      first.due += first.interval;
      first.fn();
    }
    this.time = end;
  }
}

export class MemoryConnection implements Connection {
  readonly sent: string[] = [];
  readonly events: Events;
  private state: "connecting" | "open" | "closed" = "connecting";
  constructor(events: Events) { this.events = events; }
  accept(): void {
    if (this.state !== "connecting") throw new Error("Not connecting");
    this.state = "open";
    this.events.opened();
  }
  isOpen(): boolean { return this.state === "open"; }
  send(text: string): void {
    if (!this.isOpen()) throw new Error("Connection is not open");
    this.sent.push(text);
  }
  close(): void {
    if (this.state === "closed") return;
    this.state = "closed";
    this.events.disconnected();
  }
}

export class MemoryTransport implements Transport {
  readonly sockets: MemoryConnection[] = [];
  connect(_credentials: Credentials, events: Events): MemoryConnection {
    const socket = new MemoryConnection(events);
    this.sockets.push(socket);
    return socket;
  }
}
