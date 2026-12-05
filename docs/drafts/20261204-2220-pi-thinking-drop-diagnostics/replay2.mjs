// Replay of a recorded session, second form. Prints numbers only.
// 1. Three forms of the staleness rule against the number of thinking blocks the API reported as dropped at
//    every request (nothing was stripped when the session was recorded).
// 2. A model of what the API holds stale: the best rule, plus, wherever the report exceeds the rule by more than
//    before, every block the rule still held valid at that moment ("event of unknown cause").
// 3. Against that model: what the reports would have been with stale blocks of finished turns stripped, for the
//    rule alone and for the rule plus "everything written before the latest non-empty report is stale".
// usage: node replay2.mjs <pi dir (with lib/node_modules/pi-monorepo)> <session.jsonl>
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
const pct = (a, b) => `${(100 * a / b).toFixed(1)}%`;

const rules = {
  "edit before the block": { stale: new Set(), valid: [], own: false, system: false },
  "edit before or at the block's own answer": { stale: new Set(), valid: [], own: true, system: false },
  "the same, and a system message after the block": { stale: new Set(), valid: [], own: true, system: true },
};
const score = Object.fromEntries(Object.keys(rules).map((n) => [n, { exact: 0, over: 0, under: 0, gap: 0, byProvider: {} }]));
const BEST = "edit before the block";
const unknown = new Set(); let previousGap = 0; let unknownEvents = 0; const truth = { exact: 0, compared: 0 };
const variants = {
  "rule, and a block whose own answer carries a report": { watermark: false },
  "rule, and every block written up to the latest non-empty report": { watermark: true },
};
for (const v of Object.values(variants)) Object.assign(v, { list: new Map(), prefix: new Map(), lists: [], shown: [], uploaded: [], strippedValid: 0, mark: -1, missFromEarlier: 0 });
const recorded = { reported: [], shown: [], uploaded: [] };
let replayed = 0; const roles = {};
for (let k = 0; k < branch.length; k++) {
  const entry = branch[k];
  for (const r of Object.values(rules)) {
    if (entry.type === "context_edit") {
      const t = index.get(entry.targetId);
      if (t !== undefined) while (r.valid.length > 0 && (r.own ? r.valid[r.valid.length - 1] >= t : r.valid[r.valid.length - 1] > t)) r.stale.add(r.valid.pop());
    } else if (entry.type === "compaction" || (r.system && entry.type === "message" && entry.message.role === "system")) {
      for (const i of r.valid) r.stale.add(i); r.valid.length = 0;
    }
  }
  if (!isAssistant(entry)) continue;
  const answer = entry.message; const blocks = thinkingCount(answer.content);
  const push = () => { if (blocks > 0) for (const r of Object.values(rules)) r.valid.push(k); };
  if (answer.api !== "anthropic-messages" || !hasList(answer)) { for (const v of Object.values(variants)) v.list.set(k, 0); push(); continue; }
  if (entry.parentId === null) sm.resetLeaf(); else sm.branch(entry.parentId);
  const projected = sm.buildSessionProjection().entries;
  let boundary = -1, lastAnswer = -1; const owners = [];
  for (const p of projected) {
    const source = p.sourceEntry; const i = index.get(source.id);
    for (const m of p.messages) { roles[m.role] = (roles[m.role] ?? 0) + 1; if (m.role !== "assistant" && m.role !== "toolResult" && m.role !== "system") boundary = Math.max(boundary, i); }
    if (!isAssistant(source)) continue;
    lastAnswer = Math.max(lastAnswer, i);
    const n = thinkingCount(p.messages[0]?.content);
    if (n > 0 && sameModel(source.message, answer)) owners.push({ i, n });
  }
  const reported = listLength(answer); replayed++;
  for (const [name, r] of Object.entries(rules)) {
    const predicted = sum(owners.filter((o) => r.stale.has(o.i)).map((o) => o.n)); const s = score[name];
    const row = (s.byProvider[answer.provider] ??= { answers: 0, exact: 0 }); row.answers++;
    if (predicted === reported) { s.exact++; row.exact++; } else if (predicted > reported) s.over++; else { s.under++; s.gap += reported - predicted; }
  }
  // the model of what the API holds stale
  const best = rules[BEST];
  for (const i of [...unknown]) if (best.stale.has(i)) unknown.delete(i);
  const ruled = sum(owners.filter((o) => best.stale.has(o.i)).map((o) => o.n));
  const gap = reported - ruled;
  if (gap > previousGap + 0 && gap > sum(owners.filter((o) => unknown.has(o.i)).map((o) => o.n))) { unknownEvents++; for (const o of owners) if (!best.stale.has(o.i)) unknown.add(o.i); }
  previousGap = gap;
  const staleNow = (i) => best.stale.has(i) || unknown.has(i);
  truth.compared++; if (sum(owners.filter((o) => staleNow(o.i)).map((o) => o.n)) === reported) truth.exact++;
  recorded.reported.push(reported); recorded.uploaded.push(sum(owners.map((o) => o.n))); recorded.shown.push(sum(owners.filter((o) => !staleNow(o.i)).map((o) => o.n)));
  for (const v of Object.values(variants)) {
    let hash = 0, list = 0, shown = 0, uploaded = 0, firstStrippedValid = Infinity, firstStrippedStale = Infinity;
    for (const o of owners) {
      const past = o.i < boundary && o.i !== lastAnswer;
      const strip = past && (best.stale.has(o.i) || (v.watermark ? o.i <= v.mark : (v.list.get(o.i) ?? 0) > 0));
      if (strip) { if (!staleNow(o.i)) { v.strippedValid += o.n; firstStrippedValid = Math.min(firstStrippedValid, o.i); } else firstStrippedStale = Math.min(firstStrippedStale, o.i); continue; }
      uploaded += o.n;
      const atCreation = v.prefix.get(o.i);
      const ok = !staleNow(o.i) && (atCreation === undefined || atCreation === hash);
      if (ok) shown += o.n; else list += o.n;
      hash = (hash * 31 + o.i * 2654435761 + o.n) % 9007199254740881;
    }
    v.list.set(k, list); v.prefix.set(k, hash); if (list > 0) v.mark = k;
    v.lists.push(list); v.shown.push(shown); v.uploaded.push(uploaded);
  }
  push();
}
console.log(`answers with a report: ${replayed}`);
for (const [name, s] of Object.entries(score)) console.log(`RULE "${name}": equal to the report at ${s.exact} (${pct(s.exact, replayed)}); rule above the report at ${s.over}; rule below at ${s.under}, by ${s.gap} entries in all (${pct(s.gap, sum(recorded.reported))} of the recorded entries); by provider ${JSON.stringify(s.byProvider)}`);
console.log(`MODEL of what the API holds stale (rule "${BEST}" plus ${unknownEvents} events of unknown cause): equal to the report at ${truth.exact} of ${truth.compared} (${pct(truth.exact, truth.compared)})`);
console.log(`AS RECORDED: entries ${sum(recorded.reported)}; per answer median ${quant(recorded.reported, 0.5)}; uploaded per request median ${quant(recorded.uploaded, 0.5)}; shown to the model mean ${(sum(recorded.shown) / replayed).toFixed(1)}, median ${quant(recorded.shown, 0.5)}`);
for (const [name, v] of Object.entries(variants)) {
  const zero = v.lists.filter((x) => x === 0).length;
  console.log(`IF STRIPPED (${name}): entries ${sum(v.lists)} (${pct(sum(v.lists), sum(recorded.reported))} of recorded); answers without an entry ${zero} (${pct(zero, replayed)}); per answer median ${quant(v.lists, 0.5)}, 90% ${quant(v.lists, 0.9)}, 99% ${quant(v.lists, 0.99)}, max ${Math.max(...v.lists)}; uploaded per request median ${quant(v.uploaded, 0.5)}, 90% ${quant(v.uploaded, 0.9)}; shown to the model mean ${(sum(v.shown) / replayed).toFixed(1)}, median ${quant(v.shown, 0.5)}; valid blocks stripped, counted per request ${v.strippedValid}`);
}

console.log('roles of the messages in the replayed contexts (message-requests):', JSON.stringify(roles));
