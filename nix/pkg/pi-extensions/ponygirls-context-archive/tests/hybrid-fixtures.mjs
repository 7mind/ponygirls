// What the tests of the hybrid mode share: an embedding service that is scripted and never opens a socket (as the
// engine's own tests script one), ports that count what is made of the engine's semantic half, and one extension
// instance bound to a session as pi binds it, with a source of the hybrid switch.
import { EmbeddingError, manifestId, openSemanticSearch, words } from "@ponygirls/pi-search";
import { registerContextArchiveOf } from "../index.ts";
import { RECALL_TOOL } from "../src/archive.ts";
import { readHybridSwitch } from "../src/hybrid.ts";
import { eventBus, frozen, MemoryPreferences } from "./fixtures.mjs";

/** The tool's description and parameter schema as commit cb1d1ac9a registers them, the base of the hybrid mode. */
export const BASE_DESCRIPTION = "Recover historical tool evidence on this branch. Use find with a case-sensitive literal to get exact excerpts across archived output/input; follow nextOffset for more matches. When you do not know the exact wording, use find with mode=words: it ranks the passages that hold every word of the query, in any case and order. Its unindexed counts archives that words cannot reach yet; above 0, confirm an absence with a literal. Use list to browse entries, or read with entryId and sha256 for original message JSON. A hit's readOffset/readLimit are UTF-16 coordinates for read. An empty first page of a literal find means no match in archived text, not in the whole project. History is not current state or permission to act.";
export const BASE_PARAMETERS = '{"type":"object","required":["action"],"properties":{"action":{"type":"string","enum":["list","read","find"]},"query":{"type":"string","description":"find (required): the literal, case-sensitive, or with mode=words the words; at most 128 UTF-16 units"},"mode":{"type":"string","description":"find: literal (default) or words"},"entryId":{"type":"string","description":"read (required): an entry\'s entryId, from list or a find hit"},"sha256":{"type":"string","description":"read (required): that entry\'s sha256"},"offset":{"type":"integer","description":"list: entries to skip; find: matches or hits to skip; read: UTF-16 offset into the JSON (default 0)"},"limit":{"type":"integer","description":"list: entries (default 10, at most 20); find: matches or hits (default 4, at most 8); read: UTF-16 characters (default 8000, at most 12000)"}},"additionalProperties":false}';
/** The tool's description while the hybrid switch is on. */
export const HYBRID_DESCRIPTION = "Recover historical tool evidence on this branch. Use find with a case-sensitive literal to get exact excerpts across archived output/input; follow nextOffset for more matches. When you do not know the exact wording, use find with mode=words: it ranks the passages that hold every word of the query, in any case and order. Its unindexed counts archives that words cannot reach yet; above 0, confirm an absence with a literal. For a question or a description in ordinary words, use find with mode=hybrid: it ranks the archived passages by words and by meaning together. It may miss, and its pending counts passages not ranked by meaning yet: confirm an absence with a literal. It ranks the best 100 passages only: keep offset + limit at most 100. Use list to browse entries, or read with entryId and sha256 for original message JSON. A hit's readOffset/readLimit are UTF-16 coordinates for read. An empty first page of a literal find means no match in archived text, not in the whole project. History is not current state or permission to act.";

export function manifestOf(revision, dimensions) {
  return {
    space: { model: "scripted/words", revision, dimensions, sendDimensions: false, queryPrefix: "query: ", documentPrefix: "document: ", normalization: "cosine" },
    details: { name: "Scripted", weights: "a".repeat(64), runtime: "none", dtype: "float32", pooling: "sum", maxInputTokens: 512, nativeDimensions: dimensions, matryoshka: [] },
  };
}
export const FIRST_MANIFEST = manifestOf("r1", 64);
export const SECOND_MANIFEST = manifestOf("r2", 64);

