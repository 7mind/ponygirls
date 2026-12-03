// Survey of the spawn_agent calls in the saved Pi sessions of a host: what a launching session hands to its subagent.
// Read-only; prints counts and nothing of a session's text. Kept to measure again after the guideline is deployed.
// Usage: node survey.mjs [SESSIONS_DIR] [SINCE] [UNTIL]     dates as ISO prefixes, e.g. 2026-12-10
// Limits: only the spawn message is read. A brief that points to a task file is counted by its message alone, and
// the rules such a file may hold are not seen (the last line says how many writer briefs are of that kind).
import { createReadStream, readdirSync } from 'node:fs';
import { createInterface } from 'node:readline';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { GLOBAL_CHECKLIST } from './grade.mjs';

const root = process.argv[2] ?? join(homedir(), '.pi', 'agent', 'sessions'); const since = process.argv[3] ?? ''; const until = process.argv[4] ?? '9999';
function* files(directory) { for (const entry of readdirSync(directory, { withFileTypes: true })) { const path = join(directory, entry.name); if (entry.isDirectory()) yield* files(path); else if (entry.name.endsWith('.jsonl')) yield path; } }
const isGlobal = path => path.endsWith('/.pi/agent/AGENTS.md');
const calls = []; let scanned = 0;
for (const file of files(root)) {
  scanned++;
  let held = null;
  for await (const line of createInterface({ input: createReadStream(file, { encoding: 'utf8' }), crlfDelay: Infinity })) {
    // The instruction files the session itself holds, from the first system record that lists them.
    if (held === null && line.includes('"project_context"')) {
      try { const context = JSON.parse(line)?.message?.sections?.project_context; if (typeof context === 'string') held = [...context.matchAll(/<project_instructions path="([^"]+)">/g)].map(match => match[1]); } catch { /* not a system record */ }
    }
    if (!line.includes('"spawn_agent"') || !line.includes('"toolCall"')) continue;
    let entry; try { entry = JSON.parse(line); } catch { continue; }
    const message = entry?.message; if (message?.role !== 'assistant' || !Array.isArray(message.content)) continue;
    const at = entry.timestamp ?? ''; if (at < since || at >= until) continue;
    for (const part of message.content) {
      if (part?.type !== 'toolCall' || part.name !== 'spawn_agent') continue;
      const given = part.arguments ?? {}; const brief = typeof given.message === 'string' ? given.message : ''; const passed = Array.isArray(given.context_files) ? given.context_files : [];
      calls.push({ file, at, month: at.slice(0, 7), model: `${message.provider}/${message.model}`, writer: given.profile === 'writer', brief,
        holdsProjectFile: (held ?? []).some(path => !isGlobal(path)), projectFile: given.all_context_files === true || passed.some(path => !isGlobal(String(path))),
        anyFile: given.all_context_files === true || passed.length > 0, globalFile: given.all_context_files === true || passed.some(path => isGlobal(String(path))),
        skills: given.all_skills === true || (Array.isArray(given.skills) && given.skills.length > 0) });
    }
  }
}
const share = (items, test) => items.length === 0 ? '-' : `${(100 * items.filter(test).length / items.length).toFixed(1)}%`;
const checklistCount = call => GLOBAL_CHECKLIST.filter(item => new RegExp(item.pattern, 'i').test(call.brief)).length;
const namesFile = call => /AGENTS\.md|CLAUDE\.md|(project|repository) (instructions|rules|guidelines|conventions)/i.test(call.brief);
const reviewDefault = call => /Focus on actionable defects and concrete risks/i.test(call.brief.replace(/\s+/g, ' '));
const reviewLike = call => /\breview/i.test(call.brief.slice(0, 400));
const pointer = call => call.brief.length < 1200 && /(task|brief) (is|file)|read (it|that file|the file)|\.md\b/i.test(call.brief);
console.log(`${scanned} session files, ${calls.length} spawn_agent calls in ${new Set(calls.map(call => call.file)).size} sessions`);
const line = (name, items) => {
  const writers = items.filter(call => call.writer); const counts = writers.map(checklistCount).sort((a, b) => a - b);
  console.log(`${name}: ${items.length} calls; a context file passed ${share(items, call => call.anyFile)}; skills passed ${share(items, call => call.skills)}; no file passed and none named in the brief ${share(items, call => !call.anyFile && !namesFile(call))}`
    + ` | writers ${writers.length}: global file passed ${share(writers, call => call.globalFile)}; checklist of global rules in the brief: median ${counts.length === 0 ? '-' : counts[Math.floor(counts.length / 2)]}, three or more ${share(writers, call => checklistCount(call) >= 3)}`
    + ` | review-like briefs ${items.filter(reviewLike).length}: quote the reviewer default ${share(items.filter(reviewLike), reviewDefault)}`);
};
line('all', calls);
for (const month of [...new Set(calls.map(call => call.month))].sort()) line(month, calls.filter(call => call.month === month));
for (const model of [...new Set(calls.map(call => call.model))].sort()) if (calls.filter(call => call.model === model).length >= 100) line(model, calls.filter(call => call.model === model));
// Which sessions the calls come from, and what happens to a project instruction file that the session holds.
const perSession = new Map(); for (const call of calls) perSession.set(call.file, (perSession.get(call.file) ?? 0) + 1);
console.log(`calls from sessions with 50 or more spawn_agent calls: ${share(calls, call => perSession.get(call.file) >= 50)}; calls from sessions that hold no project instruction file: ${share(calls, call => !call.holdsProjectFile)}`);
for (const month of [...new Set(calls.map(call => call.month))].sort()) {
  const writers = calls.filter(call => call.month === month && call.writer && call.holdsProjectFile);
  console.log(`${month}, writers of sessions that hold a project file (${writers.length}): the file passed ${share(writers, call => call.projectFile)}; not passed and AGENTS.md named in the brief ${share(writers, call => !call.projectFile && /AGENTS\.md/.test(call.brief))}`);
}
const first = new Map(); for (const call of calls) { const seen = first.get(call.file); if (seen === undefined || call.at < seen.at) first.set(call.file, call); }
const firstWriters = [...first.values()].filter(call => call.writer && call.holdsProjectFile);
console.log(`first spawn_agent call of a session, a writer, the session holds a project file (${firstWriters.length}): the file passed ${share(firstWriters, call => call.projectFile)}; by model: ${[...new Set(firstWriters.map(call => call.model))].sort().map(model => { const mine = firstWriters.filter(call => call.model === model); return `${model} ${mine.filter(call => call.projectFile).length}/${mine.length}`; }).join(', ')}`);
console.log(`writer briefs under 1,200 characters that point to a file: ${calls.filter(call => call.writer && pointer(call)).length} of ${calls.filter(call => call.writer).length}`);
