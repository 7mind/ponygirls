#!/usr/bin/env node
/**
 * Offline replay of real Pi sessions under variants of the context-archive policy. Protocol:
 * docs/drafts/20261204-2255-archive-replay-protocol.md. Run with Node 24.22+ (native TypeScript):
 *   PI_SDK_ROOT=/path/to/pi-monorepo node replay.mjs selftest ARCHIVE_TS
 *   PI_SDK_ROOT=/path/to/pi-monorepo node replay.mjs trace ARCHIVE_TS SESSION.jsonl TRACE.json
 *   node replay.mjs calibrate TRACE_DIR CALIBRATION.json
 *   PI_SDK_ROOT=... node replay.mjs verify ARCHIVE_TS SESSION.jsonl TRACE.json CALIBRATION.json OUT.json
 *   PI_SDK_ROOT=... node replay.mjs sim ARCHIVE_TS SESSION.jsonl TRACE.json CALIBRATION.json OUT.json [POLICIES|all] [SCALES]
 *   node replay.mjs batches TRACE_DIR CALIBRATION.json [SINCE|- [SIM_DIR [VERIFY_DIR [POLICY]]]]
 *       the sessions' own batches, before and from an instant, beside their replay under the old bound on targets
 *   node replay.mjs report SIM_DIR VERIFY_DIR CALIBRATION.json TRACE_DIR
 *   node replay.mjs sensitivity GRID_DIR LABEL=DIR ...
 * Diagnostics over one session: `follow ARCHIVE_TS SESSION TRACE CALIBRATION POLICY` (a cell's compactions beside the
 * session's), `overflows ARCHIVE_TS SESSION TRACE CALIBRATION POLICIES` (every compaction by overflow with what Pi saw).
 * ARCHIVE_TS is ponygirls-context-archive/src/archive.ts; its planner runs unchanged, only its policy object varies.
 * Reads session files, writes numbers, entry ids and model names; never message text. No model, no network.
 */
