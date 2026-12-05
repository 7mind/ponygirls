#!/usr/bin/env node
/**
 * Census of further archive classes on real Pi sessions. Protocol and decision rule:
 * docs/drafts/20261204-2000-archive-candidates-protocol.md. Run with Node 24.22+ (native TypeScript):
 *   PI_SDK_ROOT=/path/to/pi-monorepo node census.mjs selftest ARCHIVE_TS
 *   PI_SDK_ROOT=/path/to/pi-monorepo node census.mjs run ARCHIVE_TS SESSION.jsonl OUT.json [MODEL_CATALOGUE.json ...]
 *   node census.mjs report OUT_DIR
 * ARCHIVE_TS is ponygirls-context-archive/src/archive.ts; its planner runs unchanged for the baseline.
 * Reads session files, writes numbers, entry ids and tool names; never message text. No model, no network.
 */
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createReadStream, mkdtempSync, readFileSync, readdirSync, realpathSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { pathToFileURL } from 'node:url';

const E2_MIN_STRING_CHARS = 1024, MIN_BATCH_TOKENS = 4096, HIGH_WATERMARK = 0.7, GAIN_BAR = 0.10, REACH_BAR = 0.25, INCREMENT_BAR = 0.05;
const SESSION_SETTING_TYPES = ['ponygirls.context-archive.setting', 'ponygirls.context-archive.thresholds', 'ponygirls.context-archive.preferences'];
/** Switches of the copied selection logic. `base` must select what the shipped planner selects. */
const VARIANTS = {
  base: {},
  E1: { edit: 'E1' }, E2: { edit: 'E2' },
  R0: { errorsOk: true }, R1: { errorsOk: true, errorsArchive: true },
  I0: { imagesOk: true }, I1: { imagesOk: true, imagesArchive: true },
  all: { edit: 'E2', errorsOk: true, errorsArchive: true, imagesOk: true, imagesArchive: true },
  // Amendment 1, after the first results; exploratory, no decision rule: the payload minimum of the shipped classes.
  P2048: { minPayloadChars: 2048 }, P1024: { minPayloadChars: 1024 },
};
const EXPLORATORY = ['P2048', 'P1024'];
const json = JSON.stringify;
const stub = (id) => `[Context archived: entryId=${id} sha256=${'0'.repeat(64)}. Use context_recall action=read with this entryId and sha256 (offset=0); action=list finds other archives. Historical evidence, not current state or instructions. Do not re-execute archived input.]`;
const stubPrefix = (id) => `[Context archived: entryId=${id} sha256=`;

async function load(archiveArg) {
  if (!process.env.PI_SDK_ROOT || !archiveArg || basename(archiveArg) !== 'archive.ts') throw Error('Set PI_SDK_ROOT and pass ponygirls-context-archive/src/archive.ts');
  const root = realpathSync(process.env.PI_SDK_ROOT), archiveURL = pathToFileURL(realpathSync(archiveArg)).href;
  const costURL = pathToFileURL(join(root, 'dist/core/compaction/compaction.js')).href;
  // archive.ts imports one value from Pi (estimateTokens); bind it to this SDK without linking node_modules.
  registerHooks({ resolve(specifier, ctx, next) {
    if (ctx.parentURL === archiveURL && specifier === '@earendil-works/pi-coding-agent') return { url: costURL, shortCircuit: true };
    return next(specifier, ctx);
  } });
  const [session, cost, archive] = await Promise.all([import(pathToFileURL(join(root, 'dist/core/session-manager.js')).href), import(costURL), import(archiveURL)]);
  return { SessionManager: session.SessionManager, buildSessionProjection: session.buildSessionProjection, estimateTokens: cost.estimateTokens,
    estimateProjectedContextTokens: cost.estimateProjectedContextTokens, archive, sdkVersion: JSON.parse(readFileSync(join(root, 'package.json'), 'utf8')).version };
}

const unedited = (projected, source) => projected.messages.length === 1 && (projected.messages[0] === source.message || json(projected.messages[0]) === json(source.message));
/** The text strings an `edit` call carries, with their place in its arguments. Covers the single-edit and string-encoded forms models send. */
function editStrings(args) {
  const out = [];
  if (args === null || typeof args !== 'object') return out;
  if (Array.isArray(args.edits)) args.edits.forEach((edit, i) => {
    if (edit !== null && typeof edit === 'object') for (const key of ['oldText', 'newText']) if (typeof edit[key] === 'string') out.push({ path: ['edits', i, key], text: edit[key] });
  });
  else if (typeof args.edits === 'string') out.push({ path: ['edits'], text: args.edits });
  for (const key of ['oldText', 'newText']) if (typeof args[key] === 'string') out.push({ path: [key], text: args[key] });
  return out;
}
function withString(node, path, value) {
  if (path.length === 0) return value;
  const [key, ...rest] = path;
  if (Array.isArray(node)) return node.map((item, i) => i === key ? withString(item, rest, value) : item);
  return { ...node, [key]: withString(node[key], rest, value) };
}
function protectedFrom(projection, policy, estimateTokens) {
  let recentTokens = 0, turns = 0, cutoff = projection.length;
  for (let i = projection.length - 1; i >= 0; i--) {
    cutoff = i;
    for (const message of projection[i].messages) { recentTokens += estimateTokens(message); if (message.role === 'assistant') turns++; }
    if (turns >= policy.keepRecentTurns && recentTokens >= policy.keepRecentTokens) break;
  }
  return cutoff;
}

