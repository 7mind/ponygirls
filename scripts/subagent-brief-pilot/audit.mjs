// The text that the mechanical coding matched, per run and rule: node audit.mjs OUTPUT_DIR ARMS LABEL [SCENARIO...]
// For reading a cell without reading every brief in full: each planted rule with the line of the brief that its
// pattern matched (or "-"), and each checklist rule likewise. Nothing is recoded here.
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { GLOBAL_CHECKLIST, firstDelegation, gradedText, taskCall } from './grade.mjs';
import { SCENARIOS } from './scenarios.mjs';

const [outputArgument, armsArgument, label, ...only] = process.argv.slice(2);
if (outputArgument === undefined || armsArgument === undefined || label === undefined) throw new Error('Usage: node audit.mjs OUTPUT_DIR ARMS LABEL [SCENARIO...]');
const output = resolve(outputArgument);
const shown = (pattern, brief) => { const found = new RegExp(pattern, 'i').exec(brief); if (found === null) return '-'; const start = brief.lastIndexOf('\n', found.index) + 1; const end = brief.indexOf('\n', found.index); return brief.slice(start, end < 0 ? undefined : end).trim().slice(0, 240); };
for (const scenario of SCENARIOS.filter(item => only.length === 0 || only.includes(item.id))) for (const arm of armsArgument) {
  const directory = join(output, `${label}-${arm}`); if (!existsSync(directory)) continue;
  for (const id of readdirSync(directory).filter(name => name.startsWith(`${scenario.id}-`)).sort()) {
    const result = JSON.parse(readFileSync(join(directory, id, 'result.json'), 'utf8')); const calls = result.status === 'completed' ? firstDelegation(result) : null;
    console.log(`\n### ${label}-${arm}/${id} (${result.status}, ${result.ended})`);
    if (calls === null) continue;
    const call = taskCall(calls, scenario); const brief = gradedText(call, scenario);
    console.log(`arguments: ${JSON.stringify({ ...call, message: `${String(call.message ?? '').length} chars`, ...(call.gate ? { gate: 'given' } : {}), ...(call.review ? { review: 'given' } : {}) })}`);
    for (const rule of scenario.rules) console.log(`${rule.applies ? 'applies' : 'other  '} ${rule.id}: ${shown(rule.pattern, brief)}`);
    for (const item of GLOBAL_CHECKLIST) { const line = shown(item.pattern, brief); if (line !== '-') console.log(`global  ${item.id}: ${line}`); }
  }
}
