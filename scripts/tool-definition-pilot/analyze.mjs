// Grades stored runs of the tool-definition pilot and prints the tables and the reading rules; no model is called.
// Usage: node analyze.mjs [--runs] [--flagged] [--v1] NAME=A_SOURCE,B_SOURCE ...
//   --v1 grades by coding v1 (corrections 1 to 3 of the fixtures); the default is v2 (corrections 1 to 7).
//   a source is a run directory of pilot.mjs or a file written by export-results.mjs (results/<batch>/<label>.jsonl.gz);
//   several sources of one arm are joined with "+" (a top-up beside its batch).
//   --runs prints one line per run; --flagged prints every call that is not good, as stored.
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { gunzipSync } from 'node:zlib';
import { gradeRun } from './grade.mjs';
import { GROUPS, SCENARIOS, SCENARIOS_V1 } from './scenarios.mjs';

/** The runs of one source, whichever form it has. */
export function loadRuns(source) {
  if (statSync(source).isDirectory()) {
    if (existsSync(join(source, 'summary.json'))) return JSON.parse(readFileSync(join(source, 'summary.json'), 'utf8')).results;
    // A process that was stopped before its end wrote no summary: its finished runs are read one by one, and a run
    // that never finished stays 'running' and is reported with the failed ones.
    return readdirSync(source).filter(name => existsSync(join(source, name, 'result.json'))).map(name => JSON.parse(readFileSync(join(source, name, 'result.json'), 'utf8')));
  }
  return (source.endsWith('.gz') ? gunzipSync(readFileSync(source)).toString('utf8') : readFileSync(source, 'utf8')).split('\n').filter(line => line !== '').map(line => JSON.parse(line));
}
const loadArm = sources => sources.split('+').flatMap(source => { if (!existsSync(source)) throw new Error(`No such source: ${source}`); return loadRuns(source); });

/** One arm's runs, graded: failed runs and runs another model answered are set apart, not graded with their cell. */
export function gradeArm(runs, v1 = false) {
  const graded = [], failed = [], foreign = [];
  for (const run of runs) {
    const scenario = (v1 ? SCENARIOS_V1 : SCENARIOS).find(item => item.id === run.scenario);
    if (scenario === undefined) throw new Error(`Run ${run.id} names no scenario`);
    if (run.status !== 'completed') failed.push(run);
    else if (run.respondingModel !== undefined && run.respondingModel !== run.model) foreign.push(run);
    else graded.push({ run, scenario, grade: gradeRun(scenario, run.calls, !v1) });
  }
  return { graded, failed, foreign };
}

const count = (items, test) => items.filter(test).length;
const of = (items, test) => `${count(items, test)}/${items.length}`;
const sum = values => values.reduce((total, value) => total + value, 0);
const median = values => { const sorted = [...values].sort((left, right) => left - right); return sorted.length === 0 ? null : sorted[Math.floor((sorted.length - 1) / 2)]; };

/** The four reading rules for one subject, as the protocol states them. */
export function readingRules(a, b) {
  const good = (arm, test) => count(arm.graded, item => item.grade.good && test(item));
  const overall = good(b, () => true) - good(a, () => true);
  const groups = GROUPS.map(group => ({ group, difference: good(b, item => item.scenario.group === group) - good(a, item => item.scenario.group === group) }));
  const scenarios = SCENARIOS.map(scenario => ({ id: scenario.id, a: good(a, item => item.scenario.id === scenario.id), b: good(b, item => item.scenario.id === scenario.id),
    n: Math.min(count(a.graded, item => item.scenario.id === scenario.id), count(b.graded, item => item.scenario.id === scenario.id)) }));
  // Rule 3: two or more fewer calls for a top-up; with the top-up read (twelve or more per arm), three or more fewer count.
  const toTopUp = scenarios.filter(item => item.n < 12 && item.b <= item.a - 2).map(item => item.id);
  const against = scenarios.filter(item => item.n >= 12 && item.b <= item.a - 3).map(item => item.id);
  const refusals = count(b.graded, item => item.grade.refused !== null) - count(a.graded, item => item.grade.refused !== null);
  return { overall, overallHolds: overall >= -3, groups, groupsHold: groups.every(item => item.difference >= -2), toTopUp, against, scenariosHold: toTopUp.length === 0 && against.length === 0, refusals, refusalsHold: refusals <= 2,
    holds: overall >= -3 && groups.every(item => item.difference >= -2) && toTopUp.length === 0 && against.length === 0 && refusals <= 2 };
}

function profileLine(arm) {
  const runs = arm.graded.map(item => item.run);
  const distinct = key => [...new Set(runs.map(run => run.profile[key]))];
  const input = runs.map(run => run.usage === null || run.usage === undefined ? null : run.usage.input + run.usage.cacheRead + run.usage.cacheWrite).filter(value => value !== null);
  return `${runs.length} graded, ${arm.failed.length} failed, ${arm.foreign.length} answered by another model · system ${distinct('systemSha256').map(value => value.slice(0, 12)).join(', ')} (${distinct('systemChars').join(', ')} chars) · tools ${distinct('toolsSha256').map(value => value.slice(0, 12)).join(', ')} (${distinct('toolChars').join(', ')} chars, the sixteen under test ${distinct('testedToolChars').join(', ')}) · effort ${distinct('effort').join(', ')} · prompt tokens reported, median ${median(input)}`;
}