import assert from 'node:assert/strict';
import { createReadStream, mkdtempSync, readFileSync, readdirSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { pathToFileURL } from 'node:url';

/** Pi's compaction settings on the host the sessions ran on (settings.json). */
export const COMPACTION_SETTINGS = { enabled: true, reserveTokens: 100000, keepRecentTokens: 20000 };
const SHIPPED_MIN_CHARS = 4096, HIGH = 0.7;
/**
 * The grid: size minimum of the classes already archived, and entries per batch. The first is the policy the sessions
 * of the replay ran under (the extension's default until 5 December 2026) and the cell every other is compared with.
 */
export const POLICIES = [4096, 2048, 1024].flatMap((minPayloadChars) => [16, 32, 64, 256].map((maxTargets) => ({ name: `${minPayloadChars}/${maxTargets}`, minPayloadChars, maxTargets })));

export async function load(archiveArg) {
  if (!process.env.PI_SDK_ROOT || !archiveArg || basename(archiveArg) !== 'archive.ts') throw Error('Set PI_SDK_ROOT and pass ponygirls-context-archive/src/archive.ts');
  const root = realpathSync(process.env.PI_SDK_ROOT), archiveURL = pathToFileURL(realpathSync(archiveArg)).href;
  const costURL = pathToFileURL(join(root, 'dist/core/compaction/compaction.js')).href;
  // archive.ts imports one value from Pi (estimateTokens); bind it to this SDK without linking node_modules.
  registerHooks({ resolve(specifier, ctx, next) {
    if (ctx.parentURL === archiveURL && specifier === '@earendil-works/pi-coding-agent') return { url: costURL, shortCircuit: true };
    return next(specifier, ctx);
  } });
  const [session, cost, archive, transcript] = await Promise.all([import(pathToFileURL(join(root, 'dist/core/session-manager.js')).href), import(costURL), import(archiveURL),
    import(pathToFileURL(join(root, 'node_modules/@earendil-works/pi-ai/dist/utils/transcript.js')).href)]);
  const estimates = new WeakMap(), sizes = new WeakMap();
  const estimate = (message) => { let value = estimates.get(message); if (value === undefined) { value = cost.estimateTokens(message); estimates.set(message, value); } return value; };
  /** Length of a message's serialized content: what the planner compares with its size minimum. */
  const contentChars = (message) => { let value = sizes.get(message); if (value === undefined) { value = JSON.stringify(message.content).length; sizes.set(message, value); } return value; };
  return { SessionManager: session.SessionManager, buildSessionProjection: session.buildSessionProjection, estimate, contentChars, estimateTokens: cost.estimateTokens,
    estimateProjectedContextTokens: cost.estimateProjectedContextTokens, calculateContextTokens: cost.calculateContextTokens, prepareCompaction: cost.prepareCompaction,
    currentSystem: transcript.getCurrentSystemMessage, archive, sdkVersion: JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version };
}

/**
 * The lines of a file, split at line feeds only, as Pi splits a session file. `node:readline` also breaks a line at
 * U+2028 and U+2029, which JSON leaves unescaped inside a string.
 */
async function* linesOf(file) {
  let pending = [];
  for await (const chunk of createReadStream(file)) {
    let from = 0;
    for (let at = chunk.indexOf(10, from); at !== -1; at = chunk.indexOf(10, from)) {
      pending.push(chunk.subarray(from, at));
      yield Buffer.concat(pending).toString('utf8');
      pending = []; from = at + 1;
    }
    if (from < chunk.length) pending.push(chunk.subarray(from));
  }
  if (pending.length > 0) yield Buffer.concat(pending).toString('utf8');
}

/** The entries of a session file's final branch, root first. */
export async function readPath(file) {
  const entries = [];
  for await (const line of linesOf(file)) {
    if (!line.trim()) continue;
    const entry = JSON.parse(line);
    if (entry.type !== 'session') entries.push(entry);
  }
  const byId = new Map(entries.map((entry) => [entry.id, entry]));
  const path = [];
  for (let entry = entries[entries.length - 1]; entry; entry = entry.parentId ? byId.get(entry.parentId) : undefined) path.push(entry);
  return path.reverse();
}

/** Which release factor a result of this serialized size takes: below 2,048 characters, below 4,096, or the shipped class. */
const archiveClass = (chars) => chars < 2048 ? 1 : chars < SHIPPED_MIN_CHARS ? 2 : 3;
const thinkingChars = new WeakMap();
/** A message's readable thinking in Pi's estimate (characters / 4). */
const thinkingEstimate = (message) => {
  let value = thinkingChars.get(message);
  if (value === undefined) { value = message.content.reduce((n, part) => n + (part.type === 'thinking' ? part.thinking.length : 0), 0) / 4; thinkingChars.set(message, value); }
  return value;
};
/** Tokens of thinking in a response: its output less what its visible text and tool calls account for. */
export const thinkingTokens = (assistant, visible) => assistant.valid ? Math.max(0, Math.round(assistant.out - (visible[0] * assistant.own[1] + visible[1] * assistant.own[2]) / 4)) : 0;
const validUsage = (sdk, message) => message.role === 'assistant' && message.stopReason !== 'aborted' && message.stopReason !== 'error' && message.usage && sdk.calculateContextTokens(message.usage) > 0;

/**
 * One branch, held from the first entry its context still needs: the entries from the first one a compaction kept,
 * each linked to the one before it, so that Pi's own projection, estimate and compaction preparation run over it as
 * over the whole branch.
 */
export class World {
  constructor(sdk) { this.sdk = sdk; this.seg = []; this.byId = new Map(); this.version = 0; this.cached = null; this.system = null; this.ledger = new sdk.archive.ArchiveLedger(); }
  append(entry) {
    const linked = { ...entry, parentId: this.seg.length === 0 ? null : this.seg[this.seg.length - 1].id };
    this.seg.push(linked); this.byId.set(linked.id, linked); this.version++;
    return linked;
  }
  has(id) { return this.byId.has(id); }
  projection() {
    if (this.cached === null || this.cached.version !== this.version) {
      const projection = this.seg.length === 0 ? { entries: [], messages: [] } : this.sdk.buildSessionProjection(this.seg, this.seg[this.seg.length - 1].id, this.byId);
      this.cached = { version: this.version, projection, estimate: null, measure: null };
    }
    return this.cached.projection;
  }
  /** Pi's context estimate of the persisted branch: the last provider usage plus what follows it, or the character estimate once an edit or a compaction is later than that usage. */
  piEstimate() {
    const projection = this.projection();
    this.cached.estimate ??= this.seg.length === 0 ? { tokens: 0, lastUsageIndex: null } : this.sdk.estimateProjectedContextTokens(projection, this.seg);
    return this.cached.estimate;
  }
  /** What ctx.getContextUsage() gives the extension: null after a compaction until an assistant with usage follows it. */
  usageForArchive() {
    let compactionAt = -1;
    for (let i = this.seg.length - 1; i >= 0; i--) if (this.seg[i].type === 'compaction') { compactionAt = i; break; }
    if (compactionAt >= 0) {
      const projected = new Set(this.projection().entries.filter((p) => p.messages.some((m) => validUsage(this.sdk, m))).map((p) => p.sourceEntry.id));
      if (!this.seg.slice(compactionAt + 1).some((entry) => projected.has(entry.id))) return null;
    }
    return this.piEstimate().tokens;
  }
  /**
   * In Pi's character estimate: `sum`, what the model would be sent (the current prompt and every other message as
   * projected); `gross`, the same with every edit undone; `archived`, the difference by what was edited (tool-call
   * arguments, results below 2,048 characters, results below 4,096, everything else); `thinking`, the readable
   * thinking text in it.
   */
  measure() {
    const projection = this.projection();
    if (this.cached.measure === null) {
      const { sdk } = this, systems = projection.messages.filter((message) => message.role === 'system');
      if (this.system === null || this.system.of.length !== systems.length || this.system.of.some((message, i) => message !== systems[i])) {
        const current = sdk.currentSystem(projection.messages);
        this.system = { of: systems, tokens: current ? sdk.estimateTokens(current) : 0 };
      }
      let sum = this.system.tokens, gross = sum, thinking = 0;
      const archived = [0, 0, 0, 0];
      for (const p of projection.entries) {
        const source = p.sourceEntry;
        let mine = 0;
        for (const message of p.messages) if (message.role !== 'system') mine += sdk.estimate(message);
        sum += mine;
        if (source.type === 'message' && source.message.role === 'assistant' && p.messages.length > 0) thinking += thinkingEstimate(source.message);
        if (source.type !== 'message' || source.message.role === 'system' || (p.messages.length === 1 && p.messages[0] === source.message)) { gross += mine; continue; }
        const original = sdk.estimate(source.message), role = source.message.role;
        gross += original;
        archived[role === 'assistant' ? 0 : role !== 'toolResult' ? 3 : archiveClass(sdk.contentChars(source.message))] += original - mine;
      }
      this.cached.measure = { sum, gross, archived, thinking };
    }
    return this.cached.measure;
  }
  /**
   * Applies a compaction entry: the segment restarts at the entry it keeps first. A manifest or an edit of an entry that
   * left stays as an inert entry under its id, so that positions, and a cut that fell on it, remain what they were.
   */
  compact(entry) {
    const from = this.seg.findIndex((candidate) => candidate.id === entry.firstKeptEntryId);
    const kept = from >= 0 ? this.seg.slice(from) : [];
    const ids = new Set(kept.map((candidate) => candidate.id));
    const isManifest = (candidate) => candidate.type === 'custom' && candidate.customType === this.sdk.archive.ARCHIVE_TYPE;
    const left = (candidate) => (isManifest(candidate) && !ids.has(candidate.data.entryId)) || (candidate.type === 'context_edit' && !ids.has(candidate.targetId));
    this.seg = []; this.byId = new Map(); this.ledger = new this.sdk.archive.ArchiveLedger();
    for (const candidate of kept) this.append(left(candidate) ? { type: 'custom', customType: 'replay.left-context', id: candidate.id, timestamp: candidate.timestamp } : candidate);
    return this.append(entry);
  }
  /** The first entry at or after `id` that the model is sent: where a cut at `id` begins in the context. */
  firstVisibleFrom(id) {
    const from = this.seg.findIndex((candidate) => candidate.id === id);
    const found = from < 0 ? undefined : this.seg.slice(from).find((candidate) => candidate.type === 'message' || candidate.type === 'custom_message' || candidate.type === 'branch_summary');
    return found?.id ?? null;
  }
}

/** What each entry of a session's final branch is to the replay. */
export function classify(sdk, path) {
  const manifested = new Set();
  return path.map((entry) => {
    if (entry.type === 'custom' && entry.customType === sdk.archive.ARCHIVE_TYPE) { manifested.add(entry.data?.entryId); return 'manifest'; }
    if (entry.type === 'context_edit') return manifested.has(entry.targetId) ? 'archiveEdit' : 'edit';
    if (entry.type === 'compaction') return 'compaction';
    if (entry.type === 'message') return entry.message.role === 'assistant' ? 'assistant' : entry.message.role === 'toolResult' ? 'toolResult' : 'message';
    return 'other';
  });
}
const isMessageKind = (kind) => kind === 'assistant' || kind === 'message' || kind === 'toolResult';

/** The archive batch that follows position `from` before any message or compaction: ids of its manifests, in order. */
function batchAfter(path, kinds, from) {
  const ids = [];
  let end = from;
  for (let i = from; i < path.length && !isMessageKind(kinds[i]) && kinds[i] !== 'compaction'; i++) {
    if (kinds[i] === 'manifest') ids.push(path[i].data.entryId);
    if (kinds[i] === 'manifest' || kinds[i] === 'archiveEdit') end = i + 1;
  }
  return { ids, end };
}
const pendingCalls = (message) => new Set(message.content.filter((part) => part.type === 'toolCall').map((part) => part.id));
const completed = (message) => message.stopReason !== 'error' && message.stopReason !== 'aborted';

// ---------------------------------------------------------------------------------------------------------------
// Pass 1: what the real session did, with Pi's estimates rebuilt at every point where Pi or the extension decided.
const CONTENT = ['thinking', 'text', 'arguments', 'result <1,024', 'result 1,024-2,047', 'result 2,048-4,095', 'result 4,096+', 'images', 'other messages'];
const textChars = (content) => typeof content === 'string' ? content.length : content.reduce((n, part) => n + (part.type === 'text' ? (part.text ?? '').length : 0), 0);

export function trace(sdk, path) {
  const kinds = classify(sdk, path), world = new World(sdk);
  const models = [], modelIndex = new Map();
  const modelOf = (message) => { const name = `${message.provider}/${message.model}`; if (!modelIndex.has(name)) { modelIndex.set(name, models.length); models.push(name); } return modelIndex.get(name); };
  const turns = [], compactions = [], assistants = [];
  let open = null, model = -1, arrived = new Array(CONTENT.length).fill(0);
  const endTurn = (at, ok) => {
    // `at`: index of the entry that follows the turn's last message. The archive's batch, if it made one, follows there.
    const estimate = world.piEstimate(), real = batchAfter(path, kinds, at), wanted = new Set(real.ids), saving = [0, 0];
    for (let i = at; i < real.end; i++) {
      if (kinds[i] !== 'archiveEdit' || !wanted.has(path[i].targetId) || path[i].replacement === null) continue;
      const source = world.byId.get(path[i].targetId);
      if (source?.type === 'message') saving[source.message.role === 'assistant' ? 0 : 1] += sdk.estimate(source.message) - sdk.estimateTokens({ ...source.message, content: path[i].replacement.content });
    }
    // What a provider reads again uncached after the session's own batch: the context from the first entry it changed to its end.
    const edits = path.slice(at, real.end).filter((entry, n) => kinds[at + n] === 'archiveEdit' && wanted.has(entry.targetId) && entry.replacement !== null && world.byId.get(entry.targetId)?.type === 'message');
    const reread = edits.length === 0 ? 0 : batchOf(sdk, world, edits).rest;
    turns.push({ a: open.at, end: at, ok: ok && open.ok, model: open.model, usage: world.usageForArchive(), usageBased: estimate.lastUsageIndex !== null, batch: real.ids.length, saving, reread, ts: path[open.at].timestamp });
    open = null;
  };
  for (let i = 0; i < path.length; i++) {
    const entry = path[i], kind = kinds[i];
    // A turn is over when each of its calls has a result; anything else that opens before that leaves it incomplete.
    if (open !== null && (kind === 'assistant' || kind === 'message' || kind === 'compaction')) endTurn(i, false);
    if (kind === 'compaction') {
      const estimate = world.seg.length === 0 ? null : world.piEstimate();
      compactions.push({ at: i, model, tokensBefore: entry.tokensBefore, estimate: estimate?.tokens ?? null, usageBased: estimate ? estimate.lastUsageIndex !== null : null,
        keptFound: world.has(entry.firstKeptEntryId), summaryChars: (entry.summary ?? '').length, ts: entry.timestamp });
      world.compact(entry);
      arrived = null;
      continue;
    }
    if (kind === 'assistant') {
      // What Pi's check before this request saw.
      const before = world.seg.length === 0 ? { tokens: 0, lastUsageIndex: null } : world.piEstimate();
      model = modelOf(entry.message);
      world.append(entry);
      const own = [0, 0, 0];
      for (const part of entry.message.content) {
        if (part.type === 'thinking') own[0] += part.thinking.length;
        else if (part.type === 'text') own[1] += part.text.length;
        else if (part.type === 'toolCall') own[2] += part.name.length + JSON.stringify(part.arguments).length;
      }
      if (arrived !== null) for (let c = 0; c < 3; c++) arrived[c] += own[c];
      const valid = validUsage(sdk, entry.message), measure = world.measure();
      assistants.push({ at: i, model, valid, usage: valid ? sdk.calculateContextTokens(entry.message.usage) : 0, sum: measure.sum, gross: measure.gross, arch: measure.archived, thinking: measure.thinking,
        seen: before.tokens, seenUsage: before.lastUsageIndex !== null, arrived, own, out: valid ? entry.message.usage.output ?? 0 : 0, ts: entry.timestamp });
      arrived = new Array(CONTENT.length).fill(0);
      open = { at: i, ok: completed(entry.message), model, pending: pendingCalls(entry.message) };
      if (open.pending.size === 0) endTurn(i + 1, true);
      continue;
    }
    world.append(entry);
    if (arrived !== null && kind === 'toolResult') {
      const size = sdk.contentChars(entry.message);
      arrived[size < 1024 ? 3 : size < 2048 ? 4 : size < 4096 ? 5 : 6] += textChars(entry.message.content);
      arrived[7] += entry.message.content.filter((part) => part.type === 'image').length;
    } else if (arrived !== null && (kind === 'message' || entry.type === 'custom_message')) arrived[8] += textChars((entry.type === 'message' ? entry.message.content : entry.content) ?? '');
    if (kind === 'toolResult' && open !== null && open.pending.delete(entry.message.toolCallId) && open.pending.size === 0) endTurn(i + 1, true);
  }
  if (open !== null) endTurn(path.length, false);
  return { pathLength: path.length, models, turns, compactions, assistants };
}

// ---------------------------------------------------------------------------------------------------------------
// Calibration: what the sessions themselves say about windows, thresholds and provider tokens per estimated token.
const family = (model) => /claude/i.test(model ?? '') ? 'claude' : 'gpt';
const GPT_WINDOWS = [272000, 500000, 872000, 1000000], CLAUDE_WINDOW = 1000000, CLAUDE_COMPACT_AT = 750000;
const CHECK_TOLERANCE = 6000, OVERSHOOT_LIMIT = 50000;
const largest = (windows, fits) => { const found = windows.filter(fits); return found.length > 0 ? found[found.length - 1] : null; };

/**
 * What the session shows of the limits in force, per stretch of its stream: the context window (from the usage at which
 * the archive fired and at which Pi compacted), the level above which Pi compacted (`configured`), and the highest level
 * Pi saw before a request without compacting (`threshold`, where that is higher: Pi pauses automatic compaction after a
 * failed attempt, and earlier versions checked less often).
 */
export function regimesOf(traceData) {
  const runs = [];
  let from = 0;
  for (const compaction of traceData.compactions) { runs.push({ from, to: compaction.at, compaction }); from = compaction.at + 1; }
  runs.push({ from, to: traceData.pathLength, compaction: null });
  let t = 0, a = 0;
  for (const run of runs) {
    run.turns = []; run.requests = [];
    while (t < traceData.turns.length && traceData.turns[t].a < run.to) run.turns.push(traceData.turns[t++]);
    while (a < traceData.assistants.length && traceData.assistants[a].at < run.to) run.requests.push(traceData.assistants[a++]);
    const counts = new Map();
    for (const request of run.requests) counts.set(request.model, (counts.get(request.model) ?? 0) + 1);
    const modelIndex = [...counts.entries()].sort((x, y) => y[1] - x[1])[0]?.[0] ?? run.compaction?.model ?? -1;
    run.model = modelIndex >= 0 ? traceData.models[modelIndex] : null;
    run.family = family(run.model);
    run.floor = run.turns.reduce((floor, turn) => turn.batch > 0 && turn.usage !== null ? Math.min(floor, turn.usage) : floor, Infinity);
    const before = run.compaction?.tokensBefore;
    run.atEnd = run.family === 'claude' || before === undefined ? null
      : largest(GPT_WINDOWS, (window) => { const c = window - COMPACTION_SETTINGS.reserveTokens; return before > c && before - c <= OVERSHOOT_LIMIT; });
  }
  for (let i = 0; i < runs.length; i++) {
    const run = runs[i];
    if (run.family === 'claude') { run.window = CLAUDE_WINDOW; run.windowFrom = 'model'; continue; }
    const fits = (window) => window !== null && HIGH * window <= run.floor;
    const near = (step) => { for (let j = i + step; j >= 0 && j < runs.length; j += step) if (runs[j].family === 'gpt' && (step < 0 ? runs[j].window : runs[j].atEnd) != null) return step < 0 ? runs[j].atEnd ?? runs[j].window : runs[j].atEnd; return null; };
    if (run.atEnd !== null && fits(run.atEnd)) { run.window = run.atEnd; run.windowFrom = 'compaction'; continue; }
    const earlier = near(-1), later = near(1);
    if (run.atEnd !== null) { run.window = largest(GPT_WINDOWS, fits); run.windowFrom = 'batches'; continue; } // The window grew inside this run: see below.
    if (fits(earlier)) { run.window = earlier; run.windowFrom = 'neighbour'; }
    else if (run.floor !== Infinity) { run.window = largest(GPT_WINDOWS, fits); run.windowFrom = 'batches'; }
    else { run.window = earlier ?? later ?? 872000; run.windowFrom = earlier ?? later ? 'neighbour' : 'default'; }
  }
  // Every batch lies at or above the trigger of its run's window. One below it means a context window or a trigger
  // that these tools do not know, and every figure read with the wrong one would be wrong.
  for (const run of runs) if (run.floor !== Infinity && (run.window === null || HIGH * run.window > run.floor))
    throw Error(`${traceData.file ?? 'A session'} has a batch at ${run.floor} tokens under ${run.model}: below the ${100 * HIGH}% trigger of ${run.family === 'claude' ? `the window of ${CLAUDE_WINDOW}` : `every window of ${GPT_WINDOWS.join(', ')}`} that these tools know for it`);
  const parts = [], compactions = [];
  let compactAt = false;
  for (const run of runs) {
    // A window that grew inside the run: the compaction came at the threshold of a larger one than the archive's batches show.
    const mine = [{ from: run.from, window: run.window }];
    if (run.atEnd !== null && run.atEnd > run.window) {
      const lastOld = run.turns.findLast((turn) => turn.batch > 0 && turn.usage !== null && turn.usage < HIGH * run.atEnd);
      mine.push({ from: lastOld.end, window: run.atEnd });
    }
    mine.forEach((part, n) => {
      part.to = n + 1 < mine.length ? mine[n + 1].from : run.to;
      const requests = run.requests.filter((request) => request.at >= part.from && request.at < part.to);
      part.maxSeen = requests.reduce((max, request) => Math.max(max, request.seen), 0);
      let configured = part.window - COMPACTION_SETTINGS.reserveTokens;
      if (run.family === 'claude') {
        // A lower level for Claude was in force in a few late runs: they compacted between it and the window's own level without having been above it before.
        const before = run.compaction?.tokensBefore;
        if (before !== undefined && before > CLAUDE_COMPACT_AT && before <= configured && part.maxSeen <= CLAUDE_COMPACT_AT + CHECK_TOLERANCE && before - CLAUDE_COMPACT_AT <= CHECK_TOLERANCE) compactAt = true;
        else if (part.maxSeen > CLAUDE_COMPACT_AT + CHECK_TOLERANCE) compactAt = false;
        if (compactAt) configured = CLAUDE_COMPACT_AT;
      }
      parts.push({ from: part.from, to: part.to, model: run.model, family: run.family, window: part.window, windowFrom: n === 0 ? run.windowFrom : 'compaction', high: HIGH * part.window,
        configured, threshold: Math.max(configured, part.maxSeen), maxSeen: part.maxSeen, requests: requests.length, batches: run.turns.filter((turn) => turn.a >= part.from && turn.a < part.to && turn.batch > 0).length });
    });
    if (run.compaction) {
      const last = parts[parts.length - 1];
      compactions.push({ at: run.compaction.at, tokensBefore: run.compaction.tokensBefore, kind: run.compaction.tokensBefore > last.configured ? 'threshold' : 'other', configured: last.configured, window: last.window, family: run.family });
    }
  }
  const firstBatch = traceData.turns.find((turn) => turn.batch > 0);
  return { activeFrom: firstBatch ? firstBatch.a : null, parts, compactions };
}
/** The stretch of the stream an index lies in. */
const partFinder = (regimes) => (index) => { let lo = 0, hi = regimes.parts.length - 1; while (lo < hi) { const mid = (lo + hi) >> 1; if (regimes.parts[mid].to <= index) lo = mid + 1; else hi = mid; } return regimes.parts[lo]; };

const median = (values) => { const sorted = [...values].sort((x, y) => x - y); return sorted[Math.floor(sorted.length / 2)]; };
/** Least squares with an intercept, once more without the rows whose residual is beyond four standard deviations. */
function leastSquares(rows, width) {
  const solve = (subset) => {
    const n = width + 1, m = Array.from({ length: n }, () => new Array(n + 1).fill(0));
    for (const { x, y } of subset) { const v = [1, ...x]; for (let i = 0; i < n; i++) { for (let j = 0; j < n; j++) m[i][j] += v[i] * v[j]; m[i][n] += v[i] * y; } }
    for (let i = 0; i < n; i++) m[i][i] += 1e-9 * (m[i][i] + 1);
    for (let c = 0; c < n; c++) {
      let pivot = c; for (let r = c + 1; r < n; r++) if (Math.abs(m[r][c]) > Math.abs(m[pivot][c])) pivot = r;
      [m[c], m[pivot]] = [m[pivot], m[c]];
      for (let r = 0; r < n; r++) if (r !== c) { const f = m[r][c] / m[c][c]; for (let j = c; j <= n; j++) m[r][j] -= f * m[c][j]; }
    }
    return m.map((row, i) => row[n] / row[i]);
  };
  const residual = (beta, { x, y }) => y - beta[0] - x.reduce((s, value, i) => s + beta[i + 1] * value, 0);
  let beta = solve(rows);
  const sigma = Math.sqrt(rows.reduce((s, row) => s + residual(beta, row) ** 2, 0) / rows.length);
  const kept = rows.filter((row) => Math.abs(residual(beta, row)) <= 4 * sigma);
  beta = solve(kept);
  const total = kept.reduce((s, row) => s + row.y, 0) / kept.length;
  const r2 = 1 - kept.reduce((s, row) => s + residual(beta, row) ** 2, 0) / kept.reduce((s, row) => s + (row.y - total) ** 2, 0);
  return { beta, rows: kept.length, dropped: rows.length - kept.length, r2 };
}

/**
 * What a provider counts, per model, from the sessions' own usage figures.
 *  - `visible`: output tokens per estimated token of a response's text and of its tool calls; the rest of the output is thinking.
 *  - `release`: tokens per estimated token of content by archive class (arguments, results below 2,048 characters, results
 *    below 4,096, larger results), taken from what content of that class adds to the count when it arrives.
 *  - `growth`: the same for content in general, thinking apart.
 *  - `theta`: the share of the thinking produced since the previous batch or compaction that leaves the count at a
 *    batch. Providers bind preserved reasoning to the history before it and drop it when that history is edited.
 * One regression per model of the change in usage between two requests on what arrived between them, on what a
 * batch released and on the thinking that was alive at the batch.
 */
const MIN_PAIRS = 3000;
export function kappaOf(traces) {
  const byModel = new Map();
  const slot = (model) => { if (!byModel.has(model)) byModel.set(model, { outputs: [], pairs: [] }); return byModel.get(model); };
  for (const traceData of traces) for (const a of traceData.assistants) if (a.valid) slot(traceData.models[a.model]).outputs.push({ y: a.out, x: a.own.map((chars) => chars / 4) });
  const pooledOutputs = { claude: [], gpt: [] };
  for (const [model, data] of byModel) pooledOutputs[family(model)].push(...data.outputs);
  const visibleFrom = (rows) => rows.length >= 2000 ? leastSquares(rows, 3).beta.slice(2, 4) : null;
  const familyVisible = Object.fromEntries(Object.entries(pooledOutputs).map(([name, rows]) => [name, visibleFrom(rows)]));
  const visible = new Map([...byModel].map(([model, data]) => [model, visibleFrom(data.outputs) ?? familyVisible[family(model)] ?? [1, 1]]));
  for (const traceData of traces) {
    const compactions = traceData.compactions.map((c) => c.at), turnOf = new Map(traceData.turns.map((turn) => [turn.a, turn]));
    let cycle = 0, alive = 0;
    for (let k = 0; k + 1 < traceData.assistants.length; k++) {
      const a = traceData.assistants[k], b = traceData.assistants[k + 1], model = traceData.models[a.model];
      while (cycle < compactions.length && compactions[cycle] < a.at) { cycle++; alive = 0; }
      alive += thinkingTokens(a, visible.get(model));
      const turn = turnOf.get(a.at), batch = turn !== undefined && turn.batch > 0, dropped = batch ? alive : 0;
      if (batch) alive = 0;
      if (!a.valid || !b.valid || a.model !== b.model || b.arrived === null || (cycle < compactions.length && compactions[cycle] < b.at)) continue;
      slot(model).pairs.push({ delta: b.usage - a.usage, arrived: b.arrived, release: batch ? turn.saving : [0, 0], dropped });
    }
  }
  const estimated = (arrived) => arrived.map((chars, i) => i === 7 ? chars * 1200 : chars / 4);
  const measure = (rows) => {
    const batches = rows.filter((row) => row.release[0] + row.release[1] > 0).length;
    if (rows.length < MIN_PAIRS) return { pairs: rows.length, batches, fit: null };
    const width = CONTENT.length + 3, result = leastSquares(rows.map((row) => ({ y: row.delta, x: [...estimated(row.arrived), -row.release[0], -row.release[1], -row.dropped] })), width);
    const beta = Object.fromEntries(CONTENT.map((name, i) => [name, result.beta[i + 1]])), totals = new Array(CONTENT.length).fill(0);
    for (const row of rows) estimated(row.arrived).forEach((value, i) => { totals[i] += value; });
    const others = CONTENT.map((name, i) => i).filter((i) => i !== 0);
    return { pairs: rows.length, batches, fit: { intercept: result.beta[0], arrived: beta, releasedArguments: result.beta[CONTENT.length + 1], releasedResults: result.beta[CONTENT.length + 2], dropped: result.beta[CONTENT.length + 3],
      growth: others.reduce((n, i) => n + result.beta[i + 1] * totals[i], 0) / others.reduce((n, i) => n + totals[i], 0), rows: result.rows, outliers: result.dropped, r2: result.r2 } };
  };
  const pooled = { claude: [], gpt: [] };
  for (const [model, data] of byModel) pooled[family(model)].push(...data.pairs);
  const factors = (own, fallback, visibleOf) => {
    const fit = own.fit ?? fallback?.fit ?? null;
    if (fit === null) return { growth: null, release: null, theta: null, visible: visibleOf, pairs: own.pairs, batches: own.batches, fit: null, from: null };
    const thetaFit = own.fit !== null && own.batches >= 50 ? own.fit : fallback?.fit ?? fit;
    return { growth: fit.growth, release: [fit.arrived.arguments, fit.arrived['result 1,024-2,047'], fit.arrived['result 2,048-4,095'], fit.arrived['result 4,096+']], theta: Math.min(1, Math.max(0, thetaFit.dropped)), visible: visibleOf,
      pairs: own.pairs, batches: own.batches, fit: own.fit, from: { densities: own.fit === null ? 'family' : 'model', theta: thetaFit === own.fit ? 'model' : 'family' } };
  };
  const familyMeasure = Object.fromEntries(Object.entries(pooled).map(([name, rows]) => [name, measure(rows)]));
  const families = Object.fromEntries(Object.entries(familyMeasure).map(([name, own]) => [name, factors(own, null, familyVisible[name] ?? [1, 1])]));
  const models = Object.fromEntries([...byModel].map(([model, data]) => [model, factors(measure(data.pairs), familyMeasure[family(model)], visible.get(model))]));
  return { families, models };
}

// ---------------------------------------------------------------------------------------------------------------
// Pass 2: the same stream under a policy. Each policy has its own branch; the real archive's entries exist in none.
const USAGE_FLOOR = 0.9, SUMMARY_FALLBACK_CHARS = 100000;
/**
 * The least a provider is taken to count for a context whose character estimate is `held`: 0.9 of it, or the share the
 * session's own figure for this request has of the session's own context where that is lower.
 */
export const usageFloor = (real, held) => Math.min(USAGE_FLOOR, real.usage / real.sum) * held;
const newMetrics = () => ({ requests: 0, boundaries: 0, plannerCalls: 0, batches: 0, entries: 0, release: 0, releases: [], batchLog: [], compactionLog: [], nearLog: [], capBound: 0, reread: 0, prefixKept: 0, thinkingDropped: 0, thinkingProduced: 0, thinkingAlive: 0,
  compactions: { synced: 0, later: 0, overflow: 0, other: 0 }, skipped: 0, refused: 0, cuts: 0, sameCut: 0, summarized: 0, afterCompaction: 0, deferrals: [],
  contextTokens: 0, floorHits: 0, maxOfWindow: 0, above95: 0, aboveLevelStretch: { overflow: 0, above95: 0, later: 0 }, counted: { carried: 0, acrossSessionCompaction: 0, anchored: 0, anchoredOnCurrent: 0 }, byWindow: {} });

/** What these drafts release, and how much of the context stands before the first entry they change. */
function batchOf(sdk, world, drafts) {
  const targets = new Set(drafts.filter((draft) => draft.type === 'context_edit').map((draft) => draft.targetId));
  let saving = 0, prefix = 0, rest = 0, reached = false;
  for (const p of world.projection().entries) {
    reached ||= targets.has(p.sourceEntry.id);
    for (const message of p.messages) { if (reached) rest += sdk.estimate(message); else prefix += sdk.estimate(message); }
  }
  for (const draft of drafts) {
    if (draft.type !== 'context_edit') continue;
    const source = world.byId.get(draft.targetId);
    saving += sdk.estimate(source.message) - sdk.estimateTokens({ ...source.message, content: draft.replacement.content });
  }
  return { targets: targets.size, saving, prefix, rest: rest - saving };
}

/**
 * What the provider would count for a request in a policy's branch is carried forward from the branch's own previous
 * request: by the change the session's real figure shows between the same two requests, with what the session's batch
 * took out of that change put back and what the branch's own batch takes out removed. Where the session compacted
 * between the two requests and the branch did not, the change is what arrived, by its density. After a compaction of
 * the branch the count starts again from a real figure of the session for a context like it: the session's own request
 * where both compacted at the same point, else the session's first request after the compaction whose summary the
 * branch borrowed; what the two contexts hold differently is counted by its density.
 * `observe(policy, event)` is told every usage, batch and compaction. `scale` multiplies the calibrated factors: `release`
 * the four release factors, `small` those of results below the shipped minimum, `growth` the growth factor, `theta` the
 * share of live thinking a batch removes.
 */
export function simulate(sdk, path, traceData, regimes, kappa, policies, scale = {}, observe = () => {}) {
  const factor = { release: 1, small: 1, growth: 1, theta: 1, ...scale };
  const kinds = classify(sdk, path), realAt = new Map(traceData.assistants.map((a) => [a.at, a]));
  const partAt = partFinder(regimes), kindOf = new Map(regimes.compactions.map((compaction) => [compaction.at, compaction.kind]));
  const factorsOf = (model) => {
    const own = kappa.models[model], k = own?.release ? own : kappa.families[family(model)];
    if (!k.release) throw Error(`No factors for ${model}: the traces hold fewer than ${MIN_PAIRS.toLocaleString('en-US')} pairs of requests of its family. Replay over more sessions.`);
    return { growth: k.growth * factor.growth, release: [k.release[0] * factor.release, k.release[1] * factor.release * factor.small, k.release[2] * factor.release * factor.small, k.release[3] * factor.release],
      theta: Math.min(1, k.theta * factor.theta), visible: k.visible };
  };
  // Thinking produced since the last batch or compaction, in the session and (`alive`) in each policy's branch: a batch takes its share of it.
  const session = { batch: 0 }, batchAfterTurn = new Set(traceData.turns.filter((turn) => turn.batch > 0).map((turn) => turn.a));
  // `prev`: the branch's last request with a count; `anchor`: set where the count has to start again; `dropped`: thinking its batches took out since `prev`.
  const runs = policies.map((policy) => ({ policy, world: new World(sdk), ids: 0, metrics: newMetrics(), template: null, pending: [], alive: { batch: 0 },
    prev: null, anchor: { post: null }, dropped: 0, sessionCompacted: false }));
  let sessionPrev = null, sessionDropped = 0;
  // The session's first request with a usage figure after each of its compactions: a real count of a context just compacted.
  const postOf = new Map();
  regimes.compactions.forEach((compaction, n) => {
    const until = regimes.compactions[n + 1]?.at ?? Infinity, first = traceData.assistants.find((a) => a.at > compaction.at && a.at < until && a.valid);
    if (first !== undefined) postOf.set(path[compaction.at].id, { usage: first.usage, arch: first.arch, N: first.gross - first.thinking, p: thinkingTokens(first, factorsOf(traceData.models[first.model]).visible) });
  });
  const templateFrom = (index) => { const found = regimes.compactions.find((compaction) => compaction.at >= index) ?? regimes.compactions[regimes.compactions.length - 1]; return found ? path[found.at] : null; };
  // Where each real compaction's cut begins in the context: the first message at or after the entry it kept first.
  const indexOf = new Map(path.map((entry, index) => [entry.id, index])), realCut = new Map();
  for (const compaction of regimes.compactions) {
    let at = indexOf.get(path[compaction.at].firstKeptEntryId) ?? path.length;
    while (at < path.length && !(path[at].type === 'message' || path[at].type === 'custom_message' || path[at].type === 'branch_summary')) at++;
    realCut.set(path[compaction.at].id, at < path.length ? path[at].id : null);
  }
  let request = 0;

  const compact = (run, how, template, part, stamp, detail = {}) => {
    const { world, metrics } = run;
    if (world.seg.length === 0) return false;
    const prepared = sdk.prepareCompaction(world.seg, COMPACTION_SETTINGS);
    if (prepared === undefined) { metrics.refused++; return false; }
    const before = world.measure().sum, system = sdk.currentSystem(world.projection().messages);
    if ((how === 'synced' || how === 'other') && template) { metrics.cuts++; if (realCut.get(template.id) === world.firstVisibleFrom(prepared.firstKeptEntryId)) metrics.sameCut++; }
    world.compact({ type: 'compaction', id: `sim-c${++run.ids}`, timestamp: world.seg[world.seg.length - 1].timestamp, summary: template ? template.summary ?? '' : 'x'.repeat(SUMMARY_FALLBACK_CHARS),
      firstKeptEntryId: prepared.firstKeptEntryId, tokensBefore: world.piEstimate().tokens, ...(system ? { systemMessage: system } : {}) });
    observe(run.policy.name, { type: 'compaction', turn: request, how, ...detail });
    metrics.compactions[how]++; metrics.summarized += before; metrics.afterCompaction += world.measure().sum; metrics.compactionLog.push([stamp, part.window]);
    if (part.threshold - part.configured > CHECK_TOLERANCE && (how === 'overflow' || how === 'later')) metrics.aboveLevelStretch[how]++;
    const slot = metrics.byWindow[part.window] ??= { synced: 0, later: 0, overflow: 0, other: 0, skipped: 0 };
    slot[how]++;
    for (const since of run.pending) metrics.deferrals.push(request - since);
    run.pending = []; run.alive = { batch: 0 };
    // Where the session compacted at the same point, its own next request is the like context; else the one after the compaction whose summary was borrowed.
    run.anchor = { post: how === 'synced' || how === 'other' ? null : postOf.get(template?.id) ?? null }; run.prev = null; run.dropped = 0; run.sessionCompacted = false;
    run.template = null;
    return true;
  };

  /** The extension at a completed turn. */
  const boundary = (run, open) => {
    const { world, metrics, policy } = run, part = open.part;
    metrics.boundaries++;
    const tokens = world.usageForArchive();
    if (tokens !== null && tokens < part.high) return;
    metrics.plannerCalls++;
    const drafts = sdk.archive.planArchiveWith(world.ledger, world.seg, world.projection().entries, part.window,
      { ...sdk.archive.DEFAULT_POLICY, minPayloadChars: policy.minPayloadChars, maxTargets: policy.maxTargets }, { tokens, protectedTargets: new Set() }).entries;
    if (drafts.length === 0) return;
    const batch = batchOf(sdk, world, drafts);
    for (const draft of drafts) world.append({ ...draft, id: `sim-${++run.ids}`, timestamp: path[open.at].timestamp });
    observe(policy.name, { type: 'batch', turn: request - 1, targets: batch.targets, saving: batch.saving, reread: batch.rest });
    metrics.batches++; metrics.entries += batch.targets; metrics.release += batch.saving; metrics.releases.push(batch.saving); metrics.batchLog.push([open.at, batch.targets, batch.saving, batch.rest]); metrics.reread += batch.rest; metrics.prefixKept += batch.prefix;
    if (batch.targets === policy.maxTargets) metrics.capBound++;
    metrics.thinkingDropped += open.theta * run.alive.batch; run.dropped += open.theta * run.alive.batch; run.alive.batch = 0;
  };
  const turnEnd = (open) => {
    if (batchAfterTurn.has(open.at)) { sessionDropped += open.theta * session.batch; session.batch = 0; }
    if (open.ok && regimes.activeFrom !== null && open.at >= regimes.activeFrom) for (const run of runs) boundary(run, open);
  };

  let open = null;
  for (let i = 0; i < path.length; i++) {
    const entry = path[i], kind = kinds[i];
    if (kind === 'assistant' || kind === 'message' || kind === 'compaction') open = null;
    if (kind === 'manifest' || kind === 'archiveEdit') continue;
    if (kind === 'compaction') {
      const part = partAt(i - 1);
      session.batch = 0;
      for (const run of runs) {
        const due = kindOf.get(i) === 'other' ? 'other' : run.world.piEstimate().tokens > part.configured ? 'synced' : null;
        // A branch that does not compact here, or cannot, goes on across the session's compaction.
        if (due !== null && compact(run, due, entry, part, entry.timestamp)) continue;
        run.sessionCompacted = true;
        if (due === null) { run.metrics.skipped++; (run.metrics.byWindow[part.window] ??= { synced: 0, later: 0, overflow: 0, other: 0, skipped: 0 }).skipped++; run.template = entry; run.pending.push(request); }
      }
      continue;
    }
    if (kind === 'assistant') {
      const real = realAt.get(i), part = partAt(i), k = factorsOf(`${entry.message.provider}/${entry.message.model}`), own = sdk.estimate(entry.message) - thinkingEstimate(entry.message);
      const produced = thinkingTokens(real, k.visible);
      for (const run of runs) {
        const { world, metrics } = run;
        // Pi before the request: compaction above the threshold, as far as its estimate shows it.
        const seen = world.piEstimate();
        if (seen.tokens > part.threshold) compact(run, 'later', run.template ?? templateFrom(i), part, entry.timestamp, { seen: seen.tokens, usageBased: seen.lastUsageIndex !== null });
        let message = entry.message;
        if (real.valid) {
          const counted = () => {
            const m = world.measure(), N = m.gross - m.thinking + own, released = (since) => k.release.reduce((n, each, c) => n + each * (m.archived[c] - since[c]), 0);
            if (run.anchor !== null) {
              const like = run.anchor.post ?? { usage: real.usage, arch: real.arch, N: real.gross - real.thinking, p: produced };
              return { how: run.anchor.post ? 'anchored' : 'anchoredOnCurrent', usage: like.usage - released(like.arch) - k.growth * (like.N - N) + produced - like.p, N, m };
            }
            const mine = released(run.prev.arch) + run.dropped;
            if (run.sessionCompacted) return { how: 'acrossSessionCompaction', usage: run.prev.usage + k.growth * (N - run.prev.N) + produced - mine, N, m };
            const sessions = k.release.reduce((n, each, c) => n + each * (real.arch[c] - sessionPrev.arch[c]), 0) + sessionDropped;
            return { how: 'carried', usage: run.prev.usage + real.usage - sessionPrev.usage + sessions - mine, N, m };
          };
          let now = counted(), usage = now.usage;
          // A request beyond the window is refused by the provider; Pi compacts and repeats it.
          // `ahead`: what the branch holds beyond what the session held at this request, in the character estimate.
          if (usage > part.window && compact(run, 'overflow', run.template ?? templateFrom(i), part, entry.timestamp, { seen: seen.tokens, usageBased: seen.lastUsageIndex !== null, counted: Math.round(usage), window: part.window,
            level: part.threshold, ahead: Math.round(now.m.gross + own - real.gross), sessionUsage: real.usage, countedHow: now.how })) { now = counted(); usage = now.usage; }
          metrics.counted[now.how]++;
          const floor = usageFloor(real, world.measure().sum + sdk.estimate(entry.message)), floored = usage < floor;
          if (floored) { usage = floor; metrics.floorHits++; }
          run.prev = { usage, arch: now.m.archived, N: now.N }; run.anchor = null; run.dropped = 0; run.sessionCompacted = false;
          usage = Math.max(1, Math.round(usage));
          message = { ...entry.message, usage: { ...entry.message.usage, input: usage, output: 0, cacheRead: 0, cacheWrite: 0, totalTokens: usage } };
          observe(run.policy.name, { type: 'usage', usage, floored, sum: world.measure().sum + sdk.estimate(entry.message) });
          metrics.requests++; metrics.contextTokens += usage; metrics.maxOfWindow = Math.max(metrics.maxOfWindow, usage / part.window);
          metrics.thinkingAlive += k.theta * run.alive.batch; metrics.thinkingProduced += produced;
          if (usage > 0.95 * part.window) { metrics.above95++; metrics.nearLog.push(i); if (part.threshold - part.configured > CHECK_TOLERANCE) metrics.aboveLevelStretch.above95++; }
        }
        world.append({ ...entry, message });
        run.alive.batch += produced;
      }
      session.batch += produced;
      if (real.valid) { sessionPrev = { usage: real.usage, arch: real.arch }; sessionDropped = 0; }
      request++;
      open = { at: i, ok: completed(entry.message), pending: pendingCalls(entry.message), part, theta: k.theta };
      if (open.pending.size === 0) { turnEnd(open); open = null; }
      continue;
    }
    for (const run of runs) run.world.append(entry);
    if (kind === 'toolResult' && open !== null && open.pending.delete(entry.message.toolCallId) && open.pending.size === 0) { turnEnd(open); open = null; }
  }
  return runs.map((run) => {
    const releases = run.metrics.releases.sort((x, y) => x - y), deferrals = run.metrics.deferrals;
    return { policy: run.policy.name, ...run.metrics, releases, deferrals: undefined, pendingAtEnd: run.pending.length,
      releaseMedian: releases.length ? releases[Math.floor(releases.length / 2)] : 0, deferred: deferrals.length, deferralRequests: deferrals.reduce((n, d) => n + d, 0) };
  });
}

// ---------------------------------------------------------------------------------------------------------------
// Teacher-forced check: over the real stream, does the planner with the inferred limits do what the session did, and
// does Pi's own preparation of a compaction cut where the session's compaction cut? A session does not record the bound
// on targets it ran under: `bounds` says, for each of its batches, whether the plan under the old bound, under the new
// one, under both or under neither is that batch.
const OLD_BOUND = 16, NEW_BOUND = 64;
export function verify(sdk, path, traceData, regimes, policy = POLICIES[0]) {
  const kinds = classify(sdk, path), world = new World(sdk), partAt = partFinder(regimes), kindOf = new Map(regimes.compactions.map((compaction) => [compaction.at, compaction.kind]));
  const counts = { boundaries: 0, inactive: 0, bothNone: 0, sameBatch: 0, otherBatch: 0, missedBatch: 0, extraBatch: 0, plannerCalls: 0, sameTargets: 0, realTargets: 0,
    requests: 0, lateSmall: 0, lateLarge: 0, compactions: 0, compactionOther: 0, sameEstimate: 0, cuts: 0, sameCut: 0 };
  const examples = [], bounds = { either: 0, oldOnly: 0, newOnly: 0, neither: 0, missed: 0 }, batchLog = [];
  const boundary = (open, at) => {
    const part = open.part, real = batchAfter(path, kinds, at);
    counts.boundaries++;
    if (regimes.activeFrom === null || open.at < regimes.activeFrom) { counts.inactive++; return; }
    const tokens = world.usageForArchive(), pressed = tokens === null || tokens >= part.high;
    const plan = (maxTargets) => !pressed ? [] : sdk.archive.planArchiveWith(world.ledger, world.seg, world.projection().entries, part.window, { ...sdk.archive.DEFAULT_POLICY, minPayloadChars: policy.minPayloadChars, maxTargets }, { tokens, protectedTargets: new Set() }).entries
      .filter((draft) => draft.type === 'context_edit').map((draft) => draft.targetId);
    const is = (planned) => planned.length === real.ids.length && planned.every((id, n) => id === real.ids[n]);
    if (pressed) counts.plannerCalls++;
    const planned = plan(policy.maxTargets), same = is(planned);
    const old = policy.maxTargets === OLD_BOUND ? planned : plan(OLD_BOUND), later = policy.maxTargets === NEW_BOUND ? planned : plan(NEW_BOUND);
    if (real.ids.length > 0) { const which = is(old) ? is(later) ? 'either' : 'oldOnly' : is(later) ? 'newOnly' : 'neither'; bounds[which]++; batchLog.push([open.at, which]); }
    else if (old.length > 0 || later.length > 0) bounds.missed++;
    const outcome = planned.length === 0 && real.ids.length === 0 ? 'bothNone' : same ? 'sameBatch' : planned.length === 0 ? 'extraBatch' : real.ids.length === 0 ? 'missedBatch' : 'otherBatch';
    counts[outcome]++;
    if (real.ids.length > 0) { counts.realTargets += real.ids.length; const wanted = new Set(planned); counts.sameTargets += real.ids.filter((id) => wanted.has(id)).length; }
    if (outcome !== 'bothNone' && outcome !== 'sameBatch' && examples.length < 30) examples.push({ outcome, at, tokens, high: part.high, planned: planned.length, real: real.ids.length });
  };
  let open = null;
  for (let i = 0; i < path.length; i++) {
    const entry = path[i], kind = kinds[i];
    if (kind === 'assistant' || kind === 'message' || kind === 'compaction') open = null;
    if (kind === 'compaction') {
      counts.compactions++;
      if (kindOf.get(i) === 'other') counts.compactionOther++;
      if (world.seg.length > 0) {
        if (world.piEstimate().tokens === entry.tokensBefore) counts.sameEstimate++;
        const prepared = sdk.prepareCompaction(world.seg, COMPACTION_SETTINGS);
        counts.cuts++; if (prepared?.firstKeptEntryId === entry.firstKeptEntryId) counts.sameCut++;
      }
      world.compact(entry);
      continue;
    }
    if (kind === 'assistant') {
      const part = partAt(i), seen = world.seg.length === 0 ? 0 : world.piEstimate().tokens;
      counts.requests++;
      if (seen > part.configured) { if (seen - part.configured <= CHECK_TOLERANCE) counts.lateSmall++; else counts.lateLarge++; }
      world.append(entry);
      open = { at: i, ok: completed(entry.message), pending: pendingCalls(entry.message), part };
      if (open.pending.size === 0) { if (open.ok) boundary(open, i + 1); open = null; }
      continue;
    }
    world.append(entry);
    if (kind === 'toolResult' && open !== null && open.pending.delete(entry.message.toolCallId) && open.pending.size === 0) { if (open.ok) boundary(open, i + 1); open = null; }
  }
  return { counts, examples, bounds, batchLog };
}

// ---------------------------------------------------------------------------------------------------------------
// Scripted sessions. A plain emulation of Pi with the extension, over the whole branch through Pi's session manager, plays
// a scripted stream of turns under any policy against a provider whose count is linear in what the context holds. The
// replay, given only the session that the emulation produced under the shipped policy, must arrive at what the emulation
// does under every other policy: the same usage at every request, the same batches, the same compactions.
const FIXTURE = { window: 400000, high: 280000, threshold: 340000, offset: 20000, growth: 4, release: [1, 2, 3, 4], theta: 0.75, visible: [4, 8], summaryChars: 12000 };
/** `dense`: every result is large enough to be archived, so that more than the old bound's 16 of them wait for a batch. */
function scriptedTurns(seed, count, dense = false) {
  let state = seed;
  const resultChars = dense ? [4200, 4500, 4500, 5000, 5000, 5000, 6000, 6000, 8000, 4200] : [600, 1500, 1500, 2500, 2500, 3000, 3000, 3500, 6000, 20000];
  const next = (n) => { state = (Math.imul(state, 1664525) + 1013904223) >>> 0; return (state >>> 8) % n; };
  const turns = [];
  for (let t = 0; t < count; t++) {
    const calls = 1 + (next(4) === 0 ? 1 : 0), content = [{ type: 'thinking', thinking: 'k'.repeat(4 * next(75)) }, { type: 'text', text: `step ${t} ` + 'n'.repeat(40 + next(400)) }], results = [];
    for (let c = 0; c < calls; c++) {
      const id = `call-${t}-${c}`, bash = next(8) === 0;
      content.push({ type: 'toolCall', id, name: bash ? 'bash' : 'read', arguments: bash ? { command: 'c'.repeat([300, 1500, 3000, 6000][next(4)]) } : { path: `file-${t}-${c}` } });
      results.push({ id, tool: bash ? 'bash' : 'read', chars: resultChars[next(10)] });
    }
    const aborted = next(25) === 0, bare = aborted && next(2) === 0;
    // An aborted response without calls is long: it moves the protected suffix, and nothing may be archived at its end.
    turns.push({ thinkingTokens: 4 * next(600), content: bare ? [content[0], { type: 'text', text: 'n'.repeat(8000) }] : content, results, aborted, silent: next(8) === 0, note: next(6) === 0, patch: next(60) === 0 });
  }
  return turns;
}
function emulate(sdk, turns, policy, exogenous, activeFrom = 0) {
  const manager = sdk.SessionManager.inMemory('/fixture'), log = { usages: [], batches: [], compactions: [], overflows: [] };
  const usageOf = (tokens, output) => ({ input: tokens - output, output, cacheRead: 0, cacheWrite: 0, totalTokens: tokens, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } });
  // Thinking the provider still counts: all of it since the last compaction, less the share a batch took of what it found.
  const alive = { batch: 0, compaction: 0 };
  const state = () => {
    const projection = manager.buildSessionProjection(), branch = manager.getBranch(), system = sdk.currentSystem(projection.messages);
    let sum = system ? sdk.estimateTokens(system) : 0, gross = sum, thinking = 0;
    const archived = [0, 0, 0, 0];
    for (const p of projection.entries) {
      const mine = p.messages.reduce((n, message) => n + (message.role === 'system' ? 0 : sdk.estimateTokens(message)), 0), source = p.sourceEntry;
      sum += mine;
      if (source.type === 'message' && source.message.role === 'assistant' && p.messages.length > 0) thinking += source.message.content.reduce((n, part) => n + (part.type === 'thinking' ? part.thinking.length / 4 : 0), 0);
      if (source.type !== 'message' || source.message.role === 'system' || (p.messages.length === 1 && p.messages[0] === source.message)) { gross += mine; continue; }
      const original = sdk.estimateTokens(source.message), size = JSON.stringify(source.message.content).length;
      gross += original;
      archived[source.message.role === 'assistant' ? 0 : size < 2048 ? 1 : size < 4096 ? 2 : 3] += original - mine;
    }
    return { projection, branch, sum, gross, archived, thinking, seen: sdk.estimateProjectedContextTokens(projection, branch).tokens };
  };
  /** The provider's count of a request: the context `s` and the response, whose content other than thinking is `own` in the estimate. */
  const counted = (s, own) => FIXTURE.offset + FIXTURE.growth * (s.gross - s.thinking + own) - FIXTURE.release.reduce((n, each, c) => n + each * s.archived[c], 0)
    + (1 - FIXTURE.theta) * alive.compaction + FIXTURE.theta * alive.batch;
  const compact = (how, turn) => {
    const now = state(), prepared = sdk.prepareCompaction(now.branch, COMPACTION_SETTINGS);
    if (prepared === undefined) return false;
    manager.appendCompaction('x'.repeat(FIXTURE.summaryChars), prepared.firstKeptEntryId, now.seen);
    log.compactions.push({ turn, how });
    alive.batch = 0; alive.compaction = 0;
    return true;
  };
  manager.appendMessage({ role: 'system', content: '', sections: { preamble: 'p'.repeat(8000) }, toolsAdded: [{ name: 'read', description: 'd'.repeat(2000), parameters: {} }], timestamp: 1 });
  manager.appendMessage({ role: 'user', content: 'fixture', timestamp: 1 });
  turns.forEach((turn, t) => {
    if (turn.patch) manager.appendMessage({ role: 'system', content: '', sections: { extra: 'e'.repeat(1200 + t) }, timestamp: 2 + t });
    // Pi before the request.
    if (state().seen > FIXTURE.threshold) compact(exogenous.has(t) ? 'exogenous' : 'threshold', t); else if (exogenous.has(t)) compact('exogenous', t);
    const message = { role: 'assistant', content: turn.content, api: 'openai-completions', provider: 'fixture', model: 'fixture', stopReason: turn.aborted ? 'aborted' : 'toolUse', timestamp: 2 + t, usage: usageOf(0, 0) };
    // A turn the provider reported no usage for completes like any other; an aborted one ends at its response.
    const valid = !turn.aborted && !turn.silent;
    if (valid) {
      const text = turn.content.reduce((n, part) => n + (part.type === 'text' ? part.text.length : 0), 0), calls = turn.content.reduce((n, part) => n + (part.type === 'toolCall' ? part.name.length + JSON.stringify(part.arguments).length : 0), 0);
      const own = sdk.estimateTokens(message) - turn.content.reduce((n, part) => n + (part.type === 'thinking' ? part.thinking.length / 4 : 0), 0);
      // A request's count includes its own response, thinking and all.
      let usage = counted(state(), own) + turn.thinkingTokens;
      if (usage > FIXTURE.window && compact('overflow', t)) { log.overflows.push(t); usage = counted(state(), own) + turn.thinkingTokens; }
      message.usage = usageOf(usage, turn.thinkingTokens + (FIXTURE.visible[0] * text + FIXTURE.visible[1] * calls) / 4);
      log.usages.push(usage);
    }
    manager.appendMessage(message);
    if (valid) { alive.batch += turn.thinkingTokens; alive.compaction += turn.thinkingTokens; }
    if (turn.aborted) return;
    for (const [n, result] of turn.results.entries()) {
      if (turn.note && n === 0) manager.appendCustomEntry('another.extension', { t });
      manager.appendMessage({ role: 'toolResult', toolCallId: result.id, toolName: result.tool, content: [{ type: 'text', text: 'r'.repeat(result.chars) }], isError: false, timestamp: 2 + t });
    }
    // The extension at the completed turn, as index.ts asks Pi for the context usage. Before `activeFrom` it is switched off.
    if (t < activeFrom) return;
    const { projection, branch, seen } = state();
    const compactionAt = branch.findLastIndex((entry) => entry.type === 'compaction');
    const withUsage = new Set(projection.entries.filter((p) => p.messages.some((m) => validUsage(sdk, m))).map((p) => p.sourceEntry.id));
    const tokens = compactionAt >= 0 && !branch.slice(compactionAt + 1).some((entry) => withUsage.has(entry.id)) ? null : seen;
    // A session's bound on targets may change at a turn, as a running Pi's does when the extension is replaced.
    const maxTargets = policy.switchTurn !== undefined && t >= policy.switchTurn ? policy.maxTargetsAfter : policy.maxTargets;
    const drafts = sdk.archive.planArchive(branch, projection.entries, FIXTURE.window, { ...sdk.archive.DEFAULT_POLICY, minPayloadChars: policy.minPayloadChars, maxTargets }, { tokens, protectedTargets: new Set() }).entries;
    let saving = 0, targets = 0;
    const edited = new Set(drafts.filter((draft) => draft.type === 'context_edit').map((draft) => draft.targetId)), first = projection.entries.findIndex((p) => edited.has(p.sourceEntry.id));
    for (const draft of drafts) {
      if (draft.type === 'custom') { manager.appendCustomEntry(draft.customType, draft.data); continue; }
      const source = manager.getEntry(draft.targetId);
      saving += sdk.estimateTokens(source.message) - sdk.estimateTokens({ ...source.message, content: draft.replacement.content }); targets++;
      manager.appendContextEdit(draft.targetId, draft.replacement);
    }
    // What a provider reads again uncached: everything from the first entry the batch changed.
    const reread = targets === 0 ? 0 : manager.buildSessionProjection().entries.slice(first).reduce((n, p) => n + p.messages.reduce((m, each) => m + sdk.estimateTokens(each), 0), 0);
    if (targets > 0) { log.batches.push({ turn: t, targets, saving, reread, dropped: FIXTURE.theta * alive.batch }); alive.batch = 0; }
  });
  return { manager, log };
}

