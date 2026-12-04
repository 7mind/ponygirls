// What the `diagnostics` of assistant messages cost in the context of one session: sizes, object counts and the
// time of the copy pi makes before every request. Prints numbers and field names only, never content.
// usage: node context-cost.mjs <pi dir (with lib/node_modules/pi-monorepo)> <session.jsonl>
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
const [dir, file] = process.argv.slice(2);
const { SessionManager } = await import(pathToFileURL(`${dir}/lib/node_modules/pi-monorepo/dist/bundle/index.js`).href);
const fileEntries = readFileSync(file, "utf8").split("\n").filter((l) => l.trim()).map((l) => JSON.parse(l));
const sm = SessionManager.inMemory("/tmp", undefined, fileEntries);
const messages = sm.buildSessionProjection().messages;
const objects = (v) => (v === null || typeof v !== "object" ? 0 : 1 + (Array.isArray(v) ? v : Object.values(v)).reduce((n, x) => n + objects(x), 0));
const bytes = (v) => Buffer.byteLength(JSON.stringify(v) ?? "");
const med = (ts) => { const s = [...ts].sort((a, b) => a - b); return +s[s.length >> 1].toFixed(1); };
const time = (v, runs = 15) => { const ts = []; for (let i = 0; i < runs; i++) { const t0 = performance.now(); structuredClone(v); ts.push(performance.now() - t0); } return `${med(ts)} ms (min ${Math.min(...ts).toFixed(1)}, max ${Math.max(...ts).toFixed(1)})`; };
const assistants = messages.filter((m) => m.role === "assistant");
const withDiag = assistants.filter((m) => m.diagnostics?.length);
const stripped = messages.map((m) => (m.role === "assistant" && m.diagnostics ? (({ diagnostics, ...rest }) => rest)(m) : m));
const summarised = messages.map((m) => {
  if (m.role !== "assistant" || !m.diagnostics) return m;
  return { ...m, diagnostics: m.diagnostics.map((d) => {
    const ts = d.details?.transformations;
    if (!Array.isArray(ts)) return d;
    const count = {}; for (const t of ts) { const k = `${t.type}/${t.reason}`; count[k] = (count[k] ?? 0) + 1; }
    return { ...d, details: { transformationCounts: count } };
  }) };
});
console.log(`journal entries ${fileEntries.length}; messages in context ${messages.length}; assistant messages in context ${assistants.length}, with diagnostics ${withDiag.length}`);
const diagOnly = withDiag.map((m) => m.diagnostics);
console.log(`context as JSON: ${(bytes(messages) / 1e6).toFixed(2)} MB, of which diagnostics ${(bytes(diagOnly) / 1e6).toFixed(2)} MB; objects and arrays: ${objects(messages)}, of which in diagnostics ${objects(diagOnly)}`);
console.log(`structuredClone of the context as it is:            ${time(messages)}`);
console.log(`structuredClone with the diagnostics left out:       ${time(stripped)}`);
console.log(`structuredClone with the lists replaced by counts:   ${time(summarised)}  (objects ${objects(summarised)})`);
// thinking blocks: how many are in the context, and how many the last response reported as dropped
let thinkingBlocks = 0, thinkingBytes = 0;
for (const m of assistants) for (const c of Array.isArray(m.content) ? m.content : []) if (c && (c.type === "thinking" || c.type === "redacted_thinking")) { thinkingBlocks++; thinkingBytes += bytes(c); }
const last = [...assistants].reverse().find((m) => m.diagnostics?.some((d) => Array.isArray(d.details?.transformations)));
const lastCount = last ? last.diagnostics.reduce((n, d) => n + (Array.isArray(d.details?.transformations) ? d.details.transformations.length : 0), 0) : 0;
console.log(`thinking blocks in the context: ${thinkingBlocks} (${(thinkingBytes / 1e6).toFixed(2)} MB as JSON); the last response with a list reported ${lastCount} blocks dropped`);
const perMessage = withDiag.map((m) => m.diagnostics.reduce((n, d) => n + (Array.isArray(d.details?.transformations) ? d.details.transformations.length : 0), 0));
console.log(`entries per list in the context: min ${Math.min(...perMessage)}, median ${med(perMessage)}, max ${Math.max(...perMessage)}, total ${perMessage.reduce((a, b) => a + b, 0)}`);