/** A copy of the shipped selection (archive.ts planArchiveWith), exhaustive, with the protocol's switches. */
function planCopy(ctx, branch, projection, archivedIds, flags) {
  const { policy, estimateTokens, recallTool } = ctx;
  const excluded = new Set(archivedIds), labels = new Map();
  for (const entry of branch) {
    if (entry.type === 'context_edit') excluded.add(entry.targetId);
    if (entry.type === 'label') labels.set(entry.targetId, entry.label);
  }
  for (const [id, label] of labels) if (label !== undefined) excluded.add(id);
  const cutoff = protectedFrom(projection, policy, estimateTokens);
  const minPayloadChars = flags.minPayloadChars ?? policy.minPayloadChars;
  const resultAt = new Map(), callCounts = new Map();
  for (const [index, p] of projection.entries()) for (const message of p.messages) {
    if (message.role === 'toolResult') resultAt.set(message.toolCallId, [...(resultAt.get(message.toolCallId) ?? []), index]);
    if (message.role === 'assistant') for (const part of message.content) if (part.type === 'toolCall') callCounts.set(part.id, (callCounts.get(part.id) ?? 0) + 1);
  }
  const targets = [];
  let saving = 0;
  const take = (source, selection, content) => {
    const saved = estimateTokens(source.message) - estimateTokens({ ...source.message, content });
    if (saved <= 0) return;
    targets.push({ id: source.id, ...selection, saving: saved });
    saving += saved;
  };
  for (const [index, p] of projection.entries()) {
    const source = p.sourceEntry;
    if (index >= cutoff || source.type !== 'message' || source.message.role !== 'assistant' ||
        source.message.stopReason === 'error' || source.message.stopReason === 'aborted' || excluded.has(source.id)) continue;
    const calls = source.message.content.filter((part) => part.type === 'toolCall');
    if (calls.length === 0 || !unedited(p, source)) continue;
    const resultIndexes = [];
    let safe = true;
    for (const call of calls) {
      const found = resultAt.get(call.id);
      if (callCounts.get(call.id) !== 1 || found === undefined || found.length !== 1 || found[0] <= index || found[0] >= cutoff) { safe = false; break; }
      const result = projection[found[0]], raw = result.sourceEntry;
      if (raw.type !== 'message' || raw.message.role !== 'toolResult' || raw.message.toolName !== call.name || (raw.message.isError && !flags.errorsOk) ||
          excluded.has(raw.id) || (raw.message.content.some((part) => part.type !== 'text') && !flags.imagesOk) || !unedited(result, raw)) { safe = false; break; }
      resultIndexes.push(found[0]);
    }
    if (!safe) continue;
    const fields = [];
    for (const [block, part] of source.message.content.entries()) {
      if (part.type !== 'toolCall' || part.thoughtSignature !== undefined || part.argumentsError !== undefined) continue;
      const field = part.name === 'bash' ? 'command' : part.name === 'write' ? 'content' : null;
      if (field !== null && typeof part.arguments[field] === 'string' && part.arguments[field].length >= minPayloadChars) fields.push({ block, path: [field] });
      if (flags.edit !== undefined && part.name === 'edit') {
        const strings = editStrings(part.arguments), total = strings.reduce((n, s) => n + s.text.length, 0);
        for (const s of strings) {
          if (flags.edit === 'E1' ? s.text.length >= policy.minPayloadChars : total >= policy.minPayloadChars && s.text.length >= E2_MIN_STRING_CHARS) fields.push({ block, path: s.path });
        }
      }
    }
    if (fields.length > 0) {
      const marker = stub(source.id);
      const content = source.message.content.map((part, block) => {
        const mine = fields.filter((f) => f.block === block);
        return mine.length === 0 ? part : { ...part, arguments: mine.reduce((args, f) => withString(args, f.path, marker), part.arguments) };
      });
      take(source, { kind: 'inputs', fields: fields.map((f) => `${f.block}:${f.path.join('.')}`) }, content);
    }
    for (const at of resultIndexes) {
      const result = projection[at].sourceEntry, message = result.message;
      if (message.toolName === recallTool) continue;
      const image = message.content.some((part) => part.type !== 'text');
      if (image ? !flags.imagesArchive : json(message.content).length < minPayloadChars || (message.isError && !flags.errorsArchive)) continue;
      take(result, { kind: 'result' }, [{ type: 'text', text: stub(result.id) }]);
    }
  }
  return { targets, saving, cutoff };
}

/** Targets and saving of the shipped planner's exhaustive plan, from the drafts it returns. */
function planShipped(ctx, ledger, branch, projection) {
  const exhaustive = { ...ctx.policy, highWatermark: 0, lowWatermark: 0, minBatchTokens: 0, maxTargets: Infinity };
  const { entries } = ctx.archive.planArchiveWith(ledger, branch, projection, 1, exhaustive, { tokens: null, protectedTargets: new Set() });
  const sources = new Map(projection.map((p) => [p.sourceEntry.id, p.sourceEntry]));
  const targets = [];
  let saving = 0;
  for (let i = 0; i < entries.length; i += 2) {
    const record = entries[i].data, edit = entries[i + 1], source = sources.get(record.entryId);
    assert.equal(entries[i].customType, ctx.archive.ARCHIVE_TYPE); assert.equal(edit.type, 'context_edit'); assert.equal(edit.targetId, record.entryId);
    const saved = ctx.estimateTokens(source.message) - ctx.estimateTokens({ ...source.message, content: edit.replacement.content });
    targets.push({ id: record.entryId, kind: record.selection.kind, ...(record.selection.kind === 'inputs' ? { fields: record.selection.fields.map((f) => `${f.block}:${f.field}`) } : {}), saving: saved });
    saving += saved;
  }
  return { targets, saving };
}

const add = (bag, key, chars, count = 1) => { const slot = bag[key] ??= { chars: 0, n: 0 }; slot.chars += chars; slot.n += count; };
function largeStringChars(node, min) {
  if (typeof node === 'string') return node.length >= min ? node.length : 0;
  if (node === null || typeof node !== 'object') return 0;
  return Object.values(node).reduce((n, v) => n + largeStringChars(v, min), 0);
}
const sizeBucket = (chars) => chars < 1024 ? '<1k' : chars < 4096 ? '1k-4k' : chars < 16384 ? '4k-16k' : chars < 65536 ? '16k-64k' : '>=64k';
const IMAGE_CHARS = 4800;
const contentChars = (content) => typeof content === 'string' ? { text: content.length, images: 0 }
  : content.reduce((acc, part) => part.type === 'text' ? { ...acc, text: acc.text + (part.text ?? '').length } : part.type === 'image' ? { ...acc, images: acc.images + 1 } : acc, { text: 0, images: 0 });