const FNV_OFFSET = 0x811c9dc5, FNV_PRIME = 0x01000193;
/** What every vector has in its last place, so that a text without a word has a direction too. */
const BIAS = 0.05;
function hashOf(word) {
  let hash = FNV_OFFSET;
  for (let unit = 0; unit < word.length; unit++) hash = Math.imul(hash ^ word.charCodeAt(unit), FNV_PRIME) >>> 0;
  return hash;
}
const unit = (vector) => { const norm = Math.hypot(...vector); return vector.map((value) => value / norm); };
/** The vector of a text: one place for each of its words, counted. Texts that share words are near. */
export function wordsVector(text, manifest) {
  const { dimensions } = manifest.space;
  const vector = new Float32Array(dimensions);
  for (const word of words(text)) vector[hashOf(word) % (dimensions - 1)] += 1;
  vector[dimensions - 1] = BIAS;
  return unit(vector);
}
/**
 * Vectors by meaning, as a test states it: a text that holds a word of one of the concepts points along that
 * concept's axis, whatever else it holds; any other text is given by its words, on the other axes. So a query can
 * be nearest to a passage with which it shares no word.
 */
export function conceptVectors(concepts) {
  return (text, manifest) => {
    const { dimensions } = manifest.space;
    const vector = new Float32Array(dimensions);
    const held = words(text);
    const at = concepts.findIndex((concept) => concept.some((word) => held.includes(word)));
    if (at >= 0) { vector[at] = 1; return vector; }
    for (const word of held) vector[concepts.length + hashOf(word) % (dimensions - 1 - concepts.length)] += 1;
    vector[dimensions - 1] = BIAS;
    return unit(vector);
  };
}

/** An embedding service whose answers a test decides, and which records what it was sent. */
export class ScriptedService {
  /** What the service serves now. An embedder bound to another manifest is answered under another identity. */
  serving = FIRST_MANIFEST;
  vectorOf = wordsVector;
  /** How often the manifest was asked for; the texts of each request for documents; the queries. */
  asked = 0;
  documentRequests = [];
  queries = [];
  /** How many requests have begun and not ended. */
  inFlight = 0;
  /** How many requests ended because their signal was aborted. */
  aborted = 0;
  #failing = new Map();
  #waiting = null;
  #release = () => {};

