import type { SessionEntry } from "@earendil-works/pi-coding-agent";
import type { JournalSource } from "@ponygirls/pi-settings";
import type { Clock, Connection, Credentials, Events, Session, Transport } from "./bridge.ts";
import type { Access, Overrides, Preferences, SettingsContext } from "./settings.ts";
import { TranscriptFeed, type Branch, type Spoken, type Tail } from "./transcript.ts";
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

/** A journal as pi keeps it: append-only entries, each under the leaf of its time, and a leaf that navigation can move. */
export class MemorySession implements Session, SettingsContext {
  sessionId = "local";
  cwd = "/project";
  trusted = true;
  active = true;
  idle = true;
  label = "";
  first = "";
  created: string | undefined = undefined;
  said: Spoken | null = null;
  flags: Access = { inbox: false, prompts: false };
  readonly prompts: string[] = [];
  readonly activity: RemoteAction[] = [];
  readonly entries: SessionEntry[] = [];
  leaf: string | null = null;
  readonly sessionManager: JournalSource & Branch = {
    getSessionId: () => this.sessionId,
    getHeader: () => this.entries,
    getEntryCount: () => this.entries.length,
    getEntries: () => [...this.entries],
    getLeafId: () => this.leaf,
    getEntry: id => this.entries.find(entry => entry.id === id),
  };
  isProjectTrusted(): boolean { return this.trusted; }
  /** Adds an entry under the leaf and moves the leaf to it. */
  append(entry: Record<string, unknown> & { type: SessionEntry["type"] }): string {
    const id = String(this.entries.length);
    // The journal holds what pi wrote, of any shape.
    this.entries.push({ timestamp: new Date(this.entries.length).toISOString(), ...entry, id, parentId: this.leaf } as SessionEntry);
    this.leaf = id;
    return id;
  }
  appendEntry(customType: string, data: unknown): void { this.append({ type: "custom", customType, data }); }
  say(role: "user" | "assistant", text: string): string {
    return this.append({ type: "message", message: { role, content: role === "user" ? text : [{ type: "text", text }] } });
  }
  tail(): Tail { return new TranscriptFeed(this.sessionManager); }
  current(): boolean { return this.active; }
  access(): Access { return this.flags; }
  name(): string { return this.label; }
  firstMessage(): string { return this.first; }
  startedAt(): string | undefined { return this.created; }
  spoken(): Spoken | null { return this.said; }
  /** As pi: a name is one line without space around it. */
  rename(name: string): string { this.label = name.replace(/[\r\n]+/g, " ").trim(); return this.label; }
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
  readonly sent: Uint8Array[] = [];
  readonly events: Events;
  private state: "connecting" | "open" | "closed" = "connecting";
  /** What a slow network has not taken yet. */
  pending = 0;
  constructor(events: Events) { this.events = events; }
  accept(): void {
    if (this.state !== "connecting") throw new Error("Not connecting");
    this.state = "open";
    this.events.opened();
  }
  isOpen(): boolean { return this.state === "open"; }
  buffered(): number { return this.pending; }
  send(data: Uint8Array): void {
    if (!this.isOpen()) throw new Error("Connection is not open");
    this.sent.push(data);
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
