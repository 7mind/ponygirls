// What the tests of the search index share: sessions with archives, a clock a test moves, an engine a test can
// watch and break, and one extension instance bound to a session as pi binds it.
import { createHash } from "node:crypto";
import { openSearchIndex } from "@ponygirls/pi-search";
import { registerContextArchiveWith } from "../index.ts";
import { ARCHIVE_TYPE, RECALL_TOOL, recallArchive } from "../src/archive.ts";
import { FILL_SLICE_MILLISECONDS, SYSTEM_SEARCH_PORTS } from "../src/search.ts";
import { assistant, eventBus, frozen, MemoryPreferences } from "./fixtures.mjs";

/** A deterministic stream of numbers (mulberry32). */
export class Random {
  #state;
  constructor(seed) { this.#state = seed >>> 0; }
  /** A whole number from 0 up to, not including, `bound`. */
  below(bound) {
    this.#state = (this.#state + 0x6d2b79f5) >>> 0;
    let mixed = this.#state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
  }
  pick(items) { return items[this.below(items.length)]; }
}

const units = (...codes) => codes.map((code) => String.fromCharCode(code));
/** Strings of one code point or one unpaired surrogate, by kind. */
const ALPHABETS = [
  [..."abcdeABCDE0123"],
  [..." .,:;-_/()[]{}<>=#"],
  // What JSON escapes: the quote, the backslash, the short escapes and other controls.
  ['"', "\\", "\b", "\f", "\n", "\r", "\t", ...units(0x0000, 0x0001, 0x001f, 0x007f, 0x2028)],
  [..."中文検索ΣσςЖдéİ"],
  ["😀", "🎯", "𐐀", "𠀀", "\u{10ffff}"],
  units(0xd800, 0xdbff, 0xdc00, 0xdfff),
];
/** Texts that many archives hold, some of them several times. */
export const PLANTED = ["needle", "Drawer 123", "HTTPServer", 'say "hi"\n', "tab\there", "🎯🎯", "\ud800X\udfff", "a\\nb", "ΟΔΟΣ", "xyz"];

export function generatedText(random, length) {
  const kinds = [random.pick(ALPHABETS), random.pick(ALPHABETS), random.pick(ALPHABETS)];
  let text = "";
  while (text.length < length) text += random.below(40) === 0 ? random.pick(PLANTED) : random.pick(random.pick(kinds));
  return text;
}

export const result = (...texts) => ({ role: "toolResult", toolName: "read", toolCallId: "r", isError: false, timestamp: 1,
  content: texts.map((text) => ({ type: "text", text })) });
/** An answer with a bash call and a write call: blocks 0 and 1. */
export const calls = (command, content) => assistant([
  { type: "toolCall", id: "b", name: "bash", arguments: { command } },
  { type: "toolCall", id: "w", name: "write", arguments: { path: "/fixture/file", content } },
]);
export const INPUT_FIELDS = [{ block: 0, field: "command" }, { block: 1, field: "content" }];
/** Appends the manifest of an entry as the extension writes it, and returns the digest. */
export function manifest(manager, entryId, selection = { kind: "result" }) {
  const sha256 = createHash("sha256").update(JSON.stringify(manager.getEntry(entryId).message)).digest("hex");
  manager.appendCustomEntry(ARCHIVE_TYPE, { version: 1, entryId, sha256, selection });
  return sha256;
}
export const archivedResult = (manager, ...texts) => { const id = manager.appendMessage(result(...texts)); manifest(manager, id); return id; };

/** What a call gave: its value, or the message of what it threw. */
export function outcome(run) {
  try { return { value: run() }; } catch (error) { return { error: String(error) }; }
}
/** That a `read` with a hit's coordinates returns the hit's excerpt. */
export function excerptRead(branch, { entryId, sha256, readOffset, readLimit }) {
  return JSON.parse(`"${recallArchive(branch, { action: "read", entryId, sha256, offset: readOffset, limit: readLimit }).payload}"`);
}

/**
 * A clock that a test moves. Each reading advances it by `step` milliseconds, so a slice of the filling, which reads
 * the clock once when it begins and once before each archive, indexes `archivesASlice(step)` archives; a step of 0
 * never ends a slice.
 */
export function steppingClock(step) {
  const clock = { time: 0, step, now: () => { const time = clock.time; clock.time += clock.step; return time; } };
  return clock;
}
export const archivesASlice = (step) => Math.ceil(FILL_SLICE_MILLISECONDS / step) - 1;

/**
 * The ports of the search with the real engine behind them. Every call of an index is counted in `calls`, by its
 * name; `openings` and `discarded` list the directories opened and removed. A test breaks the engine by setting
 * `failure`: a function from a call's name ("open" for an opening) to an error to throw, or to null.
 */
export function watchedPorts(clock) {
  const watch = { calls: {}, openings: [], discarded: [], failure: () => null, indices: [] };
  const breaking = (name) => { const error = watch.failure(name); if (error !== null) throw error; };
  const watchedIndex = (index) => new Proxy(index, { get(target, name) {
    const member = target[name];
    if (typeof member !== "function") return member;
    return (...args) => {
      watch.calls[name] = (watch.calls[name] ?? 0) + 1;
      breaking(name);
      return member.apply(target, args);
    };
  } });
  watch.ports = {
    open: (directory) => {
      watch.openings.push(directory);
      breaking("open");
      const index = SYSTEM_SEARCH_PORTS.open(directory);
      watch.indices.push(index);
      return watchedIndex(index);
    },
    discard: (directory) => { watch.discarded.push(directory); SYSTEM_SEARCH_PORTS.discard(directory); },
    now: clock.now,
  };
  watch.callCount = () => Object.values(watch.calls).reduce((sum, count) => sum + count, 0);
  return watch;
}

/** The number of documents in the index of a directory, read through a connection of the test's own. */
export function documentsIn(directory) {
  const index = openSearchIndex({ directory });
  try { return index.counts().documents; } finally { index.close(); }
}

/** One extension instance on a session manager, as pi binds it; context usage is far above the high watermark. */
export function instance(manager, ports) {
  const handlers = new Map(); const commands = new Map(); const tools = new Map();
  const notifications = []; let aborts = 0;
  let active = ["bash"];
  const pi = {
    on: (name, handler) => handlers.set(name, handler), registerCommand: (name, command) => commands.set(name, command),
    appendEntry: (type, data) => manager.appendCustomEntry(type, data),
    registerTool: (tool) => tools.set(tool.name, tool), getActiveTools: () => active, setActiveTools: (names) => { active = names; }, events: eventBus(),
  };
  const ctx = { cwd: "/fixture", isProjectTrusted: () => false, hasUI: false, sessionManager: manager, mode: "rpc", model: { contextWindow: 80000 }, signal: undefined,
    getContextUsage: () => ({ tokens: 79000, contextWindow: 80000 }), abort() { aborts++; }, ui: { notify: (message, level) => notifications.push({ message, level }), setWidget() {} } };
  registerContextArchiveWith(pi, new MemoryPreferences(), ports);
  handlers.get("session_start")({}, ctx);
  const boundary = (name) => handlers.get(name)({ entries: [], outcome: "completed", context: { contextEntries: manager.buildSessionProjection().entries } }, ctx);
  return {
    /** The two events of a request, on messages frozen with all they hold. */
    request: () => {
      const messages = frozen(structuredClone(manager.buildSessionProjection().messages));
      handlers.get("context")({ messages }, ctx);
      handlers.get("context_with_system")({ messages }, ctx);
    },
    turnEnd: () => boundary("turn_end"), beforeSettle: () => boundary("agent_before_settle"),
    command: (args) => commands.get("context-archive").handler(args, ctx),
    /** What the model gets from the tool: the details of an answer; a refusal rejects. */
    recall: async (params) => { const tool = tools.get(RECALL_TOOL); return (await tool.execute("call", tool.prepareArguments(params), undefined, undefined, ctx)).details; },
    status: async function () { await this.command("status"); return notifications.at(-1).message; },
    shutdown: () => handlers.get("session_shutdown")({}, ctx),
    notifications, aborts: () => aborts,
  };
}