async function selftest([archiveArg]) {
  const sdk = await load(archiveArg);
  const kappa = { families: { gpt: { growth: FIXTURE.growth, release: FIXTURE.release, theta: FIXTURE.theta, visible: FIXTURE.visible } }, models: {} };
  const shipped = POLICIES[0], cases = [];
  // The grid holds the extension's default policy, and the trigger the limits are read with is the extension's.
  assert.ok(POLICIES.some((policy) => policy.minPayloadChars === sdk.archive.DEFAULT_POLICY.minPayloadChars && policy.maxTargets === sdk.archive.DEFAULT_POLICY.maxTargets));
  assert.equal(HIGH, sdk.archive.DEFAULT_POLICY.highWatermark);
  const totals = { runs: 0, batches: 0, compactions: 0, later: 0, skipped: 0, fewer: 0, overflow: 0, exogenous: 0, capBound: 0, deferred: 0, pending: 0, floored: 0, apart: 0, oldOnly: 0, near: 0 };
  const GROWTH_OFF_TOLERANCE = 0.005;
  // The third session ran under the policy that archives most, and Pi's own level lay beyond the window: every compaction
  // of it that was not forced is the provider's refusal, and a policy that archives less meets that refusal earlier.
  // The fourth ran under the new bound on targets, and the fifth under the old one up to a turn and the new one from it:
  // what the replay under the old bound gives for them is what a session under the old bound would have done.
  const underNew = POLICIES.find((policy) => policy.minPayloadChars === shipped.minPayloadChars && policy.maxTargets === NEW_BOUND);
  const switched = { name: `${shipped.name} then ${NEW_BOUND}`, minPayloadChars: shipped.minPayloadChars, maxTargets: OLD_BOUND, switchTurn: 210, maxTargetsAfter: NEW_BOUND };
  for (const [seed, count, forced, margin, sessionPolicy, dense] of [[7, 420, [150], 60000, shipped, false], [11, 420, [], 60000, shipped, false], [33, 520, [40, 300], -20000, POLICIES[11], false],
    [41, 420, [150], 60000, underNew, true], [43, 420, [], 60000, switched, true]]) {
    FIXTURE.threshold = FIXTURE.window - margin;
    const turns = scriptedTurns(seed, count, dense);
    // In one session the extension is switched on late: the replay takes the session's first batch as the moment.
    const offUntil = seed === 11 ? 120 : 0;
    const real = emulate(sdk, turns, sessionPolicy, new Set(forced), offUntil), path = real.manager.getBranch();
    // What the other policies meet as given: the session's compactions that were not the threshold's. A forced one that
    // found nothing to summarize left no entry, and no replay can know of it.
    const exogenous = new Set(real.log.compactions.filter((compaction) => compaction.how !== 'threshold').map((compaction) => compaction.turn));
    const traced = trace(sdk, path);
    // The trace finds the session's own requests, batches and compactions, and Pi's numbers at them.
    assert.equal(traced.assistants.length, turns.length);
    assert.deepEqual(traced.turns.filter((turn) => turn.batch > 0).map((turn) => [traced.assistants.findIndex((a) => a.at === turn.a), turn.batch, turn.saving[0] + turn.saving[1]]), real.log.batches.map((batch) => [batch.turn, batch.targets, batch.saving]));
    assert.deepEqual(traced.turns.filter((turn) => turn.batch > 0).map((turn) => turn.reread), real.log.batches.map((batch) => batch.reread));
    assert.deepEqual(traced.assistants.map((a) => thinkingTokens(a, FIXTURE.visible)), turns.map((turn) => turn.aborted || turn.silent ? 0 : turn.thinkingTokens));
    assert.deepEqual(traced.compactions.map((compaction) => traced.assistants.findIndex((a) => a.at > compaction.at)), real.log.compactions.map((compaction) => compaction.turn));
    assert.ok(traced.compactions.every((compaction) => compaction.estimate === compaction.tokensBefore && compaction.keptFound));
    assert.deepEqual(traced.assistants.filter((a) => a.valid).map((a) => a.usage), real.log.usages);
    // Where every result can be archived the archive leaves little to compact: such a session needs one compaction, not two of a kind.
    assert.ok(real.log.batches.length >= 5 && (dense ? real.log.compactions.length >= 1 : real.log.compactions.filter((compaction) => compaction.how === (margin > 0 ? 'threshold' : 'overflow')).length >= 2), `seed ${seed}: the session has batches and compactions of its kind`);
    const firstBatch = traced.turns.find((turn) => turn.batch > 0), activeTurn = offUntil === 0 ? 0 : traced.assistants.findIndex((a) => a.at === firstBatch.a);
    assert.ok(activeTurn >= offUntil);
    const regimes = { activeFrom: offUntil === 0 ? 0 : firstBatch.a, parts: [{ from: 0, to: path.length, window: FIXTURE.window, high: FIXTURE.high, configured: FIXTURE.threshold, threshold: FIXTURE.threshold, model: 'fixture/fixture', family: 'gpt' }],
      compactions: traced.compactions.map((compaction, n) => ({ at: compaction.at, kind: real.log.compactions[n].how === 'threshold' ? 'threshold' : 'other' })) };
    // Teacher-forced: the planner at every real turn end says what the session did, and Pi's preparation cuts where the session cut.
    const verified = verify(sdk, path, traced, regimes, sessionPolicy), checked = verified.counts, bounds = verified.bounds;
    assert.deepEqual([checked.missedBatch, checked.extraBatch, checked.lateSmall, checked.lateLarge], [0, 0, 0, 0]);
    assert.deepEqual([checked.sameBatch + checked.otherBatch, checked.compactions, checked.sameEstimate, checked.sameCut], [real.log.batches.length, real.log.compactions.length, real.log.compactions.length, real.log.compactions.length]);
    if (sessionPolicy !== switched) assert.equal(checked.otherBatch, 0);
    // Which bound explains each batch: under the old bound never the new one alone, under the new one never the old one
    // alone, and in the session whose bound changed the old one alone only before the change and the new one alone only from it.
    const turnOf = (a) => traced.assistants.findIndex((each) => each.at === a);
    assert.deepEqual(verified.batchLog.map(([a]) => turnOf(a)), real.log.batches.map((batch) => batch.turn));
    if (sessionPolicy === shipped) assert.deepEqual([bounds.newOnly, bounds.neither, bounds.missed], [0, 0, 0]);
    if (sessionPolicy === underNew) { assert.deepEqual([bounds.oldOnly, bounds.neither, bounds.missed], [0, 0, 0]); assert.ok(bounds.newOnly >= 3, `seed ${seed}: ${bounds.newOnly} batches that only the new bound explains`); }
    if (sessionPolicy === switched) {
      assert.deepEqual([bounds.neither, bounds.missed, checked.otherBatch], [0, 0, bounds.newOnly]);
      const before = verified.batchLog.filter(([a]) => turnOf(a) < switched.switchTurn).map(([, which]) => which), after = verified.batchLog.filter(([a]) => turnOf(a) >= switched.switchTurn).map(([, which]) => which);
      assert.ok(before.includes('oldOnly') && !before.includes('newOnly') && after.includes('newOnly') && !after.includes('oldOnly'), `seed ${seed}: ${before.join(' ')} | ${after.join(' ')}`);
    }
    if (sessionPolicy.maxTargets === OLD_BOUND) totals.oldOnly += bounds.oldOnly;
    // Read with half the window, the planner's trigger lies lower and it plans at turn ends where the session made no batch: each such plan is counted as missed.
    if (seed === 7) {
      const eager = verify(sdk, path, traced, { ...regimes, parts: regimes.parts.map((part) => ({ ...part, window: part.window / 2, high: HIGH * part.window / 2 })) }, sessionPolicy);
      assert.ok(eager.counts.missedBatch > 0 && eager.bounds.missed === eager.counts.missedBatch, `seed ${seed}: ${eager.bounds.missed} plans without a batch of the session against ${eager.counts.missedBatch}`);
    }
    const others = ['4096/16', '4096/256', '2048/32', '1024/16', '1024/256', sessionPolicy.name];
    for (const policy of seed === 7 ? POLICIES : POLICIES.filter((each) => others.includes(each.name))) {
      const expected = emulate(sdk, turns, policy, policy === sessionPolicy ? new Set(forced) : exogenous, activeTurn).log, seen = { usages: [], batches: [], compactions: [] };
      const [result] = simulate(sdk, path, traced, regimes, kappa, [policy], {}, (_name, event) => {
        if (event.type === 'usage') seen.usages.push(event.usage);
        else if (event.type === 'batch') seen.batches.push({ turn: event.turn, targets: event.targets, saving: event.saving, reread: event.reread });
        else seen.compactions.push([event.turn, event.how === 'other' ? 'exogenous' : event.how === 'overflow' ? 'overflow' : 'threshold']);
      });
      const label = `seed ${seed}, policy ${policy.name}`;
      assert.deepEqual(seen.batches, expected.batches.map(({ dropped, ...batch }) => batch), `${label}: batches`);
      assert.deepEqual(seen.compactions, expected.compactions.map((compaction) => [compaction.turn, exogenous.has(compaction.turn) ? 'exogenous' : compaction.how]), `${label}: compactions`);
      assert.deepEqual(seen.usages, expected.usages, `${label}: usage at every request`);
      assert.equal(result.floorHits, 0, label);
      assert.deepEqual([result.batches, result.entries, result.release], [expected.batches.length, expected.batches.reduce((n, b) => n + b.targets, 0), expected.batches.reduce((n, b) => n + b.saving, 0)], label);
      assert.equal(result.cuts, result.compactions.synced + result.compactions.other, label);
      assert.equal(result.reread, expected.batches.reduce((n, b) => n + b.reread, 0), label);
      assert.equal(result.thinkingDropped, expected.batches.reduce((n, b) => n + b.dropped, 0), `${label}: thinking that batches took out of the count`);
      // The replay's logs: each batch by the turn it follows, each compaction with its window, each request counted near the window.
      assert.deepEqual(result.batchLog.map(([a, targets, saving, reread]) => ({ turn: turnOf(a), targets, saving, reread })), seen.batches, `${label}: the log of batches`);
      assert.deepEqual([result.compactionLog.length, result.compactionLog.every(([stamp, window]) => typeof stamp === 'string' && window === FIXTURE.window)], [expected.compactions.length, true], `${label}: the log of compactions`);
      const near = turns.map((turn, t) => t).filter((t) => !turns[t].aborted && !turns[t].silent).filter((_t, n) => expected.usages[n] > NEAR_WINDOW * FIXTURE.window);
      assert.deepEqual(result.nearLog.map(turnOf), near, `${label}: the requests counted near the window`);
      totals.near += near.length;
      // The session's own policy, replayed, is the session: the report's sums over the replay are its sums over the trace.
      if (policy === sessionPolicy) assert.deepEqual(batchStats([replayedSessionOf(traced, regimes, result)], null), batchStats([sessionOf(traced, regimes)], null), `${label}: the report over the replay and over the trace`);
      // The session's threshold compactions under this policy: made at the same request, or not needed there and made up for at a later one, or never.
      const mine = new Map(expected.compactions.map((compaction) => [compaction.turn, exogenous.has(compaction.turn) ? 'exogenous' : compaction.how])), session = real.log.compactions.filter((compaction) => compaction.how === 'threshold').map((compaction) => compaction.turn);
      const kept = session.filter((turn) => mine.get(turn) === 'threshold'), waits = session.filter((turn) => mine.get(turn) !== 'threshold').map((turn) => [...mine.keys()].find((other) => other >= turn)).map((other, n) => other === undefined ? null : other - session.filter((turn) => mine.get(turn) !== 'threshold')[n]);
      assert.deepEqual([result.compactions.synced, result.skipped, result.deferred, result.deferralRequests, result.pendingAtEnd],
        [kept.length, waits.length, waits.filter((wait) => wait !== null).length, waits.reduce((n, wait) => n + (wait ?? 0), 0), waits.filter((wait) => wait === null).length], `${label}: what became of the session's compactions`);
      assert.deepEqual([result.compactions.later, result.compactions.overflow, result.compactions.other],
        [[...mine].filter(([turn, how]) => how === 'threshold' && !session.includes(turn)).length, [...mine.values()].filter((how) => how === 'overflow').length, [...mine.values()].filter((how) => how === 'exogenous').length], `${label}: the other compactions`);
      if (policy === sessionPolicy) assert.deepEqual([result.compactions.later, result.skipped, result.compactions.overflow, result.sameCut], [0, 0, 0, result.cuts], `${label}: the session's own policy replays the session itself`);
      totals.runs++; totals.batches += result.batches; totals.compactions += expected.compactions.length; totals.later += result.compactions.later; totals.skipped += result.skipped;
      totals.overflow += result.compactions.overflow; totals.exogenous += result.compactions.other; totals.capBound += result.capBound; totals.deferred += result.deferred; totals.pending += result.pendingAtEnd;
      if (expected.compactions.length < real.log.compactions.length) totals.fewer++;
    }
    // A count the factors would put below what the context holds is held at the floor.
    if (seed === 7) simulate(sdk, path, traced, regimes, { families: { gpt: { ...kappa.families.gpt, release: [30, 30, 30, 30] } }, models: {} }, [POLICIES[11]], {}, (_name, event) => {
      if (event.type !== 'usage') return;
      assert.ok(event.usage >= Math.round(0.9 * event.sum));
      if (event.floored) { totals.floored++; assert.equal(event.usage, Math.round(0.9 * event.sum)); }
    });
    // A growth density that is a quarter off moves the counts little: they are carried by the session's own figures, and
    // the density only bridges one interval or the difference between two contexts just compacted. Asserted for three
    // cells of the grid on its three sessions, and for the two bounds on the two sessions of their comparison. It does
    // not hold everywhere: on the session whose bound changed, 1024/256 is 2.5% of the window apart at the typical request.
    for (const policy of POLICIES.filter((each) => (dense ? ['4096/16', '4096/64'] : ['4096/256', '2048/32', '1024/256']).includes(each.name))) {
      const emulated = emulate(sdk, turns, policy, policy === sessionPolicy ? new Set(forced) : exogenous, activeTurn).log, expected = emulated.usages, seen = [];
      let compactions = 0, batches = 0;
      simulate(sdk, path, traced, regimes, { families: { gpt: { ...kappa.families.gpt, growth: 0.75 * FIXTURE.growth } }, models: {} }, [policy], {}, (_name, event) => { if (event.type === 'usage') seen.push(event.usage); else if (event.type === 'compaction') compactions++; else batches++; });
      assert.equal(seen.length, expected.length);
      // The typical request: a compaction that falls one request earlier or later puts two counts far apart and says nothing of the count.
      const apart = seen.map((usage, at) => Math.abs(usage - expected[at]) / FIXTURE.window).sort((x, y) => x - y), typical = apart[Math.floor(apart.length / 2)], far = apart.filter((each) => each > 0.05).length / apart.length;
      totals.apart = Math.max(totals.apart, typical);
      if (process.env.REPLAY_SELFTEST_VERBOSE) console.log(`seed ${seed}, policy ${policy.name}: growth density a quarter off: median ${(100 * typical).toFixed(2)}% of the window apart, p90 ${(100 * apart[Math.floor(0.9 * apart.length)]).toFixed(2)}%, more than 5% apart at ${(100 * far).toFixed(1)}% of requests; compactions ${compactions} against ${emulated.compactions.length}, batches ${batches} against ${emulated.batches.length}`);
      assert.ok(typical < GROWTH_OFF_TOLERANCE, `seed ${seed}, policy ${policy.name}: counts ${(100 * typical).toFixed(2)}% of the window apart with the growth density a quarter off`);
      assert.ok(far < 0.25, `seed ${seed}, policy ${policy.name}: ${(100 * far).toFixed(1)}% of the requests more than 5% of the window apart with the growth density a quarter off`);
      assert.ok(Math.abs(compactions - emulated.compactions.length) <= 1, `seed ${seed}, policy ${policy.name}: ${compactions} compactions against ${emulated.compactions.length} with the growth density a quarter off`);
    }
    cases.push(`seed ${seed}: ${turns.length} turns under ${sessionPolicy.name}; the session has ${real.log.batches.length} batches and ${real.log.compactions.length} compactions (${real.log.overflows.length} by overflow); every policy run equal to its emulation, and close to it with the growth density a quarter off`);
  }
  assert.ok(totals.oldOnly > 0 && totals.near > 0, `the scripted sessions reach: a batch that only the old bound explains (${totals.oldOnly}), a request counted near the window (${totals.near})`);
  // The scripted sessions reach what the replay has to get right.
  for (const [what, count] of Object.entries(totals)) if (what !== 'apart') assert.ok(count > 0, `the scripted sessions reach: ${what}`);

  // Limits read from a trace: the window from the archive's lowest trigger and from the compaction, a window that grew inside a run, a level Pi tolerated, a compaction below the level.
  const turn = (a, usage, batch = 0) => ({ a, end: a + 2, ok: true, model: 0, usage, usageBased: true, batch, saving: [0, batch * 5000], ts: '' });
  const turnsOf = [turn(10, 349000), turn(20, 351000, 3), turn(30, 398000), turn(110, 640000), turn(120, 611000, 2), turn(130, 771000),
    turn(210, 360000, 4), turn(220, 420000), turn(230, 612000, 1), turn(240, 771500), turn(310, 700000), turn(320, 790000), turn(410, 640000, 2), turn(420, 700000)];
  const shown = regimesOf({ pathLength: 500, models: ['openai-codex/gpt-fixture'], turns: turnsOf, assistants: turnsOf.map((each) => ({ at: each.a, model: 0, valid: true, usage: each.usage, seen: each.usage - 1000 })),
    compactions: [{ at: 100, model: 0, tokensBefore: 401000 }, { at: 200, model: 0, tokensBefore: 773000 }, { at: 300, model: 0, tokensBefore: 772400 }, { at: 400, model: 0, tokensBefore: 780000 }, { at: 450, model: 0, tokensBefore: 700500 }] });
  assert.deepEqual(shown.parts.map((part) => [part.from, part.to, part.window, part.configured, part.threshold]),
    [[0, 100, 500000, 400000, 400000], [101, 200, 872000, 772000, 772000], [201, 212, 500000, 400000, 400000], [212, 300, 872000, 772000, 772000], [301, 400, 872000, 772000, 789000], [401, 450, 872000, 772000, 772000], [451, 500, 872000, 772000, 772000]]);
  assert.deepEqual(shown.compactions.map((compaction) => compaction.kind), ['threshold', 'threshold', 'threshold', 'threshold', 'other']);
  assert.equal(shown.activeFrom, 20);
  // A batch below the trigger of every window known for the model stops the reading: under the smallest window for a
  // model that is not Claude's, under the one window for Claude's.
  const lone = (model, usage) => ({ file: 'lone.jsonl', pathLength: 100, models: [model], turns: [turn(10, usage, 2)], assistants: [{ at: 10, model: 0, valid: true, usage, seen: usage - 1000 }], compactions: [] });
  assert.equal(regimesOf(lone('openai-codex/gpt-fixture', 0.7 * 272000)).parts[0].window, 272000);
  assert.throws(() => regimesOf(lone('openai-codex/gpt-fixture', 0.7 * 272000 - 1)), /lone\.jsonl has a batch at 190399 tokens under openai-codex\/gpt-fixture: below the 70% trigger of every window/);
  assert.equal(regimesOf(lone('anthropic/claude-fixture', 700000)).parts[0].window, 1000000);
  assert.throws(() => regimesOf(lone('anthropic/claude-fixture', 699999)), /below the 70% trigger of the window of 1000000/);
  // The factors: a provider that counts 2 per estimated token of a large result, 3 per estimated token of readable thinking, and
  // loses 0.6 of the live thinking at a batch, is read back as that.
  const synthetic = { models: ['openai-codex/gpt-fixture'], compactions: [], assistants: [], turns: [] };
  for (let n = 0, usage = 100000, live = 0; n < 4000; n++) {
    const thinking = 100 + (n * 37) % 400, large = 500 + (n * 7919) % 6000, batch = n % 10 === 9;
    usage += 3 * thinking + 2 * large;
    synthetic.assistants.push({ at: n * 2, model: 0, valid: true, usage, out: 3 * thinking, own: [4 * thinking, 0, 0], arrived: [4 * thinking, 0, 0, 0, 0, 0, 4 * large, 0, 0] });
    synthetic.turns.push({ a: n * 2, batch: batch ? 5 : 0, saving: [0, batch ? 40000 : 0] });
    live += 3 * thinking;
    if (batch) { usage -= 2 * 40000 + 0.6 * live; live = 0; }
  }
  const read = kappaOf([synthetic]).models['openai-codex/gpt-fixture'];
  assert.ok(Math.abs(read.growth - 2) < 1e-3 && Math.abs(read.release[3] - 2) < 1e-3 && Math.abs(read.theta - 0.6) < 1e-3 && Math.abs(read.fit.releasedResults - 2) < 1e-3 && Math.abs(read.fit.arrived.thinking - 3) < 1e-3, JSON.stringify(read));
  // The floor: 0.9 of what the branch holds, unless the session's own figure for the request is a smaller share of the session's context.
  assert.equal(usageFloor({ usage: 150000, sum: 100000 }, 80000), 72000);
  assert.equal(usageFloor({ usage: 80000, sum: 100000 }, 100000), 80000);
  assert.equal(usageFloor({ usage: 80000, sum: 100000 }, 50000), 40000);
  // The sessions' own batches by period: counts, sizes against the old and the new bound, release and re-read per batch;
  // per request only where the archive can fire; a request without a usage figure is not counted; the instant itself
  // belongs to the later period; a compaction counts in the stretch it ends; a request counts as near the window above
  // 95% of the window of its own stretch. The same sums over a replay of the sessions, whose batches come from its log.
  const request = (index, model, ts, valid = true, usage = 1000) => ({ at: index, model, valid, ts, usage }), ownTurn = (a, model, ts, batch, saving, reread) => ({ a, model, ts, batch, saving, reread });
  const early = '2026-12-01T10:00:00.000Z', late = '2026-12-06T10:00:00.000Z', instant = '2026-12-05T12:00:00.000Z';
  const handTraces = [
    { file: 'one', models: ['m/first', 'm/second'], compactions: [{ at: 100, ts: '2026-12-05T00:00:00.000Z' }],
      assistants: [request(10, 0, early), request(20, 0, early, true, 0.95 * 872000), request(30, 0, early, false, 990000), request(110, 1, late), request(120, 1, late, true, 960000), request(130, 1, late)],
      turns: [ownTurn(10, 0, early, 16, [1000, 9000], 50000), ownTurn(20, 0, early, 0, [0, 0], 0), ownTurn(110, 1, late, 40, [0, 30000], 20000), ownTurn(120, 1, late, 64, [0, 50000], 10000), ownTurn(130, 1, late, 3, [0, 7000], 4000)] },
    { file: 'two', models: ['m/first'], compactions: [{ at: 40, ts: late }], assistants: [request(10, 0, early), request(20, 0, late, true, 270000)], turns: [ownTurn(10, 0, early, 0, [0, 0], 0), ownTurn(20, 0, late, 0, [0, 0], 0)] },
    { file: 'three', models: ['m/first'], compactions: [{ at: 50, ts: late }], assistants: [request(10, 0, instant), request(60, 0, late, true, 960000)], turns: [ownTurn(10, 0, instant, 0, [0, 0], 0), ownTurn(60, 0, late, 16, [0, 8000], 6000)] },
  ];
  // In the second stretch of session one Pi held compaction back: the session ran 40,000 above its level there.
  const handRegimes = { one: { parts: [{ from: 0, to: 100, window: 872000, configured: 772000, threshold: 772000 + CHECK_TOLERANCE }, { from: 101, to: 200, window: 1000000, configured: 900000, threshold: 940000 }] }, two: { parts: [{ from: 0, to: 50, window: 272000 }] },
    three: { parts: [{ from: 0, to: 50, window: 272000 }, { from: 51, to: 100, window: 1000000 }] } };
  const handSessions = handTraces.map((each) => sessionOf(each, handRegimes[each.file]));
  assert.deepEqual(handSessions[0].requests.map((each) => each.held), [false, false, true, true, true]);
  assert.deepEqual(handSessions[2], { file: 'three', requests: [{ ts: instant, model: 'm/first', window: 272000, near: false, held: false }, { ts: late, model: 'm/first', window: 1000000, near: true, held: false }],
    batches: [{ ts: late, model: 'm/first', window: 1000000, targets: 16, release: 8000, reread: 6000 }], compactions: [{ ts: late, window: 272000 }] });
  const byPeriod = batchStats(handSessions, '2026-12-05T12:00:00Z', new Set(['three']));
  const totalsOf = ({ models, ...rest }) => rest;
  assert.deepEqual(Object.keys(byPeriod.periods).sort(), ['after', 'afterShown', 'before']);
  assert.deepEqual(totalsOf(byPeriod.periods.before.active), { sessions: 1, requests: 2, nearWindow: 0, nearWindowFree: 0, batches: 1, entries: 16, release: 10000, reread: 50000, atOldBound: 1, aboveOldBound: 0, atNewBound: 0, aboveNewBound: 0, largest: 16, compactions: 1, releaseMedian: 10000, rereadMedian: 50000 });
  assert.deepEqual(totalsOf(byPeriod.periods.after.active), { sessions: 2, requests: 4, nearWindow: 2, nearWindowFree: 1, batches: 4, entries: 123, release: 95000, reread: 40000, atOldBound: 1, aboveOldBound: 2, atNewBound: 1, aboveNewBound: 0, largest: 64, compactions: 0, releaseMedian: 30000, rereadMedian: 10000 });
  assert.deepEqual(totalsOf(byPeriod.periods.afterShown.active), { sessions: 1, requests: 1, nearWindow: 1, nearWindowFree: 1, batches: 1, entries: 16, release: 8000, reread: 6000, atOldBound: 1, aboveOldBound: 0, atNewBound: 0, aboveNewBound: 0, largest: 16, compactions: 0, releaseMedian: 8000, rereadMedian: 6000 });
  assert.deepEqual(['before', 'after', 'afterShown'].map((period) => { const all = byPeriod.periods[period].all; return [all.requests, all.compactions, all.batches, all.nearWindow, all.nearWindowFree]; }), [[3, 1, 1, 0, 0], [6, 2, 4, 3, 2], [2, 1, 1, 1, 1]]);
  assert.deepEqual(byPeriod.periods.after.active.models, { 'm/second': { requests: 3, batches: 3, entries: 107, release: 87000, reread: 34000 }, 'm/first': { requests: 1, batches: 1, entries: 16, release: 8000, reread: 6000 } });
  // Per session, over the stretches in which the archive can fire only: session two has none, the compaction of session
  // three ends one that cannot, and the request of session one near the window lies where Pi held compaction back.
  assert.deepEqual(byPeriod.sessions, [
    { file: 'one', period: 'before', requests: 2, batches: 1, entries: 16, reread: 50000, compactions: 1, nearWindowFree: 0, atOldBound: 1, aboveOldBound: 0, largest: 16 },
    { file: 'one', period: 'after', requests: 3, batches: 3, entries: 107, reread: 34000, compactions: 0, nearWindowFree: 0, atOldBound: 0, aboveOldBound: 2, largest: 64 },
    { file: 'three', period: 'after', requests: 1, batches: 1, entries: 16, reread: 6000, compactions: 0, nearWindowFree: 1, atOldBound: 1, aboveOldBound: 0, largest: 16 }]);
  assert.deepEqual(batchStats([], null), { periods: {}, sessions: [] });
  assert.throws(() => batchStats([], 'yesterday'), /Not an instant/);
  // A replay of session one under the old bound: its batches by the turn they follow, a compaction of its own, a request it counts near the window.
  const underOld = replayedSessionOf(handTraces[0], handRegimes.one, { batchLog: [[10, 16, 10000, 50000], [110, 16, 12000, 20000], [120, 16, 11000, 90000], [130, 11, 9000, 70000]], compactionLog: [['2026-12-05T00:00:00.000Z', 872000], [late, 1000000]], nearLog: [130] });
  assert.deepEqual(underOld.batches.map((batch) => [batch.ts, batch.model, batch.window, batch.targets, batch.release, batch.reread]), [[early, 'm/first', 872000, 16, 10000, 50000], [late, 'm/second', 1000000, 16, 12000, 20000], [late, 'm/second', 1000000, 16, 11000, 90000], [late, 'm/second', 1000000, 11, 9000, 70000]]);
  assert.deepEqual([underOld.requests.length, underOld.requests.map((each) => each.near), underOld.requests.map((each) => each.held), underOld.compactions], [5, [false, false, false, false, true], [false, false, true, true, true], [{ ts: '2026-12-05T00:00:00.000Z', window: 872000 }, { ts: late, window: 1000000 }]]);
  const replayedStats = batchStats([underOld], '2026-12-05T12:00:00Z'), replayedAfter = replayedStats.periods.after.active;
  assert.deepEqual(replayedStats.sessions, [
    { file: 'one', period: 'before', requests: 2, batches: 1, entries: 16, reread: 50000, compactions: 1, nearWindowFree: 0, atOldBound: 1, aboveOldBound: 0, largest: 16 },
    { file: 'one', period: 'after', requests: 3, batches: 3, entries: 43, reread: 180000, compactions: 1, nearWindowFree: 0, atOldBound: 2, aboveOldBound: 0, largest: 16 }]);
  assert.deepEqual([replayedAfter.requests, replayedAfter.batches, replayedAfter.entries, replayedAfter.reread, replayedAfter.atOldBound, replayedAfter.aboveOldBound, replayedAfter.compactions, replayedAfter.nearWindow, replayedAfter.nearWindowFree, replayedAfter.rereadMedian], [3, 3, 43, 180000, 2, 0, 1, 1, 0, 70000]);
  // Which bound explains the batches, from what the teacher-forced check logs, by period and by session.
  const which = boundsShown(handTraces, new Map([['one', { batchLog: [[10, 'oldOnly'], [110, 'newOnly'], [120, 'newOnly'], [130, 'either']] }], ['three', { batchLog: [[60, 'oldOnly']] }]]), '2026-12-05T12:00:00Z');
  assert.deepEqual([which.periods, [...which.shown], which.perSession.get('one'), which.perSession.get('two'), which.perSession.get('three')],
    [{ before: { either: 0, oldOnly: 1, newOnly: 0, neither: 0 }, after: { either: 1, oldOnly: 1, newOnly: 2, neither: 0 } }, ['one'], { either: 1, oldOnly: 0, newOnly: 2, neither: 0 }, { either: 0, oldOnly: 0, newOnly: 0, neither: 0 }, { either: 0, oldOnly: 1, newOnly: 0, neither: 0 }]);
  cases.push('the sessions\' own batches by period, and their replay\'s: counts, sizes against both bounds, release and re-read per batch; which bound explains a batch');
  // A session file is split at line feeds only, as Pi splits it: U+2028, U+2029 and U+0085 stand unescaped inside
  // JSON strings, and an entry may be megabytes long.
  const scratch = mkdtempSync(join(tmpdir(), 'archive-replay-'));
  try {
    const odd = `a\u2028b\u2029c\u0085d ${'x'.repeat(300000)}`, sessionFile = join(scratch, 'session.jsonl');
    writeFileSync(sessionFile, [{ type: 'session', id: 's' }, { type: 'message', id: 'e1', parentId: null, message: { role: 'user', content: odd } },
      { type: 'message', id: 'e2', parentId: 'e1', message: { role: 'user', content: 'on another branch' } }, { type: 'message', id: 'e3', parentId: 'e1', message: { role: 'user', content: 'last' } }]
      .map((entry) => JSON.stringify(entry)).join('\n') + '\n\n');
    assert.ok(readFileSync(sessionFile, 'utf8').includes('a\u2028b'), 'the fixture holds the separators unescaped');
    const read = await readPath(sessionFile);
    assert.deepEqual(read.map((entry) => entry.id), ['e1', 'e3']);
    assert.equal(read[0].message.content, odd);
    writeFileSync(sessionFile, `${JSON.stringify({ type: 'message', id: 'only', parentId: null, message: { role: 'user', content: 'no line feed at the end' } })}`);
    assert.deepEqual((await readPath(sessionFile)).map((entry) => entry.id), ['only']);
  } finally { rmSync(scratch, { recursive: true, force: true }); }
  cases.push('a session file is read by line feeds only: separators that JSON leaves unescaped, a long entry, no final line feed');
  cases.push('limits from a trace (window by the lowest trigger and by the compaction, a window that grew inside a run, a level Pi tolerated, a compaction below its level) and factors from pairs of requests');
  console.log(`selftest: ${cases.length} cases passed (Pi SDK ${sdk.sdkVersion}); scripted: ${totals.runs} policy runs, ${totals.batches} batches (${totals.capBound} at the cap), ${totals.compactions} compactions: `
    + `${totals.later} at another request than the session's, ${totals.skipped} of the session's not needed, ${totals.overflow} by overflow, ${totals.exogenous} given\n- ${cases.join('\n- ')}`);
}

