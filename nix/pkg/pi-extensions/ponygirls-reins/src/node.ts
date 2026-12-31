import { createHash } from "node:crypto";
import { closeSync, constants, fstatSync, openSync, readSync } from "node:fs";
import { resolve, sep } from "node:path";
import { readJsonPreferences, withFileLock, writeJsonPreferences } from "@ponygirls/pi-settings";
import WebSocket from "ws";
import { projectDisplayName, resolveProject } from "../../ponygirls-inbox/src/project.ts";
import { inboxOpener, storageKey } from "../../ponygirls-inbox/src/backend.ts";
import { TIMING, type Clock, type Connection, type Credentials, type Events, type LocalProject, type Transport } from "./bridge.ts";
import type { TokenFile } from "./configuration.ts";
import { ProjectInbox } from "./inbox.ts";
import { MAX_FRAME_BYTES, PROTOCOL } from "./protocol.ts";
import { overrides, type Overrides, type Preferences } from "./settings.ts";

export class DiskPreferences implements Preferences {
  read(path: string): Overrides {
    try { return readJsonPreferences(path, () => ({}), value => overrides(value, false), "Reins settings"); }
    catch { throw new Error("Cannot read Reins settings"); }
  }
  update(path: string, change: (saved: Overrides) => Overrides): void {
    withFileLock(path, () => writeJsonPreferences(path, { version: 1, ...change(this.read(path)) }));
  }
}

const MAX_TOKEN_BYTES = 44;

export class DiskTokenFile implements TokenFile {
  readPrivate(path: string): string {
    const fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
    try {
      const stat = fstatSync(fd);
      if (!stat.isFile() || !process.geteuid || stat.uid !== process.geteuid() || (stat.mode & 0o077) !== 0 || stat.size > MAX_TOKEN_BYTES) {
        throw new Error("Reins requires a private token file");
      }
      const bytes = Buffer.alloc(MAX_TOKEN_BYTES + 1);
      const read = readSync(fd, bytes);
      if (read !== stat.size) throw new Error("Incomplete Reins token file read");
      return bytes.toString("utf8", 0, read);
    } finally { closeSync(fd); }
  }
}

/** A directory as its user writes it: below their home, from `~`. A home may be written with a separator at its
 * end; no home, or the root as one, shortens nothing. */
export function fromHome(directory: string, home: string): string {
  let end = home.length;
  while (end > 1 && home[end - 1] === sep) end--;
  const base = home.slice(0, end);
  if (base === "" || base === sep) return directory;
  return directory === base ? "~" : directory.startsWith(base + sep) ? "~" + directory.slice(base.length) : directory;
}

export function localProject(host: string, user: string, home: string, agentDir: string, cwd: string): LocalProject {
  const path = resolve(agentDir, "decisions", "questions.sqlite");
  const open = inboxOpener(process.env.PI_INBOX_POSTGRES_CONFIG);
  const identity = resolveProject(cwd);
  const key = (database: string) => createHash("sha256").update(JSON.stringify([host, path, identity, database])).digest("hex");
  let projectKey = key("");
  return {
    host, user, cwd: fromHome(cwd, home), project: projectDisplayName(identity), get projectKey() { return projectKey; },
    openInbox() {
      const store = open(path);
      try {
        projectKey = key(storageKey(store, path));
        return new ProjectInbox(store, identity);
      } catch (error) {
        store.close();
        throw error;
      }
    },
  };
}

export class SystemClock implements Clock {
  now(): number { return performance.now(); }
  timestamp(): string { return new Date().toISOString(); }
  every(ms: number, fn: () => void): () => void {
    const timer = setInterval(fn, ms).unref();
    return () => clearInterval(timer);
  }
}

const MAX_BUFFERED_BYTES = 2 * MAX_FRAME_BYTES;

export class WebSocketTransport implements Transport {
  connect(credentials: Credentials, events: Events): Connection {
    const socket = new WebSocket(credentials.url, PROTOCOL, {
      headers: { authorization: `Bearer ${credentials.token}` },
      followRedirects: false, perMessageDeflate: false, handshakeTimeout: TIMING.handshakeMs, maxPayload: MAX_FRAME_BYTES,
    });
    let closed = false;
    const isOpen = () => !closed && socket.readyState === WebSocket.OPEN;
    const close = () => {
      if (closed) return;
      closed = true;
      socket.terminate();
      events.disconnected();
    };
    socket.on("error", close);
    socket.on("close", close);
    socket.on("open", () => {
      if (socket.protocol !== PROTOCOL) { close(); return; }
      events.opened();
    });
    socket.on("ping", () => { if (isOpen()) events.ping(); });
    socket.on("message", (data, binary) => {
      if (!isOpen()) return;
      if (!binary || !Buffer.isBuffer(data)) {
        closed = true;
        socket.close(1003, "Expected binary UEBA");
        events.disconnected("protocol-error");
        return;
      }
      events.received(data);
    });
    return { isOpen, close, buffered: () => socket.bufferedAmount, send: data => {
      const bytes = data.byteLength;
      if (!isOpen() || bytes > MAX_FRAME_BYTES || socket.bufferedAmount + bytes > MAX_BUFFERED_BYTES) throw new Error("Reins transport unavailable");
      socket.send(data, { binary: true }, error => { if (error) close(); });
    } };
  }
}
