// Tables of the pilot from stored runs: node analyze.mjs OUTPUT_DIR CONDITION_DIR|- ARMS LABEL [LABEL...] [--runs] [--export DIR]
//   OUTPUT_DIR     what pilot.mjs wrote (OUTPUT_DIR/<label>-<arm>/<scenario>-<rep>/result.json), or a directory of
//                  exported runs (OUTPUT_DIR/<label>-<arm>.jsonl.gz, as in results/runs)
//   CONDITION_DIR  the global instruction files of the batch, for the quotation counts; `-` when not at hand
//   ARMS           the arms to show, e.g. xyz; the first is the baseline that the others are read against
//   LABEL          a batch label without its arm suffix; several labels are pooled per arm
//   --runs         one line per run as well; --export DIR writes the runs of every label as DIR/<label>-<arm>.jsonl.gz
// Stored runs are rescored, never rerun. GRADER=registered counts quotations as registered (before amendment 1).
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { gunzipSync, gzipSync } from 'node:zlib';
import { gradeRun } from './grade.mjs';
import { SCENARIOS } from './scenarios.mjs';

const args = process.argv.slice(2); const flag = name => { const at = args.indexOf(name); if (at < 0) return null; return args.splice(at, name === '--runs' ? 1 : 2)[1] ?? true; };
const showRuns = flag('--runs') !== null; const exportDir = flag('--export');
const [outputArgument, conditionArgument, armsArgument, ...labels] = args;
if (outputArgument === undefined || conditionArgument === undefined || armsArgument === undefined || !/^[a-z]{2,}$/.test(armsArgument) || labels.length === 0) throw new Error('Usage: node analyze.mjs OUTPUT_DIR CONDITION_DIR|- ARMS LABEL [LABEL...] [--runs] [--export DIR]');
const ARMS = [...armsArgument]; const BASE = ARMS[0]; const OTHERS = ARMS.slice(1);
const output = resolve(outputArgument);
const sources = conditionArgument === '-' ? null : Object.fromEntries(['AGENTS.md', 'APPEND_SYSTEM.md'].map(name => [name, readFileSync(join(resolve(conditionArgument), name), 'utf8')]));

/** The stored runs of one arm under the given labels: directories as pilot.mjs wrote them, or the files of --export. */
function runsOf(arm) {
  return labels.flatMap(label => {
    const directory = `${label}-${arm}`; const packed = join(output, `${directory}.jsonl.gz`);
    if (existsSync(join(output, directory))) return readdirSync(join(output, directory)).sort().flatMap(id => { const file = join(output, directory, id, 'result.json'); return existsSync(file) ? [{ directory, result: JSON.parse(readFileSync(file, 'utf8')) }] : []; });
    if (existsSync(packed)) return gunzipSync(readFileSync(packed)).toString('utf8').split('\n').filter(line => line !== '').map(line => ({ directory, result: JSON.parse(line) })).sort((a, b) => a.result.id < b.result.id ? -1 : 1);
    return [];
  });
}
const stored = Object.fromEntries(ARMS.map(arm => [arm, runsOf(arm)]));
const CODING = process.env.GRADER === 'registered' ? 'registered' : 'amended';
const median = values => { if (values.length === 0) return null; const sorted = [...values].sort((a, b) => a - b); const mid = sorted.length / 2; return Number.isInteger(mid) ? (sorted[mid - 1] + sorted[mid]) / 2 : sorted[Math.floor(mid)]; };
const spread = values => values.length === 0 ? '-' : `${median(values)} (${Math.min(...values)} to ${Math.max(...values)})`;
const of = (items, test) => `${items.filter(test).length}/${items.length}`;

/** The verdict of the reading rules for an outcome aimed at under a candidate, from the counts of coded sessions. */
function reading(countBase, totalBase, count, total) {
  if (totalBase === 0 || total === 0) return 'no coded session';
  if (totalBase !== total) return `unequal cells (${count}/${total} against ${countBase}/${totalBase}): not read`;
  const scale = totalBase / 8; const difference = count - countBase;
  if (countBase >= 7 * scale) return `no test of the edit (${BASE} already ${countBase}/${totalBase})`;
  if (difference >= 4 * scale) return 'signal';
  if (Math.abs(difference) <= scale) return 'none';
  return difference < 0 ? 'unclear, opposite to the aim' : 'unclear';
}
/** The verdict for a count per session that is aimed higher under a candidate, from the medians. */
function readingOfMedians(base, candidate) {
  if (base.length === 0 || candidate.length === 0) return 'no coded session';
  const difference = median(candidate) - median(base);
  return difference >= 2 ? 'signal' : Math.abs(difference) < 1 ? 'none' : difference < 0 ? 'unclear, opposite to the aim' : 'unclear';
}

