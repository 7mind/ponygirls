import { chmodSync, lstatSync, mkdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";

export type IdKind = "agent" | "run" | "message" | "join" | "background" | "goal" | "dispatch" | "review" | "episode" | "session" | "checkpoint" | "memory" | "packet" | "consent" | "critic";

/** A number is an address, not authority. The owning tool still validates the resolved object. */
export interface ModelIds {
  short(kind: IdKind, native: string): string;
  resolve(kind: IdKind, reference: string): string;
}

export class UnknownModelId extends Error {
  readonly code = "NOT_FOUND";

  constructor(kind: IdKind) {
    super(`NOT_FOUND: unknown ${kind} ID in this scope`);
  }
}

interface IdStore {
  number(owner: string, kind: IdKind, native: string): string;
  lookup(owner: string, kind: IdKind, reference: string): string | undefined;
}

function scope(store: IdStore, owner: string): ModelIds {
  if (!owner) throw new Error("Missing identifier owner");
  return {
    short(kind, native) {
      if (!native) throw new Error(`Missing ${kind} ID`);
      return store.number(owner, kind, native);
    },
    resolve(kind, reference) {
      if (typeof reference !== "string") throw new Error(`INVALID: expected a ${kind} ID string`);
      if (!/^\d+$/.test(reference)) return reference;
      const native = /^[1-9]\d*$/.test(reference) ? store.lookup(owner, kind, reference) : undefined;
      if (native === undefined) throw new UnknownModelId(kind);
      return native;
    },
  };
}

export class MemoryIdStore implements IdStore {
  private readonly names = new Map<string, string>();
  private readonly ids = new Map<string, { owner: string; kind: IdKind; native: string }>();

  scope(owner: string): ModelIds { return scope(this, owner); }

  number(owner: string, kind: IdKind, native: string): string {
    const key = JSON.stringify([owner, kind, native]);
    const found = this.names.get(key);
    if (found !== undefined) return found;
    const id = String(this.ids.size + 1);
    this.names.set(key, id);
    this.ids.set(id, { owner, kind, native });
    return id;
  }

  lookup(owner: string, kind: IdKind, reference: string): string | undefined {
    const row = this.ids.get(reference);
    return row && row.owner === owner && row.kind === kind ? row.native : undefined;
  }
}

const BUSY_TIMEOUT_MS = 5000;

class ProfileIdStore implements IdStore {
  private readonly directory: string;
  private connection: DatabaseSync | undefined;

  constructor(agentDirectory: string) {
    this.directory = resolve(agentDirectory, "model-ids");
  }

  // One connection for a synchronous presentation (potentially many IDs), none held across turns or reloads.
  private open(): DatabaseSync {
    if (this.connection) return this.connection;
    mkdirSync(this.directory, { recursive: true, mode: 0o700 });
    const dir = lstatSync(this.directory);
    if (!dir.isDirectory()) throw new Error("Model ID directory must not be a symlink");
    if (dir.mode & 0o077) chmodSync(this.directory, 0o700);
    const path = join(this.directory, "references.sqlite");
    const file = lstatSync(path, { throwIfNoEntry: false });
    if (file && !file.isFile()) throw new Error("Model ID database must be a regular file");
    const db = new DatabaseSync(path, { timeout: BUSY_TIMEOUT_MS });
    try {
      if (!file || file.mode & 0o077) chmodSync(path, 0o600);
      db.exec(`CREATE TABLE IF NOT EXISTS handles (
        number INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, kind TEXT NOT NULL, native TEXT NOT NULL,
        UNIQUE(owner, kind, native)
      ) STRICT`);
    } catch (error) {
      db.close();
      throw error;
    }
    this.connection = db;
    queueMicrotask(() => { this.connection = undefined; db.close(); });
    return db;
  }

  number(owner: string, kind: IdKind, native: string): string {
    const db = this.open();
    const find = db.prepare("SELECT CAST(number AS TEXT) AS id FROM handles WHERE owner=? AND kind=? AND native=?");
    const existing = find.get(owner, kind, native);
    if (existing) return existing.id as string;
    // Another Pi may have issued this exact reference between the read and the insert.
    db.prepare("INSERT INTO handles(owner,kind,native) VALUES(?,?,?) ON CONFLICT(owner,kind,native) DO NOTHING").run(owner, kind, native);
    return find.get(owner, kind, native)!.id as string;
  }

  lookup(owner: string, kind: IdKind, reference: string): string | undefined {
    const row = this.open().prepare("SELECT native FROM handles WHERE number=? AND owner=? AND kind=?")
      .get(reference, owner, kind);
    return row?.native as string | undefined;
  }
}

export function profileIds(agentDirectory: string, owner: string): ModelIds {
  return scope(new ProfileIdStore(agentDirectory), owner);
}

export const isUuid = (id: string): boolean => /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i.test(id);

/** Pi accepts numeric custom session IDs but reserves '#'. Preserve nonstandard imported names by escaping it. */
export function sessionIds(agentDirectory: string) {
  const ids = profileIds(agentDirectory, "pi-sessions");
  return {
    short(native: string): string {
      if (isUuid(native)) return `#${ids.short("session", native)}`;
      return native.startsWith("#") ? `#${native}` : native;
    },
    resolve(reference: string): string {
      if (/^#\d+$/.test(reference)) return ids.resolve("session", reference.slice(1));
      return reference.startsWith("##") ? reference.slice(1) : reference;
    },
  };
}