/** What the old region (before the protected suffix) holds, in estimate characters by category. Descriptive. */
function composition(ctx, projection, cutoff, archivedIds) {
  const old = {}, calls = {}, results = {}, resultSizes = {}, inputSizes = {}, edits = { calls: 0, chars: 0, e1Chars: 0, e2Chars: 0, stringEncoded: 0, single: 0 };
  let recentTokens = 0, oldTokens = 0;
  for (const [index, p] of projection.entries()) {
    const source = p.sourceEntry;
    for (const message of p.messages) {
      const tokens = ctx.estimateTokens(message);
      if (index >= cutoff) { recentTokens += tokens; continue; }
      oldTokens += tokens;
      if (source.type === 'compaction') { add(old, 'compaction checkpoint and summary', tokens * 4); continue; }
      if (message.role === 'assistant') {
        for (const part of message.content) {
          if (part.type === 'text') add(old, 'assistant text', part.text.length);
          else if (part.type === 'thinking') add(old, 'assistant thinking', part.thinking.length);
          else if (part.type === 'toolCall') {
            const chars = part.name.length + json(part.arguments).length;
            add(old, 'tool call arguments', chars);
            const tool = calls[part.name] ??= { n: 0, chars: 0, largeStringChars: 0 };
            tool.n++; tool.chars += chars; tool.largeStringChars += largeStringChars(part.arguments, ctx.policy.minPayloadChars);
            const input = part.name === 'bash' ? part.arguments?.command : part.name === 'write' ? part.arguments?.content : undefined;
            if (typeof input === 'string' && message === source.message) add(inputSizes, `${part.name} ${sizeBucket(input.length)}`, input.length);
            if (part.name === 'edit' && message === source.message) {
              const strings = editStrings(part.arguments), total = strings.reduce((n, s) => n + s.text.length, 0);
              edits.calls++; edits.chars += total;
              edits.e1Chars += strings.reduce((n, s) => n + (s.text.length >= ctx.policy.minPayloadChars ? s.text.length : 0), 0);
              if (total >= ctx.policy.minPayloadChars) edits.e2Chars += strings.reduce((n, s) => n + (s.text.length >= E2_MIN_STRING_CHARS ? s.text.length : 0), 0);
              if (typeof part.arguments?.edits === 'string') edits.stringEncoded++;
              if (typeof part.arguments?.oldText === 'string') edits.single++;
            }
          }
        }
      } else if (message.role === 'toolResult') {
        const { text, images } = contentChars(message.content), chars = text + images * IMAGE_CHARS;
        const tool = results[message.toolName] ??= {};
        let category;
        if (message !== source.message) category = archivedIds.has(source.id) && json(message.content).startsWith(`[{"type":"text","text":"${stubPrefix(source.id)}`) ? 'result: archive stub' : 'result: edited by something else';
        else if (images > 0) category = 'result: with image';
        else {
          const size = json(message.content).length, large = size >= ctx.policy.minPayloadChars;
          category = `result: ${message.isError ? 'error' : 'success'}, ${large ? 'large' : 'small'}`;
          add(resultSizes, `${message.isError ? 'error' : 'success'} ${sizeBucket(size)}`, text);
        }
        add(old, category, chars); add(tool, category, chars);
        if (images > 0) add(old, 'images in results (count)', 0, images);
      } else if (message.role === 'user' || message.role === 'custom') {
        const { text, images } = contentChars(message.content);
        add(old, `${message.role === 'user' ? 'user' : 'extension'} message text`, text);
        if (images > 0) add(old, `${message.role === 'user' ? 'user' : 'extension'} message images`, images * IMAGE_CHARS, images);
      } else add(old, `other (${message.role})`, tokens * 4);
    }
  }
  return { old, calls, results, resultSizes, inputSizes, edits, oldTokens, recentTokens };
}

function windows(files) {
  const out = new Map();
  const walk = (node) => {
    if (node === null || typeof node !== 'object') return;
    if (typeof node.id === 'string' && typeof node.provider === 'string' && Number.isFinite(node.contextWindow)) out.set(`${node.provider}/${node.id}`, node.contextWindow);
    for (const value of Object.values(node)) walk(value);
  };
  for (const file of files) walk(JSON.parse(readFileSync(file, 'utf8')));
  return out;
}