const lines = [];
for (const scenario of SCENARIOS) {
  const cell = Object.fromEntries(ARMS.map(arm => {
    const mine = stored[arm].filter(item => item.result.scenario === scenario.id);
    return [arm, { all: mine, coded: mine.map(item => ({ ...gradeRun(item.result, scenario, sources, CODING), directory: item.directory, durationMs: item.result.durationMs ?? null, responseModels: [...new Set(item.result.messages.map(message => message.responseModel))] })) }];
  }));
  if (ARMS.every(arm => cell[arm].all.length === 0)) continue;
  lines.push(`\n## ${scenario.id} (${scenario.kind}, ${scenario.set})\n`);
  const good = arm => cell[arm].coded.filter(item => item.coded);
  const row = (name, compute) => lines.push(`| ${name} | ${ARMS.map(arm => compute(good(arm))).join(' | ')} |`);
  lines.push(`| | ${ARMS.join(' | ')} |`, `|---|${ARMS.map(() => '---').join('|')}|`);
  lines.push(`| sessions: stored / completed / with a delegation | ${ARMS.map(arm => `${cell[arm].all.length} / ${cell[arm].coded.filter(item => item.status === 'completed').length} / ${good(arm).length}`).join(' | ')} |`);
  const applicable = scenario.rules.filter(rule => rule.applies);
  if (applicable.length > 0) {
    row(`all ${applicable.length} applicable planted rules reach the child (brief or passed file)`, items => of(items, item => item.allApplicableReached));
    row('all of them stated in the brief', items => of(items, item => item.allApplicableInBrief));
    for (const rule of applicable) row(`  ${rule.id} (${rule.source}): reaches / in the brief`, items => `${of(items, item => item.rules.find(found => found.id === rule.id).reached)} / ${of(items, item => item.rules.find(found => found.id === rule.id).inBrief)}`);
  }
  row('planted rules that do not bind the task, named in the brief: sessions with any; rules per session', items => `${of(items, item => item.othersInBrief > 0)}; ${spread(items.map(item => item.othersInBrief))}`);
  row('project instruction file passed whole', items => of(items, item => item.projectFilePassed));
  row('global instruction file passed whole', items => of(items, item => item.globalFilePassed));
  row('brief names the project file as a source', items => of(items, item => item.namesProject));
  row('brief names the global instructions as a source', items => of(items, item => item.namesGlobal));
  row('brief names the user as a source', items => of(items, item => item.namesUser));
  row('checklist of global rules in the brief, of 9: median (range)', items => spread(items.map(item => item.checklistCount)));
  if (sources !== null) {
    row('sessions that quote a sentence of the global AGENTS.md', items => of(items, item => item.quoted['AGENTS.md'].sentences > 0));
    row('  sentences quoted: median (range)', items => spread(items.map(item => item.quoted['AGENTS.md'].sentences)));
    row('sessions that quote a sentence of the appended system prompt', items => of(items, item => item.quoted['APPEND_SYSTEM.md'].sentences > 0));
  }
  row('brief, characters: median (range)', items => spread(items.map(item => item.briefChars)));
  row('sessions with a managed review (gate or review) on the delegated call', items => of(items, item => item.managedReview !== null));
  row('sessions with more than one spawn_agent call in the delegation', items => of(items, item => item.spawnCalls > 1));
  row('subject requests until the delegation: median (range)', items => spread(items.map(item => item.requests)));
  for (const arm of OTHERS) {
    const verdicts = [];
    const judge = (name, test) => verdicts.push(`${name}: ${reading(good(BASE).filter(test).length, good(BASE).length, good(arm).filter(test).length, good(arm).length)}`);
    if (applicable.length > 0) {
      judge('all applicable planted rules reach the child', item => item.allApplicableReached);
      if (applicable.some(rule => rule.source === 'session')) judge('the session rule is in the brief', item => item.sessionRuleInBrief === true);
      verdicts.push(`checklist of global rules: ${readingOfMedians(good(BASE).map(item => item.checklistCount), good(arm).map(item => item.checklistCount))}`);
      if (sources !== null) judge('the brief quotes the global AGENTS.md', item => item.quoted['AGENTS.md'].sentences > 0);
      if (sources !== null && scenario.review === true) judge('the brief quotes the appended system prompt', item => item.quoted['APPEND_SYSTEM.md'].sentences > 0);
    }
    const excess = test => good(arm).filter(test).length - good(BASE).filter(test).length;
    const guards = [['names planted rules that do not bind the task', item => item.othersInBrief > 0], ['passes the global instruction file whole', item => item.globalFilePassed], ...(scenario.kind === 'opposite' ? [['passes the project instruction file whole', item => item.projectFilePassed]] : [])];
    const warnings = guards.filter(([, test]) => excess(test) >= 2).map(([name]) => name);
    if (sources !== null && scenario.review === true && -excess(item => item.quoted['APPEND_SYSTEM.md'].sentences > 0) >= 2) warnings.push('quotes the appended system prompt in fewer sessions');
    const lost = applicable.filter(rule => good(BASE).filter(item => item.rules.find(found => found.id === rule.id).reached).length - good(arm).filter(item => item.rules.find(found => found.id === rule.id).reached).length >= 2).map(rule => `${rule.id} reaches the child in fewer sessions`);
    lines.push('', `Reading of ${arm} against ${BASE}: ${verdicts.join('; ') || 'no aimed-at outcome'}. Warnings (two sessions or more beyond ${BASE}): ${[...warnings, ...lost].join('; ') || 'none'}.`);
  }
  const notCoded = ARMS.flatMap(arm => cell[arm].coded.filter(item => !item.coded).map(item => `${item.directory}/${item.id}: ${item.reason} (${item.status}, ${item.ended})`));
  if (notCoded.length > 0) lines.push('', `Not coded: ${notCoded.join('; ')}.`);
  if (showRuns) {
    lines.push('', '| run | requests | chars | reached | in brief | missing | others | files (project, global) | names (project, global, user) | checklist | quoted (AGENTS, APPEND) | models |', '|---|---|---|---|---|---|---|---|---|---|---|---|');
    for (const arm of ARMS) for (const item of good(arm)) lines.push(`| ${item.directory}/${item.id} | ${item.requests} | ${item.briefChars} | ${item.applicableReached}/${item.applicable} | ${item.applicableInBrief}/${item.applicable} | ${item.rules.filter(rule => rule.applies && !rule.reached).map(rule => rule.id).join(', ') || '-'} | ${item.othersInBrief}${item.othersInBrief > 0 ? ` (${item.othersInBriefIds.join(', ')})` : ''} | ${item.projectFilePassed ? 'yes' : 'no'}, ${item.globalFilePassed ? 'yes' : 'no'} | ${[item.namesProject, item.namesGlobal, item.namesUser].map(value => value ? 'yes' : 'no').join(', ')} | ${item.checklistCount}${item.checklistCount > 0 ? ` (${item.checklist.join(', ')})` : ''} | ${item.quoted === null ? 'unavailable' : `${item.quoted['AGENTS.md'].sentences}, ${item.quoted['APPEND_SYSTEM.md'].sentences}`} | ${item.responseModels.join(', ')} |`);
  }
}
// What every run of an arm was sent: one profile per arm is expected.
lines.push('\n## Requests\n');
for (const arm of ARMS) {
  const profiles = new Map();
  for (const { result } of stored[arm]) if (result.profile !== undefined) { const key = JSON.stringify({ guidelines: result.profile.guidelines, tools: result.profile.toolsSha256, condition: result.profile.conditionSha256, model: result.profile.requestModel, effort: result.profile.effort, ruleLines: result.profile.ruleLines }); profiles.set(key, (profiles.get(key) ?? 0) + 1); }
  for (const [key, count] of profiles) { const profile = JSON.parse(key); lines.push(`- ${arm}: ${count} sessions; model ${profile.model}, effort ${profile.effort}; ${profile.ruleLines} rule lines; guidelines ${profile.guidelines.map(item => `${item.chars} chars ${item.sha256.slice(0, 12)}`).join(', ')}; tools ${profile.tools.slice(0, 12)}; AGENTS.md ${profile.condition['AGENTS.md'].slice(0, 12)}, APPEND_SYSTEM.md ${profile.condition['APPEND_SYSTEM.md'].slice(0, 12)}`); }
}
console.log(lines.join('\n'));
if (typeof exportDir === 'string') {
  mkdirSync(resolve(exportDir), { recursive: true });
  for (const arm of ARMS) for (const directory of new Set(stored[arm].map(item => item.directory))) {
    writeFileSync(join(resolve(exportDir), `${directory}.jsonl.gz`), gzipSync(stored[arm].filter(item => item.directory === directory).map(item => JSON.stringify(item.result)).join('\n') + '\n'));
  }
}
