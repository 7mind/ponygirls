// Replay of a recorded session, first form. Prints numbers and identifier-like names of entry types only.
// 1. Does the staleness rule (a context edit after the block replaced an earlier message, or a compaction came
//    after it) give, at every request, the number of thinking blocks the API reported as dropped?
// 2. What would the reports have been had stale thinking blocks of finished turns been left out of the
//    requests, under three definitions of "the turn in progress" (after the last user message; after the last
//    message that is neither an answer nor a tool result; the same with the last answer always kept), a block
//    being bound to the conversation as it was sent?
// 3. Where the rule and the reports differ: the runs of answers with an equal difference, and what stood
//    between the previous answer and the first answer of each run.
// usage: node replay.mjs <pi dir (with lib/node_modules/pi-monorepo)> <session.jsonl>
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
const [dir, file] = process.argv.slice(2);
const { SessionManager } = await import(pathToFileURL(`${dir}/lib/node_modules/pi-monorepo/dist/bundle/index.js`).href);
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

// rule: a thinking block is stale once a context edit, made after its message was written, replaced a message
// before it in the context, or a compaction happened after it
const stale = new Set(); const valid = []; let editsOutsideContext = 0; let firstKeptIndex = 0;
const variants = {};
for (const boundary of ["user", "any", "any+last"]) for (const binding of ["sent"]) variants[`${boundary}/${binding}`] = { boundary, binding, list: new Map(), prefix: new Map(), lists: [], shown: [], uploaded: [], strippedValid: 0 };
const mismatch = { byProvider: {}, runs: [], current: null, startCauses: {}, perProvider: {} };
let between = {}; let previousAnswer = null;
const today = { diffs: [], exact: 0, within2: 0, compared: 0, reported: [], shown: [], uploaded: [] };
const turnLengths = { user: [], any: [] }; const sinceBoundary = { user: 0, any: 0 };
let processed = 0;
for (let k = 0; k < branch.length; k++) {
  const entry = branch[k];
  if (entry.type === "context_edit") {
    const t = index.get(entry.targetId);
    if (t === undefined || t < firstKeptIndex) editsOutsideContext++;
    else while (valid.length > 0 && valid[valid.length - 1] > t) stale.add(valid.pop());
  } else if (entry.type === "compaction") {
    for (const i of valid) stale.add(i); valid.length = 0;
    firstKeptIndex = index.get(entry.firstKeptEntryId) ?? k;
  }
  if (entry.type === "message" && entry.message.role === "user") { turnLengths.user.push(sinceBoundary.user); sinceBoundary.user = 0; }
  if (!(entry.type === "message" && (entry.message.role === "assistant" || entry.message.role === "toolResult")) && (entry.type === "message" || entry.type === "custom_message" || entry.type === "branch_summary")) { turnLengths.any.push(sinceBoundary.any); sinceBoundary.any = 0; }
  if (!isAssistant(entry)) { between[entry.type === 'message' ? entry.message.role : entry.type === 'custom' ? `custom:${String(entry.customType).slice(0, 30)}` : entry.type] = 1; continue; }
  sinceBoundary.user++; sinceBoundary.any++;
  const answer = entry.message;
  if (answer.api !== "anthropic-messages") { if (thinkingCount(answer.content) > 0) valid.push(k); continue; }
  // the context of the request that produced this answer
  if (entry.parentId === null) sm.resetLeaf(); else sm.branch(entry.parentId);
  const projected = sm.buildSessionProjection().entries;
  let lastUser = -1, lastAny = -1, lastAssistant = -1;
  const owners = [];
  for (const p of projected) {
    const source = p.sourceEntry; const i = index.get(source.id);
    for (const m of p.messages) {
      if (m.role === "user") lastUser = Math.max(lastUser, i);
      if (m.role !== "assistant" && m.role !== "toolResult") lastAny = Math.max(lastAny, i);
    }
    if (isAssistant(source)) {
      lastAssistant = Math.max(lastAssistant, i);
      const n = thinkingCount(p.messages[0]?.content);
      if (n > 0 && sameModel(source.message, answer)) owners.push({ i, n, stale: stale.has(i) });
    }
  }
  const reported = listLength(answer);
  // today: everything is sent
  if (hasList(answer)) {
    const predicted = sum(owners.filter((o) => o.stale).map((o) => o.n));
    today.compared++; today.diffs.push(predicted - reported);
    { const p = String(answer.provider); const row = (mismatch.perProvider[p] ??= { answers: 0, exact: 0 }); row.answers++; if (predicted === reported) row.exact++;
      const diff = predicted - reported;
      if (diff !== 0) {
        if (mismatch.current && mismatch.current.diff === diff) mismatch.current.length++;
        else {
          const causes = Object.keys(between).filter((x) => x !== 'toolResult');
          if (previousAnswer && !hasList(previousAnswer)) causes.push('previous answer had no report');
          if ((answer.diagnostics ?? []).some((d) => d.type === 'anthropic_thread_fallback')) causes.push('thread fallback on this answer');
          if (previousAnswer && !sameModel(previousAnswer, answer)) causes.push('provider or model changed');
          if (mismatch.current && mismatch.current.diff !== diff) causes.push(`follows a run with another difference`);
          mismatch.current = { diff, length: 1, provider: p, causes };
          mismatch.runs.push(mismatch.current);
        }
      } else mismatch.current = null;
    }
    if (predicted === reported) today.exact++; if (Math.abs(predicted - reported) <= 2) today.within2++;
    today.reported.push(reported); today.uploaded.push(sum(owners.map((o) => o.n))); today.shown.push(sum(owners.filter((o) => !o.stale).map((o) => o.n)));
    // the simulated variants, for the same requests
    for (const v of Object.values(variants)) {
      const boundaryIndex = v.boundary === "user" ? lastUser : lastAny;
      const lastOwner = v.boundary === "any+last" ? lastAssistant : -1;
      let hash = 0, list = 0, shown = 0, uploaded = 0;
      for (const o of owners) {
        const strip = o.i < boundaryIndex && o.i !== lastOwner && (o.stale || (v.list.get(o.i) ?? 0) > 0);
        if (strip) { if (!o.stale) v.strippedValid += o.n; continue; }
        uploaded += o.n;
        const prefixAtCreation = v.prefix.get(o.i);
        const ok = !o.stale && (prefixAtCreation === undefined || prefixAtCreation === hash);
        if (ok) shown += o.n; else list += o.n;
        if (v.binding === "sent" || ok) hash = (hash * 31 + o.i * 2654435761 + o.n) % 9007199254740881;
      }
      v.list.set(k, list); v.prefix.set(k, hash);
      v.lists.push(list); v.shown.push(shown); v.uploaded.push(uploaded);
    }
  } else for (const v of Object.values(variants)) { v.list.set(k, 0); }
  if (thinkingCount(answer.content) > 0) valid.push(k);
  processed++; previousAnswer = answer; between = {};
}
console.log(`branch entries ${branch.length}; answers replayed ${processed}; answers with a report ${today.compared}; context edits whose target was outside the context: ${editsOutsideContext}`);
console.log(`RULE AGAINST THE REPORTS (nothing stripped, as recorded): predicted == reported at ${today.exact} of ${today.compared} answers (${(100 * today.exact / today.compared).toFixed(1)}%); within 2: ${today.within2}; difference predicted - reported: min ${Math.min(...today.diffs)}, 5% ${quant(today.diffs, 0.05)}, median ${quant(today.diffs, 0.5)}, 95% ${quant(today.diffs, 0.95)}, max ${Math.max(...today.diffs)}`);
console.log(`AS RECORDED: reported entries total ${sum(today.reported)}, per answer median ${quant(today.reported, 0.5)}, 90% ${quant(today.reported, 0.9)}, max ${Math.max(...today.reported)}; thinking blocks uploaded per request median ${quant(today.uploaded, 0.5)}; shown to the model (uploaded and not stale by the rule) median ${quant(today.shown, 0.5)}, mean ${(sum(today.shown) / today.shown.length).toFixed(1)}`);
for (const [name, v] of Object.entries(variants)) {
  const zero = v.lists.filter((x) => x === 0).length;
  console.log(`IF STRIPPED [${name}], turn in progress = after the last ${v.boundary === "user" ? "user message" : "message that is neither an answer nor a tool result"}${v.boundary === 'any+last' ? ' and the last answer always kept' : ''}, block bound to the conversation as ${v.binding}: entries total ${sum(v.lists)} (${(100 * sum(v.lists) / sum(today.reported)).toFixed(1)}% of recorded); answers without any entry ${zero} of ${v.lists.length} (${(100 * zero / v.lists.length).toFixed(1)}%); per answer median ${quant(v.lists, 0.5)}, 90% ${quant(v.lists, 0.9)}, 99% ${quant(v.lists, 0.99)}, max ${Math.max(...v.lists)}; uploaded per request median ${quant(v.uploaded, 0.5)}, 90% ${quant(v.uploaded, 0.9)}; shown to the model mean ${(sum(v.shown) / v.shown.length).toFixed(1)}; valid blocks stripped (block-requests) ${v.strippedValid}`);
}
for (const b of ["user", "any"]) console.log(`answers per turn, a turn ending at ${b === "user" ? "a user message" : "any message that is neither an answer nor a tool result"}: turns ${turnLengths[b].length}, median ${quant(turnLengths[b], 0.5)}, 90% ${quant(turnLengths[b], 0.9)}, 99% ${quant(turnLengths[b], 0.99)}, max ${Math.max(...turnLengths[b])}`);

console.log('rule against the reports, by provider of the answer:', JSON.stringify(mismatch.perProvider));
const runs = mismatch.runs;
console.log(`answers where the rule and the report differ form ${runs.length} runs of equal difference; run length median ${quant(runs.map((r) => r.length), 0.5)}, max ${Math.max(...runs.map((r) => r.length))}; by provider: ${JSON.stringify(runs.reduce((a, r) => (a[r.provider] = (a[r.provider] ?? 0) + 1, a), {}))}`);
const causeCount = {}; for (const r of runs) for (const c of (r.causes.length ? r.causes : ['nothing but tool results in between'])) causeCount[c] = (causeCount[c] ?? 0) + 1;
console.log('what stood between the previous answer and the first answer of such a run (a run can have several):', JSON.stringify(Object.fromEntries(Object.entries(causeCount).sort((a, b) => b[1] - a[1]).slice(0, 14))));
const big = runs.filter((r) => r.length >= 10).sort((a, b) => b.length - a.length).slice(0, 12).map((r) => `${r.length} answers, difference ${r.diff}, ${r.provider}, [${r.causes.join('; ')}]`);
console.log('the longest runs:'); for (const b of big) console.log('  ' + b);
