// What leaving stale thinking blocks out of requests does to the prompt cache, estimated on a recorded session.
// Built on replay3.mjs (same replay, same model of which blocks the API holds stale), with what the live test of
// 5 December 2026 showed: the API's check of a thinking block does not depend on the thinking blocks before it
// (no cascade), a block the API drops is not part of the cached prompt, and a cache hit needs the end of an
// earlier request within about 20 content blocks before the end of this one, with an identical prompt before it
// (the client marks the system prompt, the tools and the last message of the conversation).
// An "extra rewrite" is a request in which the function strips a block that the API still held valid and that
// was sent in the previous request: the prompt then changes at that block. Estimated cost of one event:
//   reachable: the tokens after that block (when it lies within 20 blocks of the end and the previous request
//              was not itself rebuilt in full), else the whole conversation;
//   best case: the tokens after that block, always.
// Each less what the recorded request wrote to the cache anyway. Prints numbers only.
// usage: node replay4-cache.mjs <pi dir> <session.jsonl> <path to stale-thinking.ts>
import { readFileSync } from "node:fs";
// MODEL=cascade: a kept block also counts as dropped when a thinking block shown before it at its creation is gone
// (the assumption of replay2.mjs and replay3.mjs); default: no such dependence (what the live test showed).
const CASCADE = process.env.MODEL === "cascade";
import { pathToFileURL } from "node:url";
const [dir, file, modulePath] = process.argv.slice(2);
const { SessionManager } = await import(pathToFileURL(`${dir}/lib/node_modules/pi-monorepo/dist/bundle/index.js`).href);
const { stripStaleThinking } = await import(pathToFileURL(modulePath).href);
const fileEntries = readFileSync(file, "utf8").split("\n").filter((l) => l.trim()).map((l) => JSON.parse(l));
const sm = SessionManager.inMemory("/tmp", undefined, fileEntries);
const branch = sm.getBranch();
const index = new Map(branch.map((e, i) => [e.id, i]));
const isAssistant = (e) => e.type === "message" && e.message.role === "assistant";
// what pi sends as a thinking block: a redacted item or one with a signature
const thinkingCount = (content) => (Array.isArray(content) ? content.filter((c) => c && c.type === "thinking" && (c.redacted === true || (typeof c.thinkingSignature === "string" && c.thinkingSignature.trim().length > 0))).length : 0);
const listLength = (m) => (m.diagnostics ?? []).reduce((n, d) => n + (d.type === "anthropic_input_transformations" && Array.isArray(d.details?.transformations) ? d.details.transformations.length : 0), 0);
const hasList = (m) => (m.diagnostics ?? []).some((d) => d.type === "anthropic_input_transformations");
const sameModel = (a, b) => a.provider === b.provider && a.api === b.api && a.model === b.model;
const quant = (xs, q) => { if (xs.length === 0) return NaN; const s = [...xs].sort((a, b) => a - b); return s[Math.min(s.length - 1, Math.floor(q * s.length))]; };
const sum = (xs) => xs.reduce((a, b) => a + b, 0);
const pct = (a, b) => `${(100 * a / b).toFixed(1)}%`;
// the recorded timestamps identify the answers: how many are shared?
const stamps = new Map(); for (const e of branch) if (isAssistant(e)) stamps.set(e.message.timestamp, (stamps.get(e.message.timestamp) ?? 0) + 1);
console.log(`assistant entries ${[...stamps.values()].reduce((a, b) => a + b, 0)}; timestamps shared by more than one: ${[...stamps.values()].filter((n) => n > 1).length}`);

