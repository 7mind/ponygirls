// For a session journal: at every request (every assistant answer), what the stale-thinking function takes out of
// the request, as a difference from the previous request, beside the recorded usage and the API's report.
// Answers are named turn.request. Numbers and positions only.
// usage: node live-trace.mjs <pi dir> <session.jsonl> <path to stale-thinking.ts> [first turn to print]
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
const [dir, file, modulePath, from = "1"] = process.argv.slice(2);
const { SessionManager } = await import(pathToFileURL(`${dir}/lib/node_modules/pi-monorepo/dist/bundle/index.js`).href);
const { stripStaleThinking } = await import(pathToFileURL(modulePath).href);
const fileEntries = readFileSync(file, "utf8").split("\n").filter((l) => l.trim()).map((l) => JSON.parse(l));
const sm = SessionManager.inMemory("/tmp", undefined, fileEntries);
const branch = sm.getBranch();
const isAssistant = (e) => e.type === "message" && e.message.role === "assistant";
const signed = (content) => (Array.isArray(content) ? content.filter((c) => c && c.type === "thinking" && (c.redacted === true || (typeof c.thinkingSignature === "string" && c.thinkingSignature.trim().length > 0))).length : 0);
const name = new Map(); { let turn = 0, req = 0; for (const e of branch) { if (e.type === "message" && e.message.role === "user") { turn++; req = 0; } if (isAssistant(e)) { req++; name.set(e.message.timestamp, `${turn}.${req}`); } } }
let previous = new Set(); let edits = 0;
for (let k = 0; k < branch.length; k++) {
  const entry = branch[k];
  if (entry.type === "context_edit") edits++;
  if (!isAssistant(entry)) continue;
  if (entry.parentId === null) sm.resetLeaf(); else sm.branch(entry.parentId);
  const messages = sm.buildSessionProjection().messages;
  const out = stripStaleThinking(branch.slice(0, k), messages);
  const stripped = new Set(); let sent = 0;
  for (let i = 0; i < messages.length; i++) { const m = messages[i]; if (m.role !== "assistant") continue; const left = signed(out[i].content); if (signed(m.content) > 0 && left === 0) stripped.add(name.get(m.timestamp)); sent += left; }
  const added = [...stripped].filter((x) => !previous.has(x)); const back = [...previous].filter((x) => !stripped.has(x));
  const u = entry.message.usage ?? {}; const total = (u.input ?? 0) + (u.cacheRead ?? 0) + (u.cacheWrite ?? 0);
  const dropped = (entry.message.diagnostics ?? []).reduce((n, d) => n + (d.type === "anthropic_input_transformations" ? (d.details?.transformations ?? []).length : 0), 0);
  const me = name.get(entry.message.timestamp);
  const short = (xs) => (xs.length <= 8 ? xs.join(" ") : `${xs.slice(0, 3).join(" ")} … ${xs.slice(-3).join(" ")} (${xs.length})`);
  if (Number(me.split(".")[0]) >= Number(from) && (added.length || back.length || dropped || edits || total && (u.cacheRead ?? 0) / total < 0.85))
    console.log(`request ${me.padEnd(5)} | edits since the last answer ${String(edits).padStart(2)} | thinking blocks sent ${String(sent).padStart(2)} | newly left out: ${short(added) || "-"}${back.length ? ` | sent again: ${short(back)}` : ""} | API reported dropped ${dropped} | cached ${(100 * (u.cacheRead ?? 0) / total).toFixed(1)}% of ${total}, written ${u.cacheWrite ?? 0}`);
  previous = stripped; edits = 0;
}
