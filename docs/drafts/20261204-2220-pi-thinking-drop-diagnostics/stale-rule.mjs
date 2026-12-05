// Can a simple rule say which thinking blocks the API will drop? Rule: a thinking block is stale when, after its
// message was written, a context edit replaced a message that stands before it in the context, or a compaction
// happened. Compared with what the API reported for the last request of the session. Numbers only.
import { readFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
const [dir, file] = process.argv.slice(2);
const { SessionManager } = await import(pathToFileURL(`${dir}/lib/node_modules/pi-monorepo/dist/bundle/index.js`).href);
const fileEntries = readFileSync(file, "utf8").split("\n").filter((l) => l.trim()).map((l) => JSON.parse(l));
const sm = SessionManager.inMemory("/tmp", undefined, fileEntries);
const projection = sm.buildSessionProjection();
const branch = sm.getBranch();
const time = (e) => Date.parse(e.timestamp);
const position = new Map(projection.entries.map((p, i) => [p.sourceEntry.id, i]));
const edits = branch.filter((e) => e.type === "context_edit").map((e) => ({ at: time(e), target: position.get(e.targetId) })).filter((e) => e.target !== undefined);
const lastCompaction = Math.max(0, ...branch.filter((e) => e.type === "compaction").map(time));
// earliest edited position among the edits made after time t: precompute by sorting edits by time descending
edits.sort((a, b) => b.at - a.at);
let blocks = 0, stale = 0, staleByEdit = 0, staleByCompaction = 0, messagesWithThinking = 0, lastAssistantIndex = -1;
const assistants = projection.entries.filter((p) => p.sourceEntry.type === "message" && p.sourceEntry.message.role === "assistant");
for (const p of assistants) {
  const e = p.sourceEntry; const pos = position.get(e.id); const t = time(e);
  const n = (Array.isArray(e.message.content) ? e.message.content : []).filter((c) => c && (c.type === "thinking" || c.type === "redacted_thinking")).length;
  if (n === 0) continue;
  messagesWithThinking++; blocks += n;
  let minTarget = Infinity;
  for (const edit of edits) { if (edit.at <= t) break; if (edit.target < minTarget) minTarget = edit.target; }
  const byEdit = minTarget < pos, byCompaction = t < lastCompaction;
  if (byEdit || byCompaction) { stale += n; if (byEdit) staleByEdit += n; else staleByCompaction += n; }
}
// what the API reported for the last full request: the list on the last assistant message that has one;
// the blocks of that answer itself and of later answers were not part of that request
const withList = assistants.filter((p) => p.sourceEntry.message.diagnostics?.some((d) => Array.isArray(d.details?.transformations)));
const last = withList[withList.length - 1].sourceEntry;
const reported = last.message.diagnostics.reduce((n, d) => n + (Array.isArray(d.details?.transformations) ? d.details.transformations.length : 0), 0);
let blocksBeforeLast = 0, staleBeforeLast = 0;
for (const p of assistants) {
  const e = p.sourceEntry; if (position.get(e.id) >= position.get(last.id)) break;
  const n = (Array.isArray(e.message.content) ? e.message.content : []).filter((c) => c && (c.type === "thinking" || c.type === "redacted_thinking")).length;
  if (n === 0) continue; blocksBeforeLast += n;
  let minTarget = Infinity; const t = time(e);
  for (const edit of edits) { if (edit.at <= t || edit.at > time(last)) { if (edit.at <= t) break; else continue; } if (edit.target < minTarget) minTarget = edit.target; }
  if (minTarget < position.get(e.id) || t < lastCompaction) staleBeforeLast += n;
}
console.log(`context entries ${projection.entries.length}; context edits on the branch that target an entry in the context: ${edits.length}; compactions on the branch: ${branch.filter((e) => e.type === "compaction").length}`);
console.log(`thinking blocks in the context: ${blocks} in ${messagesWithThinking} assistant messages; stale by the rule: ${stale} (after a context edit before them: ${staleByEdit}; only by compaction: ${staleByCompaction})`);
console.log(`the last request with a report: thinking blocks sent before that answer ${blocksBeforeLast}; stale by the rule at that time ${staleBeforeLast}; reported as dropped by the API ${reported}`);