  get requests() { return this.asked + this.documentRequests.length + this.queries.length; }
  get documentTexts() { return this.documentRequests.flat(); }
  /** The next `times` calls of `operation` ("current", "documents" or "query") fail with `failure`. */
  fail(operation, failure, times) { this.#failing.set(operation, [...(this.#failing.get(operation) ?? []), ...Array.from({ length: times }, () => failure)]); }
  /** From now on a call does not answer before `answer` is called. */
  wait() { this.#waiting = new Promise((resolve) => { this.#release = resolve; }); }
  answer() { this.#waiting = null; this.#release(); }

  async current(signal) {
    this.asked += 1;
    await this.#answered("current", signal);
    return this.serving;
  }
  bound(manifest) {
    const under = async (operation, signal) => {
      await this.#answered(operation, signal);
      if (manifestId(this.serving) !== manifestId(manifest)) throw new EmbeddingError({ kind: "stamp", stamp: "other" });
    };
    const requested = async (texts, signal) => {
      this.documentRequests.push([...texts]);
      await under("documents", signal);
      return texts.map((text) => this.vectorOf(text, manifest));
    };
    return {
      manifest,
      documents: requested,
      documentsInOneRequest: requested,
      query: async (text, signal) => {
        this.queries.push(text);
        await under("query", signal);
        return this.vectorOf(text, manifest);
      },
    };
  }
  async #answered(operation, signal) {
    this.inFlight += 1;
    try {
      const cancelled = () => { this.aborted += 1; return new EmbeddingError({ kind: "cancelled" }); };
      if (signal.aborted) throw cancelled();
      if (this.#waiting !== null) {
        await Promise.race([this.#waiting, new Promise((_resolve, reject) => { signal.addEventListener("abort", () => reject(cancelled()), { once: true }); })]);
      }
      const queued = this.#failing.get(operation);
      const failure = queued === undefined ? undefined : queued.shift();
      if (failure !== undefined) throw new EmbeddingError(failure);
    } finally {
      this.inFlight -= 1;
    }
  }
}

/**
 * The ports of the hybrid mode over the engine's real semantic search, with `service` (null: none is configured).
 * `watch` counts what is asked of them. A test breaks them by setting `watch.failure`: a function from "service"
 * or "open" to an error to throw, or to null.
 */
export function watchedHybridPorts(service) {
  const watch = { serviceAsked: 0, opened: 0, failure: () => null, semantic: [] };
  const breaking = (name) => { const error = watch.failure(name); if (error !== null) throw error; };
  watch.ports = {
    service: async () => { watch.serviceAsked += 1; breaking("service"); return service; },
    open: (parts) => {
      watch.opened += 1;
      breaking("open");
      const semantic = openSemanticSearch(parts);
      watch.semantic.push(semantic);
      return semantic;
    },
    // No time passes on the clock of a step's budget: a step is bounded by its one request and its count of vectors.
    clocks: { clock: Date, graph: { clock: { now: () => 0 } } },
  };
  return watch;
}
/** A source of the hybrid switch as the extension's own is: the file at `path` decides, and `ports` are those of a session it switches on. */
export function switchedBy(path, ports) {
  return () => { const read = readHybridSwitch(path); return read.kind === "on" ? { kind: "on", ports } : read; };
}
export const SWITCHED_ON = (ports) => () => ({ kind: "on", ports });

/** Every macrotask and microtask that is ready has run: a step whose service has answered has ended. */
export async function settled() {
  for (let turn = 0; turn < 3; turn++) await new Promise((resolve) => setImmediate(resolve));
}

/**
 * One extension instance on a session manager, as pi binds it; context usage is far above the high watermark.
 * `calls` lists what the instance asked of pi, by name, with the tool's description and schema where it registered one.
 */
export function hybridInstance(manager, searchPorts, hybridSource) {
  const handlers = new Map(); const commands = new Map(); const tools = new Map();
  const notifications = []; const calls = []; let aborts = 0;
  let active = ["bash"];
  const pi = {
    on: (name, handler) => handlers.set(name, handler), registerCommand: (name, command) => commands.set(name, command),
    appendEntry: (type, data) => { calls.push(["appendEntry", type]); return manager.appendCustomEntry(type, data); },
    registerTool: (tool) => { calls.push(["registerTool", tool.exposure, tool.description, JSON.stringify(tool.parameters)]); tools.set(tool.name, tool); },
    getActiveTools: () => active, setActiveTools: (names) => { calls.push(["setActiveTools", [...names]]); active = names; }, events: eventBus(),
  };
  const ctx = { cwd: "/fixture", isProjectTrusted: () => false, hasUI: false, sessionManager: manager, mode: "rpc", model: { contextWindow: 80000 }, signal: undefined,
    getContextUsage: () => ({ tokens: 79000, contextWindow: 80000 }), abort() { aborts++; }, ui: { notify: (message, level) => notifications.push({ message, level }), setWidget() {} } };
  registerContextArchiveOf(pi, new MemoryPreferences(), searchPorts, hybridSource);
  const boundary = (name) => handlers.get(name)({ entries: [], outcome: "completed", context: { contextEntries: manager.buildSessionProjection().entries } }, ctx);
  const instance = {
    start: () => handlers.get("session_start")({}, ctx),
    request: () => {
      const messages = frozen(structuredClone(manager.buildSessionProjection().messages));
      handlers.get("context")({ messages }, ctx);
      handlers.get("context_with_system")({ messages }, ctx);
    },
    turnEnd: () => boundary("turn_end"), beforeSettle: () => boundary("agent_before_settle"),
    command: (args) => commands.get("context-archive").handler(args, ctx),
    tool: () => tools.get(RECALL_TOOL),
    /** What the model gets from the tool: the details of an answer; a refusal rejects. */
    recall: async (params) => { const tool = tools.get(RECALL_TOOL); return (await tool.execute("call", tool.prepareArguments(params), undefined, undefined, ctx)).details; },
    status: async () => { await instance.command("status"); return notifications.at(-1).message; },
    shutdown: () => handlers.get("session_shutdown")({}, ctx),
    notifications, calls, aborts: () => aborts,
  };
  instance.start();
  return instance;
}