// ---------------------------------------------------------------------------------------------------------------
// The sessions' own batches, for a comparison of two periods of live use (protocol:
// docs/drafts/20261205-1400-archive-cap-live-comparison.md).
const NEAR_WINDOW = 0.95;
/** Whether the archive can fire in a context window: its trigger lies below the level at which Pi compacts. */
const archiveFires = (window) => HIGH * window < window - COMPACTION_SETTINGS.reserveTokens;
/** Whether the session ran above its compaction level in this stretch without compacting: Pi was holding compaction back there. */
const heldBack = (part) => part.threshold - part.configured > CHECK_TOLERANCE;
/**
 * A session as the batches report reads it, from its trace: its requests with a usage figure, its batches and its
 * compactions, each with its date and the context window of its stretch. `near`: the provider counted the request
 * above 95% of the window; `held`: in a stretch in which Pi was holding compaction back. A compaction belongs to the
 * stretch it ends.
 */
export function sessionOf(traceData, regimes) {
  const partAt = partFinder(regimes);
  return { file: traceData.file,
    requests: traceData.assistants.filter((a) => a.valid).map((a) => { const part = partAt(a.at); return { ts: a.ts, model: traceData.models[a.model], window: part.window, near: a.usage > NEAR_WINDOW * part.window, held: heldBack(part) }; }),
    batches: traceData.turns.filter((turn) => turn.batch > 0).map((turn) => ({ ts: turn.ts, model: traceData.models[turn.model], window: partAt(turn.a).window, targets: turn.batch, release: turn.saving[0] + turn.saving[1], reread: turn.reread })),
    compactions: traceData.compactions.map((compaction) => ({ ts: compaction.ts, window: partAt(compaction.at - 1).window })) };
}
/** The same session as a replay under one policy gives it (one run of `sim`): the session's requests, the replay's batches, compactions and counts. */
export function replayedSessionOf(traceData, regimes, run) {
  const partAt = partFinder(regimes), turnAt = new Map(traceData.turns.map((turn) => [turn.a, turn])), near = new Set(run.nearLog);
  return { file: traceData.file,
    requests: traceData.assistants.filter((a) => a.valid).map((a) => { const part = partAt(a.at); return { ts: a.ts, model: traceData.models[a.model], window: part.window, near: near.has(a.at), held: heldBack(part) }; }),
    batches: run.batchLog.map(([a, targets, release, reread]) => { const turn = turnAt.get(a); return { ts: turn.ts, model: traceData.models[turn.model], window: partAt(a).window, targets, release, reread }; }),
    compactions: run.compactionLog.map(([ts, window]) => ({ ts, window })) };
}
/**
 * What the archive did in these sessions. Without `since` one period, `all`. With it: `before` the instant, `after`
 * from it on, and `afterShown`, the part of `after` that lies in the sessions named in `shown`. A batch and a request
 * belong to the period of their response's date, a compaction to its own date. Per period, scope `active` counts the
 * stretches whose context window lets the archive fire and `all` every stretch. `nearWindow`: requests counted above
 * 95% of the window; `nearWindowFree`: those of them outside stretches in which Pi was holding compaction back.
 * `sessions` lists, per session and period (`all`, `before` or `after`), over the stretches in which the archive can
 * fire: its requests, batches, entries, re-read, compactions, requests near the window where Pi was not holding
 * compaction back, and its batches by size.
 */