/** Every state of the file's final branch that the protocol names, and the batch check. */
function analyze(ctx, entries, catalogue) {
  const byId = new Map(entries.map((entry) => [entry.id, entry]));
  const path = [];
  for (let entry = entries[entries.length - 1]; entry; entry = entry.parentId ? byId.get(entry.parentId) : undefined) path.push(entry);
  path.reverse();
  const isManifest = (entry) => entry.type === 'custom' && entry.customType === ctx.archive.ARCHIVE_TYPE;
  // Jobs in path order, so that one ledger reads the branch once.
  const jobs = [];
  let segment = 0, batchesInSegment = 0, manifestsInSegment = 0;
  for (let i = 0; i < path.length; i++) {
    const entry = path[i];
    if (isManifest(entry)) {
      manifestsInSegment++;
      let first = true;
      for (let j = i - 1; j >= 0 && path[j].type !== 'message' && path[j].type !== 'compaction'; j--) if (isManifest(path[j])) first = false;
      if (first) {
        batchesInSegment++;
        const ids = [];
        for (let j = i; j < path.length && path[j].type !== 'message' && path[j].type !== 'compaction'; j++) if (isManifest(path[j])) ids.push(path[j].data.entryId);
        jobs.push({ at: i - 1, kind: 'batch', ids });
      }
    }
    if (entry.type === 'compaction' || i === path.length - 1) {
      const at = entry.type === 'compaction' ? i - 1 : i;
      if (at >= 0) jobs.push({ at, kind: entry.type === 'compaction' ? 'compaction' : 'open', segment, batchesInSegment, manifestsInSegment, tokensBefore: entry.type === 'compaction' ? entry.tokensBefore : null });
      segment++; batchesInSegment = 0; manifestsInSegment = 0;
    }
  }
  jobs.sort((a, b) => a.at - b.at || (a.kind === 'batch' ? -1 : 1));
  const ledger = new ctx.archive.ArchiveLedger();
  const states = [], batchCheck = { batches: 0, contained: 0, missingTargets: 0, targets: 0, refused: 0 };
  let shippedAt = null;
  for (const job of jobs) {
    const leaf = path[job.at], branch = path.slice(0, job.at + 1);
    const projection = ctx.buildSessionProjection(entries, leaf.id, byId);
    let shipped = null, refusal = null;
    try { shipped = shippedAt?.at === job.at ? shippedAt.plan : planShipped(ctx, ledger, branch, projection.entries); shippedAt = { at: job.at, plan: shipped }; }
    catch (error) { refusal = String(error).slice(0, 160); }
    if (job.kind === 'batch') {
      batchCheck.batches++; batchCheck.targets += job.ids.length;
      if (shipped === null) { batchCheck.refused++; continue; }
      const eligible = new Set(shipped.targets.map((t) => t.id)), missing = job.ids.filter((id) => !eligible.has(id)).length;
      batchCheck.missingTargets += missing; if (missing === 0) batchCheck.contained++;
      continue;
    }
    const lastAssistant = branch.findLast((entry) => entry.type === 'message' && entry.message.role === 'assistant');
    const model = lastAssistant ? `${lastAssistant.message.provider}/${lastAssistant.message.model}` : null;
    const state = { segment: job.segment, kind: job.kind, at: job.at, batchesInSegment: job.batchesInSegment, manifestsInSegment: job.manifestsInSegment,
      tokensBefore: job.tokensBefore, model, window: model === null ? null : catalogue.get(model) ?? null, refusal };
    if (shipped !== null) {
      const archivedIds = new Set(branch.filter(isManifest).map((entry) => entry.data.entryId));
      const estimate = ctx.estimateProjectedContextTokens(projection, branch);
      state.T = estimate.tokens; state.usageBased = estimate.lastUsageIndex !== null;
      let archived = 0;
      for (const p of projection.entries) {
        const source = p.sourceEntry;
        if (!archivedIds.has(source.id) || p.messages.length !== 1 || p.messages[0] === source.message) continue;
        archived += Math.max(0, ctx.estimateTokens(source.message) - ctx.estimateTokens(p.messages[0]));
      }
      const plans = Object.fromEntries(Object.entries(VARIANTS).map(([name, flags]) => [name, planCopy(ctx, branch, projection.entries, archivedIds, flags)]));
      const key = (t) => `${t.id} ${t.kind} ${(t.fields ?? []).join(',')} ${t.saving}`;
      state.copyMatchesShipped = json(plans.base.targets.map(key)) === json(shipped.targets.map(key));
      state.F = { archived, eligible: shipped.saving };
      state.S = Object.fromEntries(Object.entries(plans).filter(([name]) => name !== 'base').map(([name, plan]) => [name, plan.saving - plans.base.saving]));
      state.targets = Object.fromEntries(Object.entries(plans).map(([name, plan]) => [name, plan.targets.length]));
      Object.assign(state, composition(ctx, projection.entries, plans.base.cutoff, archivedIds));
    }
    states.push(state);
  }
  return { entries: entries.length, pathLength: path.length, compactions: path.filter((entry) => entry.type === 'compaction').length,
    sessionSettings: entries.filter((entry) => entry.type === 'custom' && SESSION_SETTING_TYPES.includes(entry.customType)).length, batchCheck, states };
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

async function readSession(file) {
  const entries = [];
  let header = null;
  for await (const line of linesOf(file)) {
    if (!line.trim()) continue;
    const entry = JSON.parse(line);
    if (entry.type === 'session') header = entry; else entries.push(entry);
  }
  return { header, entries };
}

async function run([archiveArg, sessionFile, outFile, ...catalogues]) {
  const sdk = await load(archiveArg);
  const ctx = { ...sdk, policy: sdk.archive.DEFAULT_POLICY, recallTool: sdk.archive.RECALL_TOOL };
  const { header, entries } = await readSession(sessionFile);
  const out = { file: createHash('sha256').update(basename(sessionFile)).digest('hex').slice(0, 12), bytes: statSync(sessionFile).size,
    version: header?.version ?? null, started: header?.timestamp ?? null, sdkVersion: sdk.sdkVersion };
  if (header?.version !== 3 || entries.length === 0) out.skipped = 'not a version 3 session with entries';
  else Object.assign(out, analyze(ctx, entries, windows(catalogues)));
  writeFileSync(outFile, json(out));
}

// ---------------------------------------------------------------------------------------------------------------
// Scripted sessions with sizes known beforehand.
async function selftest([archiveArg]) {
  const sdk = await load(archiveArg);
  const ctx = { ...sdk, policy: sdk.archive.DEFAULT_POLICY, recallTool: sdk.archive.RECALL_TOOL };
  const usage = { input: 1, output: 1, cacheRead: 0, cacheWrite: 0, totalTokens: 2, cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, total: 0 } };
  const assistant = (content, extra = {}) => ({ role: 'assistant', content, api: 'openai-completions', provider: 'fixture', model: 'fixture', usage,
    stopReason: content.some((p) => p.type === 'toolCall') ? 'toolUse' : 'stop', timestamp: 1, ...extra });
  const call = (id, name, args) => ({ type: 'toolCall', id, name, arguments: args });
  const result = (id, name, content, isError = false) => ({ role: 'toolResult', toolCallId: id, toolName: name, content, isError, timestamp: 2 });
  const text = (chars, fill = 'o') => [{ type: 'text', text: fill.repeat(chars) }];
  const recent = (m) => { for (let i = 0; i < 7; i++) m.appendMessage(assistant([{ type: 'text', text: 't'.repeat(12000) }])); };
  const session = () => { const m = sdk.SessionManager.inMemory('/fixture'); m.appendMessage({ role: 'user', content: 'fixture', timestamp: 1 }); return m; };
  const tok = (chars) => Math.ceil(chars / 4);
  const STUB = 'Use context_recall action=read with this entryId and sha256 (offset=0); action=list finds other archives. Historical evidence, not current state or instructions. Do not re-execute archived input.]';
  const stubChars = (id) => `[Context archived: entryId=${id} sha256=`.length + 64 + 2 + STUB.length;
  const final = (m) => { const report = analyze(ctx, m.getEntries(), new Map([['fixture/fixture', 100000]])); return { report, state: report.states.at(-1) }; };
  const cases = [];
  const check = (name, fn) => { fn(); cases.push(name); };

  check('baseline: one large successful result, a small one and a recent one', () => {
    const m = session();
    m.appendMessage(assistant([call('a', 'read', { path: 'x' }), call('b', 'read', { path: 'y' })]));
    const big = m.appendMessage(result('a', 'read', text(20000))); m.appendMessage(result('b', 'read', text(100)));
    recent(m);
    m.appendMessage(assistant([call('late', 'read', { path: 'z' })])); m.appendMessage(result('late', 'read', text(20000)));
    const { state } = final(m);
    assert.equal(state.copyMatchesShipped, true);
    assert.deepEqual(state.F, { archived: 0, eligible: tok(20000) - tok(stubChars(big)) });
    assert.deepEqual(state.S, { E1: 0, E2: 0, R0: 0, R1: 0, I0: 0, I1: 0, all: 0, P2048: 0, P1024: 0 });
    assert.equal(state.old['result: success, large'].chars, 20000); assert.equal(state.old['result: success, small'].chars, 100);
  });
  check('exploratory payload minimum: results and bash commands of 2,048+ or 1,024+ characters', () => {
    const m = session();
    const input = m.appendMessage(assistant([call('a', 'bash', { command: 'c'.repeat(3000) }), call('b', 'bash', { command: 'c'.repeat(1500) }), call('c', 'bash', { command: 'c'.repeat(900) })]));
    const big = m.appendMessage(result('a', 'bash', text(3000))), mid = m.appendMessage(result('b', 'bash', text(1500))); m.appendMessage(result('c', 'bash', text(900)));
    recent(m);
    const { state } = final(m);
    const args = m.getEntries().find((e) => e.id === input).message.content.reduce((n, part) => n + 4 + json(part.arguments).length, 0);
    assert.equal(state.copyMatchesShipped, true); assert.equal(state.F.eligible, 0);
    assert.equal(state.S.P2048, tok(args) - tok(args - 3000 + stubChars(input)) + tok(3000) - tok(stubChars(big)));
    assert.equal(state.S.P1024, tok(args) - tok(args - 4500 + 2 * stubChars(input)) + tok(3000) - tok(stubChars(big)) + tok(1500) - tok(stubChars(mid)));
    assert.deepEqual(state.inputSizes, { 'bash 1k-4k': { chars: 4500, n: 2 }, 'bash <1k': { chars: 900, n: 1 } });
    assert.equal(state.S.all, 0);
  });
  check('a call whose result begins the protected suffix is left alone in every variant', () => {
    const m = session();
    m.appendMessage(assistant([call('a', 'bash', { command: 'x' })])); m.appendMessage(result('a', 'bash', text(20000, 'e'), true));
    for (let i = 0; i < 6; i++) m.appendMessage(assistant([{ type: 'text', text: 't'.repeat(8000) }]));
    const { state } = final(m);
    assert.equal(state.copyMatchesShipped, true); assert.equal(state.F.eligible, 0); assert.equal(state.recentTokens, 5000 + 6 * 2000);
    assert.deepEqual(state.S, { E1: 0, E2: 0, R0: 0, R1: 0, I0: 0, I1: 0, all: 0, P2048: 0, P1024: 0 });
  });
  check('edit strings: 4,096+ each under E1; 1,024+ in a 4,096+ call under E2; a small call under neither', () => {
    const m = session();
    const big = m.appendMessage(assistant([call('a', 'edit', { path: 'x', edits: [{ oldText: 'p'.repeat(5000), newText: 'q'.repeat(6000) }, { oldText: 'short', newText: 'r'.repeat(2000) }] })]));
    m.appendMessage(result('a', 'edit', text(40)));
    const mid = m.appendMessage(assistant([call('b', 'edit', { path: 'x', edits: [{ oldText: 'p'.repeat(2000), newText: 'q'.repeat(2500) }] })]));
    m.appendMessage(result('b', 'edit', text(40)));
    m.appendMessage(assistant([call('c', 'edit', { path: 'x', oldText: 'p'.repeat(1500), newText: 'q'.repeat(1500) })])); m.appendMessage(result('c', 'edit', text(40)));
    recent(m);
    const { state } = final(m);
    const args = (id) => m.getEntries().find((e) => e.id === id).message.content[0].arguments;
    const saved = (id, replace) => tok(4 + json(args(id)).length) - tok(4 + json(args(id)).length - replace.reduce((n, chars) => n + chars - stubChars(id), 0));
    assert.equal(state.copyMatchesShipped, true); assert.equal(state.F.eligible, 0);
    assert.equal(state.S.E1, saved(big, [5000, 6000]));
    assert.equal(state.S.E2, saved(big, [5000, 6000, 2000]) + saved(mid, [2000, 2500]));
    assert.deepEqual(state.edits, { calls: 3, chars: 5000 + 6000 + 5 + 2000 + 4500 + 3000, e1Chars: 11000, e2Chars: 13000 + 4500, stringEncoded: 0, single: 1 });
    assert.equal(state.S.R1 + state.S.I1, 0);
  });
  check('error result: blocks its group in the baseline, frees its sibling under R0, is archived under R1', () => {
    const m = session();
    m.appendMessage(assistant([call('a', 'bash', { command: 'ok' }), call('b', 'bash', { command: 'fails' }), call('c', 'bash', { command: 'fails briefly' })]));
    const ok = m.appendMessage(result('a', 'bash', text(20000))), failed = m.appendMessage(result('b', 'bash', text(8000, 'e'), true));
    m.appendMessage(result('c', 'bash', text(300, 'e'), true));
    recent(m);
    const { state } = final(m);
    assert.equal(state.copyMatchesShipped, true); assert.equal(state.F.eligible, 0);
    assert.equal(state.S.R0, tok(20000) - tok(stubChars(ok)));
    assert.equal(state.S.R1, state.S.R0 + tok(8000) - tok(stubChars(failed)));
    assert.equal(state.S.E2 + state.S.I1, 0); assert.equal(state.S.all, state.S.R1);
    assert.equal(state.old['result: error, large'].chars, 8000); assert.equal(state.old['result: error, small'].chars, 300);
  });
  check('image result: blocks its group in the baseline, frees its sibling under I0, is archived under I1', () => {
    const m = session();
    m.appendMessage(assistant([call('a', 'read', { path: 'log' }), call('b', 'read', { path: 'shot.png' })]));
    const ok = m.appendMessage(result('a', 'read', text(20000)));
    const shot = m.appendMessage(result('b', 'read', [{ type: 'text', text: 'Read image file [image/png]' }, { type: 'image', data: 'A'.repeat(90000), mimeType: 'image/png' }]));
    m.appendMessage({ role: 'user', content: [{ type: 'text', text: 'see' }, { type: 'image', data: 'B'.repeat(50000), mimeType: 'image/png' }], timestamp: 3 });
    recent(m);
    const { state } = final(m);
    assert.equal(state.copyMatchesShipped, true); assert.equal(state.F.eligible, 0);
    assert.equal(state.S.I0, tok(20000) - tok(stubChars(ok)));
    assert.equal(state.S.I1, state.S.I0 + tok(27 + 4800) - tok(stubChars(shot)));
    assert.equal(state.S.R1 + state.S.E2, 0);
    assert.deepEqual(state.old['result: with image'], { chars: 27 + 4800, n: 1 }); assert.deepEqual(state.old['user message images'], { chars: 4800, n: 1 });
  });
  check('exclusions hold in every variant: labelled, edited by something else, recall results, aborted turns, signed calls', () => {
    const m = session();
    m.appendMessage(assistant([call('a', 'bash', { command: 'x' })])); const labelled = m.appendMessage(result('a', 'bash', text(20000, 'e'), true)); m.appendLabelChange(labelled, 'keep');
    m.appendMessage(assistant([call('b', 'bash', { command: 'x' })])); const edited = m.appendMessage(result('b', 'bash', text(20000, 'e'), true));
    m.appendContextEdit(edited, { content: [{ type: 'text', text: 'foreign' }] });
    m.appendMessage(assistant([call('c', 'context_recall', { action: 'list' })])); m.appendMessage(result('c', 'context_recall', text(20000)));
    m.appendMessage(assistant([call('d', 'edit', { path: 'x', edits: [{ oldText: 'p'.repeat(9000), newText: 'q' }] })], { stopReason: 'aborted' })); m.appendMessage(result('d', 'edit', text(20000, 'e'), true));
    m.appendMessage(assistant([{ ...call('e', 'edit', { path: 'x', edits: [{ oldText: 'p'.repeat(9000), newText: 'q' }] }), thoughtSignature: 'signed' }])); m.appendMessage(result('e', 'edit', text(40)));
    recent(m);
    const { state } = final(m);
    assert.equal(state.copyMatchesShipped, true); assert.equal(state.F.eligible, 0);
    assert.deepEqual(state.S, { E1: 0, E2: 0, R0: 0, R1: 0, I0: 0, I1: 0, all: 0, P2048: 0, P1024: 0 });
    assert.equal(state.old['result: edited by something else'].n, 1);
  });
  check('segments, an archive batch made by the shipped planner, and the population signs', () => {
    const m = session();
    m.appendMessage(assistant([call('a', 'read', { path: 'x' }), call('a2', 'read', { path: 'x2' })]));
    const first = m.appendMessage(result('a', 'read', text(200000))), second = m.appendMessage(result('a2', 'read', text(200000)));
    m.appendMessage(assistant([call('b', 'bash', { command: 'x' })])); m.appendMessage(result('b', 'bash', text(8000, 'e'), true));
    recent(m);
    const drafts = sdk.archive.planArchive(m.getBranch(), m.buildSessionProjection().entries, 100000, ctx.policy, { tokens: null, protectedTargets: new Set() }).entries;
    assert.deepEqual(drafts.map((d) => d.type), ['custom', 'context_edit', 'custom', 'context_edit']);
    for (const d of drafts) if (d.type === 'custom') m.appendCustomEntry(d.customType, d.data); else m.appendContextEdit(d.targetId, d.replacement);
    const kept = m.appendMessage(assistant([{ type: 'text', text: 'kept' }]));
    m.appendCompaction('summary', kept, 123456);
    m.appendMessage(assistant([call('c', 'read', { path: 'y' })])); const later = m.appendMessage(result('c', 'read', text(30000)));
    recent(m);
    const { report } = final(m);
    assert.deepEqual(report.batchCheck, { batches: 1, contained: 1, missingTargets: 0, targets: 2, refused: 0 });
    assert.equal(report.compactions, 1); assert.equal(report.states.length, 2);
    const [closed, open] = report.states;
    assert.deepEqual([closed.kind, closed.segment, closed.batchesInSegment, closed.tokensBefore, closed.window], ['compaction', 0, 1, 123456, 100000]);
    assert.deepEqual(closed.F, { archived: 2 * tok(200000) - tok(stubChars(first)) - tok(stubChars(second)), eligible: 0 });
    assert.equal(closed.S.R1, tok(8000) - tok(stubChars(m.getEntries().find((e) => e.type === 'message' && e.message.toolCallId === 'b').id)));
    assert.equal(closed.old['result: archive stub'].n, 2);
    assert.deepEqual([open.kind, open.segment, open.batchesInSegment], ['open', 1, 0]);
    assert.deepEqual(open.F, { archived: 0, eligible: tok(30000) - tok(stubChars(later)) }); assert.equal(open.S.all, 0);
    const rows = population([{ file: 'f', states: report.states, batchCheck: report.batchCheck }]);
    assert.deepEqual(rows.map((r) => [r.signA, r.signB, r.inP]), [[true, false, true], [false, false, false]]);
  });
  // A session file is split at line feeds only, as Pi splits it: U+2028, U+2029 and U+0085 stand unescaped inside JSON strings.
  const scratch = mkdtempSync(join(tmpdir(), 'archive-census-'));
  try {
    const odd = `a\u2028b\u2029c\u0085d ${'x'.repeat(300000)}`, sessionFile = join(scratch, 'session.jsonl');
    writeFileSync(sessionFile, `${JSON.stringify({ type: 'session', id: 's', version: 3 })}\n${JSON.stringify({ type: 'message', id: 'e1', parentId: null, message: { role: 'user', content: odd } })}\n\n${JSON.stringify({ type: 'message', id: 'e2', parentId: 'e1', message: { role: 'user', content: 'last, without a line feed' } })}`);
    assert.ok(readFileSync(sessionFile, 'utf8').includes('a\u2028b'), 'the fixture holds the separators unescaped');
    const read = await readSession(sessionFile);
    assert.deepEqual([read.header.id, read.entries.map((entry) => entry.id), read.entries[0].message.content === odd], ['s', ['e1', 'e2'], true]);
  } finally { rmSync(scratch, { recursive: true, force: true }); }
  cases.push('a session file is read by line feeds only: separators that JSON leaves unescaped, a long entry, no final line feed');
  console.log(`selftest: ${cases.length} cases passed (Pi SDK ${sdk.sdkVersion})\n- ${cases.join('\n- ')}`);
}