// the counterfactual branch: the same entries, but an answer's report is the one this replay predicts
const counterfactual = branch.slice();
const withReport = (entry, n) => ({ ...entry, message: { ...entry.message, diagnostics: [
  ...(entry.message.diagnostics ?? []).filter((d) => d.type !== "anthropic_input_transformations"),
  ...(n > 0 ? [{ type: "anthropic_input_transformations", timestamp: 0, details: { transformations: Array.from({ length: n }, () => ({ type: "thinking_dropped", path: "x", reason: "prefix_binding_mismatch" })) } }] : []),
] } });
const stale = new Set(); const valid = []; const unknown = new Set(); let previousGap = 0;
const recordedLists = [], recordedUploaded = [];
let mark = -1; const divergence = {}; let firstDivergence = null; let otherObjectsReplaced = 0, sameArrayExpected = 0;
let prevShown = new Set(); let prevFull = false; const lengths = new WeakMap();
const lengthOf = (m, own) => { if (!own) return JSON.stringify(m).length; let n = lengths.get(m); if (n === undefined) { n = JSON.stringify(m).length; lengths.set(m, n); } return n; };
const cache = { events: 0, full: 0, reachable: 0, best: 0, recordedWrite: 0, recordedRead: 0, recordedFresh: 0, total: 0, byCause: {}, blocksBack: [], tailShare: [], strippedValidBlocks: 0, afterRecordedRebuild: 0 };
const prefix = new Map(); const lists = [], shown = [], uploaded = [], removed = [], times = []; let strippedValid = 0, touchedOriginals = 0, replayed = 0;
for (let k = 0; k < branch.length; k++) {
  const entry = branch[k];
  if (entry.type === "context_edit") { const t = index.get(entry.targetId); if (t !== undefined) while (valid.length > 0 && valid[valid.length - 1] > t) stale.add(valid.pop()); }
  else if (entry.type === "compaction") { for (const i of valid) stale.add(i); valid.length = 0; }
  if (!isAssistant(entry)) continue;
  const answer = entry.message; const blocks = thinkingCount(answer.content);
  if (answer.api !== "anthropic-messages" || !hasList(answer)) { counterfactual[k] = isAssistant(entry) && answer.api === "anthropic-messages" ? withReport(entry, 0) : entry; if (blocks > 0) valid.push(k); continue; }
  if (entry.parentId === null) sm.resetLeaf(); else sm.branch(entry.parentId);
  const projected = sm.buildSessionProjection().entries;
  const originals = []; const owners = []; const sourceOwn = []; let boundary = -1, lastAnswer = -1; let systemChars = 0;
  for (const p of projected) for (const m of p.messages) { originals.push(m); sourceOwn.push(p.sourceEntry.type === 'message' && p.sourceEntry.message === m); if (m.role === "system") { if (originals.length === 1) systemChars = JSON.stringify(m).length; continue; } const i = index.get(p.sourceEntry.id); if (m.role !== "assistant" && m.role !== "toolResult") boundary = Math.max(boundary, i); if (m.role === "assistant" && isAssistant(p.sourceEntry)) { lastAnswer = Math.max(lastAnswer, i); owners.push({ i, at: originals.length - 1, n: thinkingCount(m.content), same: sameModel(p.sourceEntry.message, answer), api: p.sourceEntry.message.api }); } }
  const before = originals.map((m) => (Array.isArray(m.content) ? m.content.length : -1));
  const prefixOfBranch = counterfactual.slice(0, k);
  const t0 = performance.now();
  const copies = stripStaleThinking(prefixOfBranch, originals);
  times.push(performance.now() - t0);
  if (!Array.isArray(copies) || copies.length !== originals.length) throw new Error("the function did not return a list of the same length");
  let count = 0, replacedOthers = 0;
  for (let i = 0; i < originals.length; i++) if (copies[i] !== originals[i]) { if (originals[i].role !== "assistant") replacedOthers++; count += thinkingCount(originals[i].content) - thinkingCount(copies[i].content); }
  otherObjectsReplaced += replacedOthers; if (count === 0 && copies !== originals) sameArrayExpected++;
  for (let i = 0; i < originals.length; i++) if ((Array.isArray(originals[i].content) ? originals[i].content.length : -1) !== before[i]) touchedOriginals++;
  // the model of the API (as in replay2)
  const usage = answer.usage ?? {}; const T = (usage.input ?? 0) + (usage.cacheRead ?? 0) + (usage.cacheWrite ?? 0); const W = usage.cacheWrite ?? 0;
  cache.total += T; cache.recordedWrite += W; cache.recordedRead += usage.cacheRead ?? 0; cache.recordedFresh += usage.input ?? 0;
  const reported = listLength(answer); replayed++; recordedLists.push(reported); recordedUploaded.push(sum(owners.filter((o) => o.same).map((o) => o.n)));
  for (const i of [...unknown]) if (stale.has(i)) unknown.delete(i);
  const ruled = sum(owners.filter((o) => o.same && stale.has(o.i)).map((o) => o.n));
  const gap = reported - ruled;
  if (gap > previousGap && gap > sum(owners.filter((o) => o.same && unknown.has(o.i)).map((o) => o.n))) for (const o of owners) if (o.same && o.n > 0 && !stale.has(o.i)) unknown.add(o.i);
  previousGap = gap;
  const staleNow = (i) => stale.has(i) || unknown.has(i);
  let hash = 0, list = 0, seen = 0, sent = 0, gone = 0;
  const shownNow = new Set(); let firstExtra = null; let strippedValidHere = 0;
  for (const o of owners) {
    if (o.n === 0 || !o.same) continue;
    const left = thinkingCount(copies[o.at].content);
    { const past = o.i < boundary && o.i !== lastAnswer; const expected = past && (stale.has(o.i) || o.i <= mark); const got = left === 0;
      if (expected !== got) { const content = originals[o.at].content; const besides = content.some((c) => c && (c.type === 'toolCall' || (c.type === 'text' && typeof c.text === 'string' && c.text.trim().length > 0))); const signed = content.some((c) => c && c.type === 'thinking' && (c.redacted === true || (typeof c.thinkingSignature === 'string' && c.thinkingSignature.trim().length > 0))); const kinds = [...new Set(content.map((c) => c && c.type))].sort().join('+'); const key = `${got ? 'stripped' : 'kept'} against the simulation: past=${past} ruleStale=${stale.has(o.i)} upToReport=${o.i <= mark} keepsToolCallOrText=${besides} signedThinking=${signed} items=${kinds} edited=${originals[o.at] !== branch[o.i].message}`; divergence[key] = (divergence[key] ?? 0) + 1; if (firstDivergence === null) firstDivergence = { answer: replayed, k, boundary, lastAnswer, mark, owner: o.i }; } }
    if (left === 0) { gone += o.n; if (!staleNow(o.i)) { strippedValid += o.n; if (prevShown.has(o.i)) { strippedValidHere += o.n; if (firstExtra === null) firstExtra = o; } } continue; }
    sent += left;
    const atCreation = prefix.get(o.i);
    const ok = !staleNow(o.i) && (!CASCADE || atCreation === undefined || atCreation === hash);
    if (ok) { seen += left; shownNow.add(o.i); } else list += left;
    hash = (hash * 31 + o.i * 2654435761 + o.n) % 9007199254740881;
  }
  prefix.set(k, hash); counterfactual[k] = withReport(entry, list); if (list > 0) mark = k;
  { let full = false;
    if (firstExtra !== null) {
      let before = 0, total = 0, blocksAfter = 0;
      for (let i = 0; i < originals.length; i++) { const m = originals[i]; const own = false; const n = lengthOf(m, sourceOwn[i]); total += n; if (i < firstExtra.at) before += n; else if (i > firstExtra.at) blocksAfter += Array.isArray(m.content) ? Math.max(1, m.content.length) : 1; }
      const tail = T * (1 - before / total);
      const reach = blocksAfter <= 20 && !prevFull;
      const best = Math.max(0, tail - W); const reachable = Math.max(0, (reach ? tail : T * (1 - systemChars / total)) - W);
      cache.events++; cache.best += best; cache.reachable += reachable; if (!reach) { cache.full++; full = true; }
      cache.blocksBack.push(blocksAfter); cache.tailShare.push(before / total); cache.strippedValidBlocks += strippedValidHere;
      const cause = stale.has(firstExtra.i) ? 'stale by rule (not expected)' : firstExtra.i <= mark ? 'clause 3 (up to the latest report)' : 'other';
      cache.byCause[cause] = (cache.byCause[cause] ?? 0) + 1;
      if (W > 0.5 * T) cache.afterRecordedRebuild++;
    }
    prevFull = full || W > 0.5 * T; prevShown = shownNow; }
  lists.push(list); shown.push(seen); uploaded.push(sent); removed.push(count);
  if (blocks > 0) valid.push(k);
}
console.log(`answers replayed ${replayed}; content arrays of the session's own messages changed by the function: ${touchedOriginals}; messages other than answers replaced: ${otherObjectsReplaced}; calls that stripped nothing and still returned another array: ${sameArrayExpected}`);
const zero = lists.filter((x) => x === 0).length;
console.log(`THE FUNCTION AS BUILT: entries ${sum(lists)}; answers without an entry ${zero} (${pct(zero, replayed)}); per answer median ${quant(lists, 0.5)}, 90% ${quant(lists, 0.9)}, 99% ${quant(lists, 0.99)}, max ${Math.max(...lists)}; uploaded per request median ${quant(uploaded, 0.5)}, 90% ${quant(uploaded, 0.9)}; shown to the model mean ${(sum(shown) / replayed).toFixed(1)}, median ${quant(shown, 0.5)}; valid blocks stripped, counted per request ${strippedValid}; blocks removed per request median ${quant(removed, 0.5)}, max ${Math.max(...removed)}`);
console.log(`time of one call: median ${quant(times, 0.5).toFixed(3)} ms, 90% ${quant(times, 0.9).toFixed(3)} ms, max ${Math.max(...times).toFixed(3)} ms (branch up to ${branch.length} entries, up to ${Math.max(...removed)} blocks removed)`);