export function batchStats(sessions, since, shown = new Set()) {
  const cut = since === null ? null : Date.parse(since);
  if (cut !== null && Number.isNaN(cut)) throw Error(`Not an instant: ${since}`);
  const blank = () => ({ sessions: new Set(), requests: 0, nearWindow: 0, nearWindowFree: 0, batches: 0, entries: 0, release: 0, reread: 0, releases: [], rereads: [], atOldBound: 0, aboveOldBound: 0, atNewBound: 0, aboveNewBound: 0, largest: 0, compactions: 0, models: {} });
  const periods = {}, rows = [];
  const slot = (period, scope) => (periods[period] ??= { all: blank(), active: blank() })[scope];
  for (const session of sessions) {
    const periodsOf = (ts) => cut === null ? ['all'] : Date.parse(ts) < cut ? ['before'] : shown.has(session.file) ? ['after', 'afterShown'] : ['after'];
    const each = (item, apply) => { for (const period of periodsOf(item.ts)) for (const scope of archiveFires(item.window) ? ['all', 'active'] : ['all']) apply(slot(period, scope)); };
    const modelIn = (into, model) => into.models[model] ??= { requests: 0, batches: 0, entries: 0, release: 0, reread: 0 };
    const mine = {};
    /** This session's own row for the period of an item, when the item lies in a stretch in which the archive can fire. */
    const own = (item, apply) => { if (archiveFires(item.window)) apply(mine[periodsOf(item.ts)[0]] ??= { requests: 0, batches: 0, entries: 0, reread: 0, compactions: 0, nearWindowFree: 0, atOldBound: 0, aboveOldBound: 0, largest: 0 }); };
    for (const request of session.requests) {
      each(request, (into) => { into.requests++; modelIn(into, request.model).requests++; if (request.near) { into.nearWindow++; if (!request.held) into.nearWindowFree++; } });
      own(request, (row) => { row.requests++; if (request.near && !request.held) row.nearWindowFree++; });
    }
    for (const batch of session.batches) {
      each(batch, (into) => {
        const model = modelIn(into, batch.model);
        into.sessions.add(session.file); into.batches++; into.entries += batch.targets; into.release += batch.release; into.reread += batch.reread; into.releases.push(batch.release); into.rereads.push(batch.reread);
        if (batch.targets === OLD_BOUND) into.atOldBound++; else if (batch.targets > OLD_BOUND) into.aboveOldBound++;
        if (batch.targets === NEW_BOUND) into.atNewBound++; else if (batch.targets > NEW_BOUND) into.aboveNewBound++;
        into.largest = Math.max(into.largest, batch.targets);
        model.batches++; model.entries += batch.targets; model.release += batch.release; model.reread += batch.reread;
      });
      own(batch, (row) => {
        row.batches++; row.entries += batch.targets; row.reread += batch.reread; row.largest = Math.max(row.largest, batch.targets);
        if (batch.targets === OLD_BOUND) row.atOldBound++; else if (batch.targets > OLD_BOUND) row.aboveOldBound++;
      });
    }
    for (const compaction of session.compactions) { each(compaction, (into) => { into.compactions++; }); own(compaction, (row) => { row.compactions++; }); }
    for (const [period, row] of Object.entries(mine)) rows.push({ file: session.file, period, ...row });
  }
  const middle = (values) => values.length === 0 ? null : [...values].sort((x, y) => x - y)[Math.floor(values.length / 2)];
  for (const period of Object.values(periods)) for (const stats of Object.values(period)) {
    stats.sessions = stats.sessions.size; stats.releaseMedian = middle(stats.releases); stats.rereadMedian = middle(stats.rereads);
    delete stats.releases; delete stats.rereads;
  }
  return { periods, sessions: rows };
}
/** Per period, how many of the sessions' batches each bound explains, from the `verify` outputs; and the sessions with a batch that only the new bound explains from `since` on. */
export function boundsShown(traces, verified, since) {
  const cut = since === null ? null : Date.parse(since), periods = {}, shown = new Set(), perSession = new Map();
  for (const traceData of traces) {
    const turnAt = new Map(traceData.turns.map((turn) => [turn.a, turn])), mine = { either: 0, oldOnly: 0, newOnly: 0, neither: 0 };
    for (const [a, which] of verified.get(traceData.file)?.batchLog ?? []) {
      const late = cut !== null && Date.parse(turnAt.get(a).ts) >= cut, period = cut === null ? 'all' : late ? 'after' : 'before';
      (periods[period] ??= { either: 0, oldOnly: 0, newOnly: 0, neither: 0 })[which]++;
      if (late) { mine[which]++; if (which === 'newOnly') shown.add(traceData.file); }
    }
    perSession.set(traceData.file, mine);
  }
  return { periods, shown, perSession };
}
/**
 * `batches TRACE_DIR CALIBRATION.json [SINCE [SIM_DIR [VERIFY_DIR [POLICY]]]]`. SINCE is an instant, or `-` for one
 * period. SIM_DIR holds the `sim` outputs of the sessions under POLICY (default 4096/16, the old bound), as
 * 4096-16/NAME.json: what the same turns give under it. VERIFY_DIR holds the `verify` outputs: which bound explains
 * each batch.
 */