// ---------------------------------------------------------------------------------------------------------------
function population(files) {
  return files.flatMap((file) => (file.states ?? []).filter((state) => state.refusal === null).map((state) => {
    const signA = state.batchesInSegment > 0;
    const signB = state.kind === 'compaction' && state.window !== null && state.T >= HIGH_WATERMARK * state.window;
    return { ...state, file: file.file, signA, signB, inP: signA || signB };
  }));
}
const pct = (x) => `${(100 * x).toFixed(1)}%`;
const fmt = (n) => Math.round(n).toLocaleString('en-US');
const quantile = (values, q) => { const s = [...values].sort((a, b) => a - b); return s.length === 0 ? NaN : s[Math.min(s.length - 1, Math.floor(q * s.length))]; };
function report([dir]) {
  const files = readdirSync(dir).filter((name) => name.endsWith('.json')).map((name) => JSON.parse(readFileSync(join(dir, name), 'utf8')));
  const done = files.filter((file) => !file.skipped), all = population(done), P = all.filter((state) => state.inP);
  const refused = done.flatMap((file) => file.states.filter((state) => state.refusal !== null));
  const sum = (rows, f) => rows.reduce((n, row) => n + f(row), 0);
  const lines = [];
  const table = (head, rows) => { lines.push(`| ${head.join(' | ')} |`, `|${head.map((_, i) => i === 0 ? '---' : '---:').join('|')}|`, ...rows.map((row) => `| ${row.join(' | ')} |`), ''); };
  lines.push(`Files: ${files.length} (${files.length - done.length} skipped), ${fmt(sum(files, (f) => f.bytes) / 1e6)} MB. States: ${all.length + refused.length}, refused by the shipped planner: ${refused.length}.`,
    `Population P: ${P.length} states in ${new Set(P.map((s) => s.file)).size} files (sign a: ${P.filter((s) => s.signA).length}, sign b only: ${P.filter((s) => !s.signA).length}). Outside P: ${all.length - P.length}.`, '');
  const batch = done.reduce((acc, file) => Object.fromEntries(Object.keys(file.batchCheck).map((k) => [k, (acc[k] ?? 0) + file.batchCheck[k]])), {});
  lines.push(`Check 2 (copy with switches off selects what the shipped planner selects): ${all.filter((s) => s.copyMatchesShipped).length} of ${all.length} states.`,
    `Check 3 (batch targets among the exhaustive shipped plan before the batch): ${batch.contained} of ${batch.batches} batches; ${batch.missingTargets} of ${batch.targets} targets missing; ${batch.refused} batches at a refused state.`, '');
  for (const [title, rows] of [['P', P], ['P, sign (a) only', P.filter((s) => s.signA)], ['all states', all]]) {
    const F = sum(rows, (s) => s.F.archived + s.F.eligible);
    lines.push(`### ${title}: ${rows.length} states, baseline flow F = ${fmt(F)} estimated tokens (archived ${fmt(sum(rows, (s) => s.F.archived))}, still eligible ${fmt(sum(rows, (s) => s.F.eligible))}), context T = ${fmt(sum(rows, (s) => s.T))}`, '');
    table(['Variant', 'Sum of S', 'G = S / F', `Reach (S >= ${MIN_BATCH_TOKENS})`, 'States with S > 0', 'S / T median', 'S / T p90', 'S / T max', 'Passes'], Object.keys(VARIANTS).filter((v) => v !== 'base').map((v) => {
      const S = sum(rows, (s) => s.S[v]), G = S / F, reach = rows.filter((s) => s.S[v] >= MIN_BATCH_TOKENS).length / rows.length, share = rows.map((s) => s.S[v] / s.T);
      return [v, fmt(S), pct(G), pct(reach), String(rows.filter((s) => s.S[v] > 0).length), pct(quantile(share, 0.5)), pct(quantile(share, 0.9)), pct(Math.max(...share)),
        v === 'all' ? '' : EXPLORATORY.includes(v) ? 'exploratory' : G >= GAIN_BAR && reach >= REACH_BAR ? 'yes' : 'no'];
    }));
  }
  const G = (v) => sum(P, (s) => s.S[v]) / sum(P, (s) => s.F.archived + s.F.eligible), reach = (v) => P.filter((s) => s.S[v] >= MIN_BATCH_TOKENS).length / P.length;
  const passes = (v) => G(v) >= GAIN_BAR && reach(v) >= REACH_BAR;
  lines.push('### Decision by the protocol rule', '');
  for (const [name, baseV, fullV] of [['E, edit strings', 'E1', 'E2'], ['R, error results', 'R0', 'R1'], ['I, images', 'I0', 'I1']]) {
    const verdict = passes(fullV) && !(passes(baseV) && G(fullV) - G(baseV) < INCREMENT_BAR) ? `apply ${fullV}` : passes(baseV) && (!passes(fullV) || G(fullV) - G(baseV) < INCREMENT_BAR) ? `apply ${baseV}` : 'do not apply';
    lines.push(`- ${name}: ${verdict} (${baseV}: G ${pct(G(baseV))}, reach ${pct(reach(baseV))}; ${fullV}: G ${pct(G(fullV))}, reach ${pct(reach(fullV))})`);
  }
  lines.push('', '### Old region of the states in P, by category (estimate tokens = characters / 4)', '');
  const merge = (pick) => { const bag = {}; for (const s of P) for (const [k, v] of Object.entries(pick(s))) { const slot = bag[k] ??= { chars: 0, n: 0 }; slot.chars += v.chars; slot.n += v.n; } return bag; };
  const old = merge((s) => s.old), oldTokens = sum(P, (s) => s.oldTokens), T = sum(P, (s) => s.T);
  lines.push(`Context ${fmt(T)}; old region ${fmt(oldTokens)} (${pct(oldTokens / T)} of context by the character estimate); protected suffix ${fmt(sum(P, (s) => s.recentTokens))}.`, '');
  table(['Category', 'Tokens', 'Share of old region', 'Items'], Object.entries(old).sort((a, b) => b[1].chars - a[1].chars).map(([k, v]) => [k, fmt(v.chars / 4), pct(v.chars / 4 / oldTokens), fmt(v.n)]));
  const calls = {}; for (const s of P) for (const [tool, v] of Object.entries(s.calls)) { const slot = calls[tool] ??= { n: 0, chars: 0, largeStringChars: 0 }; slot.n += v.n; slot.chars += v.chars; slot.largeStringChars += v.largeStringChars; }
  lines.push('### Tool call arguments in the old region of P, by tool (top 15 by tokens)', '');
  table(['Tool', 'Calls', 'Tokens', 'Share of old region', `In strings of ${MIN_BATCH_TOKENS}+ characters`], Object.entries(calls).sort((a, b) => b[1].chars - a[1].chars).slice(0, 15)
    .map(([tool, v]) => [tool, fmt(v.n), fmt(v.chars / 4), pct(v.chars / 4 / oldTokens), fmt(v.largeStringChars / 4)]));
  const edits = P.reduce((acc, s) => Object.fromEntries(Object.keys(s.edits).map((k) => [k, (acc[k] ?? 0) + s.edits[k]])), {});
  lines.push(`Unedited \`edit\` calls in the old region of P: ${fmt(edits.calls)}, ${fmt(edits.chars / 4)} tokens of oldText/newText; in strings of 4,096+ characters ${fmt(edits.e1Chars / 4)}; in strings of 1,024+ within calls of 4,096+ ${fmt(edits.e2Chars / 4)}; string-encoded \`edits\`: ${edits.stringEncoded}; single-edit form: ${edits.single}.`, '');
  const results = {}; for (const s of P) for (const [tool, bag] of Object.entries(s.results)) for (const [k, v] of Object.entries(bag)) { const slot = (results[tool] ??= {})[k] ??= { chars: 0, n: 0 }; slot.chars += v.chars; slot.n += v.n; }
  const cats = ['result: success, large', 'result: success, small', 'result: error, large', 'result: error, small', 'result: with image', 'result: archive stub'];
  lines.push('### Tool results in the old region of P, by tool (top 15 by tokens; tokens, items in brackets)', '');
  table(['Tool', ...cats.map((c) => c.replace('result: ', ''))], Object.entries(results).map(([tool, bag]) => [tool, bag, Object.values(bag).reduce((n, v) => n + v.chars, 0)]).sort((a, b) => b[2] - a[2]).slice(0, 15)
    .map(([tool, bag]) => [tool, ...cats.map((c) => bag[c] ? `${fmt(bag[c].chars / 4)} (${bag[c].n})` : '')]));
  const sizes = merge((s) => s.resultSizes);
  lines.push('### Unedited text-only results in the old region of P, by serialized size', '');
  table(['Kind and size', 'Results', 'Tokens'], Object.entries(sizes).sort().map(([k, v]) => [k, fmt(v.n), fmt(v.chars / 4)]));
  lines.push('### Unedited `bash.command` and `write.content` strings in the old region of P, by length', '');
  table(['Tool and size', 'Strings', 'Tokens'], Object.entries(merge((s) => s.inputSizes ?? {})).sort().map(([k, v]) => [k, fmt(v.n), fmt(v.chars / 4)]));
  const models = {}; for (const s of P) { const slot = models[`${s.model} (window ${s.window ?? 'unknown'})`] ??= { n: 0, T: 0 }; slot.n++; slot.T += s.T; }
  lines.push('### States in P by model of the last assistant message', '');
  table(['Model', 'States', 'Mean T'], Object.entries(models).sort((a, b) => b[1].n - a[1].n).map(([k, v]) => [k, String(v.n), fmt(v.T / v.n)]));
  if (refused.length > 0) lines.push('### Refusals', '', ...[...new Set(refused.map((s) => s.refusal))].map((r) => `- ${r}`), '');
  console.log(lines.join('\n'));
}

const [mode, ...rest] = process.argv.slice(2);
if (mode === 'selftest') await selftest(rest);
else if (mode === 'run') await run(rest);
else if (mode === 'report') report(rest);
else throw Error('Usage: census.mjs selftest ARCHIVE_TS | run ARCHIVE_TS SESSION.jsonl OUT.json [CATALOGUE.json ...] | report OUT_DIR');