console.log('where the function decided otherwise than the simulated rule (answers with thinking, counted per request):', JSON.stringify(divergence));
if (firstDivergence) { const f = firstDivergence; const between = branch.slice(f.owner, f.k).reduce((a, e) => { const t = e.type === 'message' ? e.message.role : e.type; a[t] = (a[t] ?? 0) + 1; return a; }, {}); console.log('first divergence:', JSON.stringify(f), 'entries from that answer to the request, by kind:', JSON.stringify(between)); }

console.log(`AS RECORDED, the same answers: entries ${sum(recordedLists)}; per answer median ${quant(recordedLists, 0.5)}, 90% ${quant(recordedLists, 0.9)}, 99% ${quant(recordedLists, 0.99)}, max ${Math.max(...recordedLists)}; answers without an entry ${recordedLists.filter((x) => x === 0).length}; uploaded per request median ${quant(recordedUploaded, 0.5)}, 90% ${quant(recordedUploaded, 0.9)}`);

{ const c = cache; const q = (xs, p) => quant(xs, p);
  const cost = (read, write, fresh) => 0.1 * read + 1.25 * write + fresh;
  const base = cost(c.recordedRead, c.recordedWrite, c.recordedFresh);
  console.log(`RECORDED, the ${replayed} requests: input ${c.total}; read from the cache ${pct(c.recordedRead, c.total)}, written to it ${pct(c.recordedWrite, c.total)} (${c.recordedWrite} tokens)`);
  console.log(`EXTRA REWRITES with the change: ${c.events} requests (${pct(c.events, replayed)}) strip ${c.strippedValidBlocks} blocks the API still held valid; first such block of a request by cause: ${JSON.stringify(c.byCause)}; of these requests ${c.afterRecordedRebuild} were rebuilds in the record anyway`);
  if (c.events) console.log(`  where the first such block stands: content blocks after it median ${q(c.blocksBack, 0.5)}, 90% ${q(c.blocksBack, 0.9)}, max ${Math.max(...c.blocksBack)}; share of the context before it median ${q(c.tailShare, 0.5).toFixed(3)}, 10% ${q(c.tailShare, 0.1).toFixed(3)}`);
  for (const [name, extra, note] of [["reachable", c.reachable, `${c.full} of the events rebuild the whole conversation`], ["best case", c.best, "every event rewrites only what follows the block"]]) {
    const after = cost(c.recordedRead - extra, c.recordedWrite + extra, c.recordedFresh);
    console.log(`  ${name}: ${Math.round(extra)} more tokens written (${pct(extra, c.recordedWrite)} of what the record wrote; written share ${pct(c.recordedWrite, c.total)} -> ${pct(c.recordedWrite + extra, c.total)}); input cost at read 0.1, write 1.25, fresh 1: ${pct(after - base, base)} more; ${note}`);
  }
}