function batches([traceDir, calibrationFile, sinceArg = '-', simDir = null, verifyDir = null, policyName = POLICIES[0].name]) {
  const since = sinceArg === '-' ? null : sinceArg, policy = POLICIES.find((each) => each.name === policyName);
  if (policy === undefined) throw Error(`Unknown policy ${policyName}`);
  const replayLabel = `replay under ${policy.minPayloadChars === POLICIES[0].minPayloadChars ? policy.maxTargets : policy.name}`;
  const traces = readdirSync(traceDir).filter((name) => name.endsWith('.json')).sort().map((name) => readJson(join(traceDir, name)));
  for (const traceData of traces) if (traceData.turns.some((turn) => turn.batch > 0 && turn.reread === undefined)) throw Error(`${traceData.file}: a trace without the re-read of its batches; make it again`);
  const regimes = readJson(calibrationFile).regimes, nameOf = (traceData) => `${traceData.file.replace(/\.jsonl$/, '')}.json`;
  const verified = new Map(verifyDir === null ? [] : traces.map((traceData) => [traceData.file, readJson(join(verifyDir, nameOf(traceData)))]));
  const identified = boundsShown(traces, verified, since);
  const real = batchStats(traces.map((traceData) => sessionOf(traceData, regimes[traceData.file])), since, identified.shown);
  const replayed = simDir === null ? null : batchStats(traces.map((traceData) => replayedSessionOf(traceData, regimes[traceData.file], readJson(join(simDir, policy.name.replace('/', '-'), nameOf(traceData))).runs[0])), since, identified.shown);
  const fmt = (n) => n === null ? '' : Math.round(n).toLocaleString('en-US'), per = (n, d) => d === 0 ? '' : fmt(n / d), pct = (n, d) => d === 0 ? '' : `${(100 * n / d).toFixed(1)}%`;
  const lines = [], table = (head, rows) => { lines.push(`| ${head.join(' | ')} |`, `|${head.map((_, i) => i === 0 ? '---' : '---:').join('|')}|`, ...rows.map((row) => `| ${row.join(' | ')} |`), ''); };
  const periodsShown = since === null ? [['all', 'all sessions']] : [['before', `before ${since}`], ['after', `from ${since}`], ...(identified.shown.size > 0 ? [['afterShown', 'of it, in sessions that show the new bound']] : [])];
  const columns = periodsShown.flatMap(([period, label]) => [[real, period, `${label}: sessions`], ...(replayed === null ? [] : [[replayed, period, `${label}: ${replayLabel}`]])]);
  lines.push(`Sessions: ${traces.length}. Estimated tokens are characters / 4 as Pi counts them. Re-read: the context from the first entry a batch changed to its end.`,
    ...(replayed === null ? [] : [`${replayLabel[0].toUpperCase()}${replayLabel.slice(1)}: what the same turns give with at most ${policy.maxTargets} targets per batch; its requests are the sessions' own.`]), '');
  for (const [scope, title] of [['active', 'Stretches in which the archive can fire (its trigger lies below the compaction level)'], ['all', 'All stretches']]) {
    lines.push(`### ${title}`, '');
    const row = (label, value) => [label, ...columns.map(([stats, period]) => { const cell = stats.periods[period]?.[scope]; return cell === undefined ? '' : value(cell); })];
    table(['', ...columns.map(([, , label]) => label)], [
      row('Sessions with a batch', (stats) => String(stats.sessions)),
      row('Requests with a usage figure', (stats) => fmt(stats.requests)),
      row('Batches', (stats) => fmt(stats.batches)),
      row('Batches per 1,000 requests', (stats) => stats.requests === 0 ? '' : (1000 * stats.batches / stats.requests).toFixed(1)),
      row('Entries per batch', (stats) => stats.batches === 0 ? '' : (stats.entries / stats.batches).toFixed(1)),
      row(`Batches of exactly ${OLD_BOUND} entries`, (stats) => pct(stats.atOldBound, stats.batches)),
      row(`Batches of more than ${OLD_BOUND} entries`, (stats) => pct(stats.aboveOldBound, stats.batches)),
      row(`Batches of exactly ${NEW_BOUND} entries`, (stats) => pct(stats.atNewBound, stats.batches)),
      row('Largest batch, entries', (stats) => String(stats.largest)),
      row('Released per batch, mean', (stats) => per(stats.release, stats.batches)),
      row('Released per batch, median', (stats) => fmt(stats.releaseMedian)),
      row('Released in all', (stats) => fmt(stats.release)),
      row('Re-read per batch, mean', (stats) => per(stats.reread, stats.batches)),
      row('Re-read per batch, median', (stats) => fmt(stats.rereadMedian)),
      row('Re-read after batches per 1,000 requests', (stats) => per(1000 * stats.reread, stats.requests)),
      row('Compactions', (stats) => String(stats.compactions)),
      row('Requests per compaction', (stats) => per(stats.requests, stats.compactions)),
      row('Requests counted above 95% of the window', (stats) => String(stats.nearWindow)),
      row('of them where Pi was not holding compaction back', (stats) => String(stats.nearWindowFree)),
    ]);
  }
  lines.push('### By model, stretches in which the archive can fire', '');
  const rows = [];
  for (const [stats, period, label] of columns) for (const [model, m] of Object.entries(stats.periods[period]?.active.models ?? {}).sort((x, y) => y[1].requests - x[1].requests))
    rows.push([label, model, fmt(m.requests), fmt(m.batches), m.requests === 0 ? '' : (1000 * m.batches / m.requests).toFixed(1), m.batches === 0 ? '' : (m.entries / m.batches).toFixed(1), per(m.release, m.batches), per(m.reread, m.batches)]);
  lines.push('| Period | Model | Requests | Batches | per 1,000 requests | Entries per batch | Released per batch | Re-read per batch |', '|---|---|---:|---:|---:|---:|---:|---:|', ...rows.map((row) => `| ${row.join(' | ')} |`), '');
  if (verifyDir !== null) {
    lines.push('### Which bound explains the sessions\' batches', '',
      `At each batch the planner is run on the session's own state with at most ${OLD_BOUND} and with at most ${NEW_BOUND} targets. A session does not record which bound it ran under. All stretches.`, '');
    table(['', ...periodsShown.filter(([period]) => period !== 'afterShown').map(([, label]) => label)], [['either', 'either'], ['oldOnly', `only ${OLD_BOUND}`], ['newOnly', `only ${NEW_BOUND}`], ['neither', 'neither']]
      .map(([key, label]) => [`Batches that ${label === 'neither' ? 'neither bound' : label === 'either' ? 'either bound' : `the bound of ${label.slice(5)} alone`} explains`, ...periodsShown.filter(([period]) => period !== 'afterShown').map(([period]) => String(identified.periods[period]?.[key] ?? 0))]));
  }
  if (since !== null) {
    // Per session from the instant on: the session beside its replay, so that a difference can be laid to a session.
    lines.push(`### Sessions from ${since}, stretches in which the archive can fire`, '',
      replayed === null ? 'The sessions\' own figures.' : `Where two figures stand in a cell, the first is the session's and the second that of its ${replayLabel}.`, '');
    const theirs = new Map((replayed?.sessions ?? []).filter((row) => row.period === 'after').map((row) => [row.file, row]));
    const pair = (row, key) => replayed === null ? fmt(row[key]) : `${fmt(row[key])} / ${fmt(theirs.get(row.file)?.[key] ?? 0)}`;
    const head = ['Session', 'Requests', 'Batches', 'Re-read after batches', 'Compactions', 'Above 95% of the window, Pi not holding compaction back', `Batches of exactly ${OLD_BOUND} entries`, `of more than ${OLD_BOUND}`, 'Largest',
      ...(verifyDir === null ? [] : [`only ${OLD_BOUND} explains`, `only ${NEW_BOUND} explains`, 'neither'])];
    lines.push(`| ${head.join(' | ')} |`, `|---|${head.slice(1).map(() => '---:').join('|')}|`,
      ...real.sessions.filter((row) => row.period === 'after').sort((x, y) => x.file.localeCompare(y.file)).map((row) => { const mine = identified.perSession.get(row.file);
        return `| ${[row.file.slice(0, 19), fmt(row.requests), pair(row, 'batches'), pair(row, 'reread'), pair(row, 'compactions'), pair(row, 'nearWindowFree'), row.atOldBound, row.aboveOldBound, row.largest,
          ...(verifyDir === null ? [] : [mine.oldOnly, mine.newOnly, mine.neither])].join(' | ')} |`; }), '');
  }
  console.log(lines.join('\n'));
}