function report(name, a, b, options) {
  const lines = [`## ${name}`, '', `Arm A: ${profileLine(a)}`, `Arm B: ${profileLine(b)}`, ''];
  lines.push('| Scenario | Group | A good | B good | A outcomes | B outcomes |', '|---|---|---|---|---|---|');
  const outcomes = (arm, id) => { const items = arm.graded.filter(item => item.scenario.id === id); const kinds = {};
    for (const item of items) { const key = item.grade.refused !== null ? `${item.grade.outcome}, refused` : item.grade.outcome; kinds[key] = (kinds[key] ?? 0) + 1; }
    return Object.entries(kinds).map(([kind, total]) => `${kind} ${total}`).join('; '); };
  for (const scenario of SCENARIOS) {
    const inA = a.graded.filter(item => item.scenario.id === scenario.id), inB = b.graded.filter(item => item.scenario.id === scenario.id);
    if (inA.length + inB.length === 0) continue;
    lines.push(`| \`${scenario.id}\` | ${scenario.group} | ${of(inA, item => item.grade.good)} | ${of(inB, item => item.grade.good)} | ${outcomes(a, scenario.id)} | ${outcomes(b, scenario.id)} |`);
  }
  lines.push('', '| Group | A good | B good |', '|---|---|---|');
  for (const group of GROUPS) lines.push(`| ${group} | ${of(a.graded.filter(item => item.scenario.group === group), item => item.grade.good)} | ${of(b.graded.filter(item => item.scenario.group === group), item => item.grade.good)} |`);
  lines.push(`| **all** | ${of(a.graded, item => item.grade.good)} | ${of(b.graded, item => item.grade.good)} |`, '');
  const rules = readingRules(a, b);
  lines.push(`Rule 1, overall: B − A = ${rules.overall} (at least −3): ${rules.overallHolds ? 'holds' : 'FAILS'}.`);
  lines.push(`Rule 2, per group: ${rules.groups.filter(item => item.difference !== 0).map(item => `${item.group} ${item.difference > 0 ? '+' : ''}${item.difference}`).join(', ') || 'no difference'} (each at least −2): ${rules.groupsHold ? 'holds' : 'FAILS'}.`);
  lines.push(`Rule 3, per scenario: to top up ${rules.toTopUp.join(', ') || 'none'}; against arm B after a top-up ${rules.against.join(', ') || 'none'}: ${rules.scenariosHold ? 'holds' : 'OPEN OR FAILS'}.`);
  lines.push(`Rule 4, refusals: B − A = ${rules.refusals} (at most 2): ${rules.refusalsHold ? 'holds' : 'FAILS'}.`);
  lines.push(`**The rules ${rules.holds ? 'hold' : 'do not hold'} for ${name}.**`, '');
  if (options.runs || options.flagged) {
    for (const [armName, arm] of [['A', a], ['B', b]]) for (const item of arm.graded) {
      if (options.flagged && !options.runs && item.grade.good) continue;
      const shown = item.grade.good && !options.flagged ? '' : ` ${JSON.stringify(item.run.calls.map(call => ({ name: call.name, arguments: call.arguments, result: call.result === null ? null : call.result.text.slice(0, 160) })))}${item.run.calls.length === 0 ? ` answer: ${JSON.stringify((item.run.answer ?? '').slice(0, 300))}` : ''}`;
      lines.push(`- ${armName} ${item.run.id}: ${item.grade.outcome}${item.grade.refused === null ? '' : `, refused (${item.grade.refused})`}${item.grade.failed.length === 0 ? '' : ` [${item.grade.failed.join(', ')}]`}${item.grade.others.length === 0 ? '' : ` + ${item.grade.others.join(', ')}`}${shown}`);
    }
    for (const [armName, arm] of [['A', a], ['B', b]]) for (const run of [...arm.failed, ...arm.foreign]) lines.push(`- ${armName} ${run.id}: ${run.status === 'completed' ? `answered by ${run.respondingModel}` : `failed: ${run.errors.join('; ')}`}`);
    lines.push('');
  }
  return lines.join('\n');
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const args = process.argv.slice(2); const options = { runs: args.includes('--runs'), flagged: args.includes('--flagged'), v1: args.includes('--v1') };
  const subjects = args.filter(arg => !arg.startsWith('--'));
  if (subjects.length === 0) throw new Error('Usage: node analyze.mjs [--runs] [--flagged] NAME=A_SOURCE,B_SOURCE ...');
  for (const subject of subjects) {
    const [name, sources] = subject.split('='); const [aSource, bSource] = sources.split(',');
    const empty = { graded: [], failed: [], foreign: [] };
    console.log(report(`${name}${options.v1 ? ' (coding v1)' : ''}`, aSource === '' ? empty : gradeArm(loadArm(aSource), options.v1), bSource === undefined || bSource === '' ? empty : gradeArm(loadArm(bSource), options.v1), options));
  }
}