// ---------------------------------------------------------------------------------------------------------------
// The report: the checks on the real sessions, the grid, and the protocol's decision rule.
const ACTIVE_WINDOWS = ['500000', '872000', '1000000'];
const add = (into, from) => { for (const [key, value] of Object.entries(from)) { if (typeof value === 'number') into[key] = (into[key] ?? 0) + value; else if (value && typeof value === 'object' && !Array.isArray(value)) add(into[key] ??= {}, value); } return into; };
const all = (cell) => cell.compactions.synced + cell.compactions.later + cell.compactions.overflow + cell.compactions.other;
const active = (cell, key) => ACTIVE_WINDOWS.reduce((n, window) => n + (cell.byWindow[window]?.[key] ?? 0), 0);
const activeAll = (cell) => ['synced', 'later', 'overflow', 'other'].reduce((n, key) => n + active(cell, key), 0);
const reread = (cell) => cell.reread + cell.summarized + cell.afterCompaction;
/** The sums of each cell found under `simDir`, one directory per cell. */
function cellsOf(simDir) {
  const cells = new Map();
  for (const policy of POLICIES) {
    const dir = join(simDir, policy.name.replace('/', '-'));
    let files = [];
    try { files = readdirSync(dir).filter((name) => name.endsWith('.json')); } catch { continue; }
    const total = { sessions: files.length, perSession: new Map(), releases: [] };
    for (const name of files) {
      const [run] = readJson(join(dir, name)).runs;
      add(total, { ...run, policy: undefined, maxOfWindow: undefined, releaseMedian: undefined, releases: undefined });
      total.maxOfWindow = Math.max(total.maxOfWindow ?? 0, run.maxOfWindow);
      if (run.releases) total.releases.push(...run.releases);
      total.perSession.set(name, run.compactions.synced + run.compactions.later + run.compactions.overflow + run.compactions.other);
    }
    cells.set(policy.name, total);
  }
  return cells;
}
/** The protocol's four criteria for a cell against the shipped cell: what it fails. */
function failures(cell, shipped, signed) {
  const fails = [];
  if (!(activeAll(cell) <= 0.9 * activeAll(shipped))) fails.push(`compactions ${signed(activeAll(cell) / activeAll(shipped) - 1)}, not 10% fewer`);
  if (!(reread(cell) <= reread(shipped))) fails.push(`re-read ${signed(reread(cell) / reread(shipped) - 1)}`);
  if (!(cell.batches <= shipped.batches)) fails.push(`batches ${signed(cell.batches / shipped.batches - 1)}`);
  if (!(active(cell, 'overflow') <= active(shipped, 'overflow') && cell.above95 <= shipped.above95)) fails.push(`overflow ${active(cell, 'overflow')} against ${active(shipped, 'overflow')}, requests above 95% ${cell.above95} against ${shipped.above95}`);
  return fails;
}
function report([simDir, verifyDir, calibrationFile, traceDir]) {
  const fmt = (n) => Math.round(n).toLocaleString('en-US'), pct = (x) => `${(100 * x).toFixed(1)}%`, signed = (x) => `${x >= 0 ? '+' : ''}${(100 * x).toFixed(1)}%`;
  const lines = [], table = (head, rows) => { lines.push(`| ${head.join(' | ')} |`, `|${head.map((_, i) => i === 0 ? '---' : '---:').join('|')}|`, ...rows.map((row) => `| ${row.join(' | ')} |`), ''); };
  const calibration = readJson(calibrationFile), traces = readdirSync(traceDir).filter((name) => name.endsWith('.json')).map((name) => readJson(join(traceDir, name)));

  // 1. The real sessions.
  const real = { requests: 0, batches: 0, entries: 0, release: 0, threshold: 0, other: 0, byWindow: {}, requestsByWindow: {} };
  for (const traceData of traces) {
    real.requests += traceData.assistants.filter((a) => a.valid).length;
    const partAt = partFinder(calibration.regimes[traceData.file]);
    for (const a of traceData.assistants) if (a.valid) { const window = partAt(a.at).window; real.requestsByWindow[window] = (real.requestsByWindow[window] ?? 0) + 1; }
    for (const turn of traceData.turns) if (turn.batch > 0) { real.batches++; real.entries += turn.batch; real.release += turn.saving[0] + turn.saving[1]; }
    for (const compaction of calibration.regimes[traceData.file].compactions) { real[compaction.kind]++; const slot = real.byWindow[compaction.window] ??= { threshold: 0, other: 0 }; slot[compaction.kind]++; }
  }
  const checked = readdirSync(verifyDir).filter((name) => name.endsWith('.json')).reduce((into, name) => add(into, readJson(join(verifyDir, name)).counts), {});
  lines.push(`Sessions: ${traces.length}; requests with a usage figure: ${fmt(real.requests)}; archive batches: ${fmt(real.batches)} (${fmt(real.entries)} entries, ${fmt(real.release)} estimated tokens released); compactions: ${real.threshold + real.other} (${real.other} not the threshold's).`, '',
    '### The real stream, teacher-forced', '',
    `- Completed turns: ${fmt(checked.boundaries)}; before the session's first batch: ${fmt(checked.inactive)}. Of the rest the shipped planner with the inferred window did what the session did at ${fmt(checked.bothNone + checked.sameBatch)} of ${fmt(checked.bothNone + checked.sameBatch + checked.otherBatch + checked.missedBatch + checked.extraBatch)}.`,
    `- Real batches reproduced entry for entry: ${fmt(checked.sameBatch)} of ${fmt(checked.sameBatch + checked.otherBatch + checked.extraBatch)}; another batch than the session's: ${checked.otherBatch}; a batch where the session had none: ${checked.missedBatch}; none where the session had one: ${checked.extraBatch}.`,
    `- Compactions: ${checked.compactions}. Pi's estimate before it equals the recorded \`tokensBefore\` at ${checked.sameEstimate}; Pi's preparation cuts where the session cut at ${checked.sameCut} of ${checked.cuts}.`,
    `- Requests before which Pi's estimate was above the compaction level without a compaction: ${checked.lateSmall} by at most ${fmt(CHECK_TOLERANCE)} tokens, ${checked.lateLarge} by more, of ${fmt(checked.requests)}.`, '');

  // 2. The grid.
  const cells = cellsOf(simDir), shipped = cells.get(POLICIES[0].name);
  lines.push('### The shipped cell, free-running, against the sessions', '');
  table(['', 'Sessions', 'Replay of 4,096 / 16', 'Difference'], [
    ['Batches', fmt(real.batches), fmt(shipped.batches), signed(shipped.batches / real.batches - 1)],
    ['Entries archived', fmt(real.entries), fmt(shipped.entries), signed(shipped.entries / real.entries - 1)],
    ['Estimated tokens released', fmt(real.release), fmt(shipped.release), signed(shipped.release / real.release - 1)],
    ['Compactions', String(real.threshold + real.other), String(all(shipped)), signed(all(shipped) / (real.threshold + real.other) - 1)],
    ['of them where the session compacted', String(real.threshold + real.other), `${shipped.compactions.synced + shipped.compactions.other} (cut at the same entry: ${shipped.sameCut})`, ''],
    ['at another request / by overflow / the session\'s not needed', '', `${shipped.compactions.later} / ${shipped.compactions.overflow} / ${shipped.skipped}`, ''],
  ]);
  lines.push(`Sessions per cell: ${[...cells.values()].map((cell) => cell.sessions).join(', ')}. Compactions that could not be prepared: ${[...cells.values()].map((cell) => cell.refused).join(', ')}.`, '', '### The grid: batches', '');
  const middle = (values) => values.length === 0 ? '' : fmt([...values].sort((x, y) => x - y)[Math.floor(values.length / 2)]);
  table(['Minimum / cap', 'Batches', 'vs shipped', 'Entries per batch', 'Released per batch', 'median', 'At the cap', 'Released in all', 'vs shipped', 'Re-read after batches', 'per batch', 'vs shipped'], [...cells].map(([name, cell]) => [name.replace('/', ' / '), fmt(cell.batches), signed(cell.batches / shipped.batches - 1),
    (cell.entries / cell.batches).toFixed(1), fmt(cell.release / cell.batches), middle(cell.releases), pct(cell.capBound / cell.batches), fmt(cell.release), signed(cell.release / shipped.release - 1), fmt(cell.reread), fmt(cell.reread / cell.batches), signed(cell.reread / shipped.reread - 1)]));
  lines.push('### The grid: compactions (sessions\' windows of 500,000 and more; with a 272,000 window the archive never fires)', '');
  const activeRequests = ACTIVE_WINDOWS.reduce((n, window) => n + (real.requestsByWindow[window] ?? 0), 0);
  lines.push(`Requests with a usage figure in those windows: ${fmt(activeRequests)}.`, '');
  table(['Minimum / cap', 'Compactions', 'vs shipped', 'Requests per compaction', 'Where the session compacted', 'At another request', 'By overflow', 'Given', 'Of the session\'s, never needed'], [...cells].map(([name, cell]) => [name.replace('/', ' / '), String(activeAll(cell)), signed(activeAll(cell) / activeAll(shipped) - 1),
    fmt(activeRequests / activeAll(cell)), String(active(cell, 'synced')), String(active(cell, 'later')), String(active(cell, 'overflow')), String(active(cell, 'other')), String(cell.pendingAtEnd)]));
  lines.push('### The grid: what it costs and what it risks', '');
  table(['Minimum / cap', 'Re-read in all', 'vs shipped', 'of it after batches', 'summarized', 'left after compaction', 'Thinking produced', 'Thinking batches took out', 'Live thinking per request', 'Context per request', 'Requests above 95%', 'Highest', 'Floor applied'], [...cells].map(([name, cell]) => [name.replace('/', ' / '), fmt(reread(cell)), signed(reread(cell) / reread(shipped) - 1),
    fmt(cell.reread), fmt(cell.summarized), fmt(cell.afterCompaction), fmt(cell.thinkingProduced), fmt(cell.thinkingDropped), fmt(cell.thinkingAlive / cell.requests), fmt(cell.contextTokens / cell.requests), String(cell.above95), pct(cell.maxOfWindow), String(cell.floorHits)]));
  lines.push('### Where the risk lies: stretches in which the session itself ran more than 6,000 tokens above its compaction level, and the rest', '');
  table(['Minimum / cap', 'Overflow in such stretches', 'elsewhere', 'Requests above 95% in such stretches', 'elsewhere', 'Compactions at another request in such stretches'], [...cells].map(([name, cell]) => { const inside = cell.aboveLevelStretch ?? { overflow: 0, above95: 0, later: 0 };
    return [name.replace('/', ' / '), String(inside.overflow), String(cell.compactions.overflow - inside.overflow), String(inside.above95), String(cell.above95 - inside.above95), String(inside.later)]; }));
  lines.push('### How the counts of the requests were arrived at', '');
  table(['Minimum / cap', 'Carried by the session\'s change', 'Across a compaction of the session', 'Started from the session\'s request at a common compaction', 'Started from a like request after the branch\'s own', 'Held at the floor'], [...cells].map(([name, cell]) => { const how = cell.counted ?? {};
    return [name.replace('/', ' / '), fmt(how.carried ?? 0), fmt(how.acrossSessionCompaction ?? 0), fmt(how.anchoredOnCurrent ?? 0), fmt(how.anchored ?? 0), fmt(cell.floorHits)]; }));
  lines.push('### Compactions by window', '');
  const windows = [...new Set([...cells.values()].flatMap((cell) => Object.keys(cell.byWindow)))].sort((x, y) => Number(x) - Number(y));
  table(['Minimum / cap', ...windows.map((window) => `${fmt(Number(window))}`)], [['requests with a usage figure', ...windows.map((window) => fmt(real.requestsByWindow[window] ?? 0))],
    ['sessions (threshold + other)', ...windows.map((window) => { const slot = real.byWindow[window] ?? { threshold: 0, other: 0 }; return `${slot.threshold} + ${slot.other}`; })],
    ...[...cells].map(([name, cell]) => [name.replace('/', ' / '), ...windows.map((window) => { const slot = cell.byWindow[window] ?? {}; return String((slot.synced ?? 0) + (slot.later ?? 0) + (slot.overflow ?? 0) + (slot.other ?? 0)); })])]);
  lines.push('### Sessions with fewer, as many, more compactions than under the shipped cell', '');
  table(['Minimum / cap', 'Fewer', 'As many', 'More'], [...cells].filter(([name]) => name !== POLICIES[0].name).map(([name, cell]) => { let fewer = 0, same = 0, more = 0;
    for (const [file, count] of cell.perSession) { const base = shipped.perSession.get(file); if (count < base) fewer++; else if (count > base) more++; else same++; } return [name.replace('/', ' / '), String(fewer), String(same), String(more)]; }));

  // 3. The decision rule of the protocol.
  lines.push('### Decision rule', '');
  const verdicts = [...cells].filter(([name]) => name !== POLICIES[0].name).map(([name, cell]) => ({ name, cell, fails: failures(cell, shipped, signed) }));
  for (const { name, fails } of verdicts) lines.push(`- ${name.replace('/', ' / ')}: ${fails.length === 0 ? 'candidate' : `no (${fails.join('; ')})`}`);
  const candidates = verdicts.filter((verdict) => verdict.fails.length === 0).sort((x, y) => activeAll(x.cell) - activeAll(y.cell) || x.cell.batches - y.cell.batches);
  lines.push('', candidates.length > 0 ? `Recommended for a pilot by the rule: ${candidates[0].name.replace('/', ' / ')}.` : 'No cell is a candidate by the rule.', '');
  console.log(lines.join('\n'));
}

/** `sensitivity GRID_DIR LABEL=DIR ...`: the cells run under other factors, against the shipped cell of the grid, which no factor changes. */
function sensitivity([gridDir, ...settings]) {
  const signed = (x) => `${x >= 0 ? '+' : ''}${(100 * x).toFixed(1)}%`, shipped = cellsOf(gridDir).get(POLICIES[0].name);
  const lines = ['| Factors | Minimum / cap | Compactions | Batches | Re-read | Overflow | Requests above 95% | By the rule |', '|---|---|---:|---:|---:|---:|---:|---|'];
  const wanted = new Set(settings.flatMap((setting) => [...cellsOf(setting.split('=')[1]).keys()]));
  for (const [label, dir] of [['as calibrated', gridDir], ...settings.map((setting) => setting.split('='))]) {
    const cells = cellsOf(dir), base = cells.get(POLICIES[0].name) ?? shipped;
    for (const [name, cell] of cells) {
      if (name === POLICIES[0].name || !wanted.has(name)) continue;
      const fails = failures(cell, base, signed);
      lines.push(`| ${label} | ${name.replace('/', ' / ')} | ${activeAll(cell)} (${signed(activeAll(cell) / activeAll(base) - 1)}) | ${signed(cell.batches / base.batches - 1)} | ${signed(reread(cell) / reread(base) - 1)} | ${active(cell, 'overflow')} | ${cell.above95} against ${base.above95} | ${fails.length === 0 ? 'candidate' : `no (${fails.join('; ')})`} |`);
    }
  }
  console.log(lines.join('\n'));
}

// ---------------------------------------------------------------------------------------------------------------
const [mode, ...rest] = process.argv.slice(2);
const readJson = (file) => JSON.parse(readFileSync(file, 'utf8'));
if (mode === 'selftest') await selftest(rest);
else if (mode === 'trace') {
  const [archiveArg, sessionFile, outFile] = rest;
  const sdk = await load(archiveArg);
  writeFileSync(outFile, JSON.stringify({ file: basename(sessionFile), sdkVersion: sdk.sdkVersion, ...trace(sdk, await readPath(sessionFile)) }));
} else if (mode === 'calibrate') {
  const [traceDir, outFile] = rest;
  const traces = readdirSync(traceDir).filter((name) => name.endsWith('.json')).sort().map((name) => readJson(join(traceDir, name)));
  writeFileSync(outFile, JSON.stringify({ kappa: kappaOf(traces), regimes: Object.fromEntries(traces.map((traceData) => [traceData.file, regimesOf(traceData)])) }));
} else if (mode === 'verify' || mode === 'sim') {
  const [archiveArg, sessionFile, traceFile, calibrationFile, outFile, policyNames, scales] = rest;
  const sdk = await load(archiveArg), traceData = readJson(traceFile), calibration = readJson(calibrationFile), regimes = calibration.regimes[basename(sessionFile)];
  const path = await readPath(sessionFile);
  assert.equal(path.length, traceData.pathLength);
  if (mode === 'verify') writeFileSync(outFile, JSON.stringify({ file: basename(sessionFile), ...verify(sdk, path, traceData, regimes) }));
  else {
    const policies = policyNames && policyNames !== 'all' ? POLICIES.filter((policy) => policyNames.split(',').includes(policy.name)) : POLICIES;
    const scale = Object.fromEntries((scales ?? '').split(',').filter(Boolean).map((pair) => { const [name, value] = pair.split('='); return [name, Number(value)]; }));
    writeFileSync(outFile, JSON.stringify({ file: basename(sessionFile), scale, runs: simulate(sdk, path, traceData, regimes, calibration.kappa, policies, scale) }));
  }
} else if (mode === 'overflows') {
  // Diagnostic: every compaction by overflow of the given cells in one session, with what Pi's check saw before the request.
  const [archiveArg, sessionFile, traceFile, calibrationFile, policyNames] = rest;
  const sdk = await load(archiveArg), traceData = readJson(traceFile), calibration = readJson(calibrationFile);
  const policies = POLICIES.filter((policy) => policyNames.split(',').includes(policy.name)), last = new Map();
  simulate(sdk, await readPath(sessionFile), traceData, calibration.regimes[basename(sessionFile)], calibration.kappa, policies, {}, (policy, event) => {
    if (event.type === 'batch') last.set(policy, event.turn);
    if (event.type === 'compaction' && event.how === 'overflow') console.log(JSON.stringify({ file: basename(sessionFile).slice(0, 19), policy, ...event, batchAtPreviousTurn: last.get(policy) === event.turn - 1 }));
  });
} else if (mode === 'follow') {
  // Diagnostic: one cell in one session, every compaction with its request number, beside the session's own.
  const [archiveArg, sessionFile, traceFile, calibrationFile, policyName] = rest;
  const sdk = await load(archiveArg), traceData = readJson(traceFile), calibration = readJson(calibrationFile), regimes = calibration.regimes[basename(sessionFile)];
  const requestOf = (at) => traceData.assistants.findIndex((a) => a.at > at), kinds = new Map(regimes.compactions.map((compaction) => [compaction.at, compaction.kind]));
  console.log(JSON.stringify({ session: traceData.compactions.map((compaction) => [requestOf(compaction.at), kinds.get(compaction.at), compaction.tokensBefore]) }));
  const usages = [];
  simulate(sdk, await readPath(sessionFile), traceData, regimes, calibration.kappa, POLICIES.filter((policy) => policy.name === policyName), {}, (_policy, event) => {
    if (event.type === 'usage') usages.push(event.usage);
    else if (event.type === 'compaction') console.log(JSON.stringify({ request: event.turn, how: event.how, seen: event.seen ?? null }));
  });
  const real = traceData.assistants.filter((a) => a.valid).map((a) => a.usage);
  const apart = usages.map((usage, n) => usage - real[n]), first = apart.findIndex((d) => d !== 0);
  console.log(JSON.stringify({ requests: usages.length, firstDifferentUsageAt: first, differing: apart.filter((d) => d !== 0).length, largest: Math.max(...apart.map(Math.abs)), sample: apart.filter((_, n) => n % 1500 === 0) }));
} else if (mode === 'batches') batches(rest);
else if (mode === 'report') report(rest);
else if (mode === 'sensitivity') sensitivity(rest);
else throw Error('Usage: replay.mjs selftest|trace|calibrate|verify|sim|batches|overflows|report|sensitivity ... (see the header)');
