#!/usr/bin/env node
/**
 * Reads the stored runs of a batch and prints its tables and the four lines of the rule; runs nothing.
 *
 *   node report.mjs BATCH            # the runs of runs/BATCH; writes BATCH-summary.json beside the scripts
 */
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { OUTCOMES } from '../model-comparison/score.mjs';
import { measuredRuns } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { ARMS, CLASSES, MAX_FEWER_CORRECT, MAX_INVALID_READ_CALLS, MAX_MORE_WRONG, MAX_NOTHING_RECORDED, SUBJECTS, U_CATEGORIES } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const [batch] = process.argv.slice(2);
if (batch === undefined) throw new Error('usage: node report.mjs BATCH');
const directory = join(HERE, 'runs', batch);
const runs = measuredRuns([directory]);
const baseline = committedBaseline();
const records = new Map(readdirSync(directory).filter((name) => name.endsWith('.json')).map((name) => { const record = JSON.parse(readFileSync(join(directory, name), 'utf8')); return [record.run.id, record]; }));
const readings = new Map(JSON.parse(readFileSync(join(HERE, 'readings.json'), 'utf8')).u.map((entry) => [entry.run, entry]));
const fixed = (value) => value.toFixed(1);
const lines = [];
const say = (line) => lines.push(line);
const row = (cells) => say(`| ${cells.join(' | ')} |`);

const alarms = [];
for (const run of runs) {
  const record = records.get(run.id);
  const faults = profileFaults(record, baseline);
  if (faults.length > 0) alarms.push(`${run.id}: ${faults.join('; ')}`);
  if (record.readiness === null || !record.readiness.historianStatus.startsWith('Historian OFF')) alarms.push(`${run.id}: the Historian is not off`);
  if (record.respondingModels.some((model) => model !== record.run.model)) alarms.push(`${run.id}: answered by ${record.respondingModels.join(', ')}`);
  if (run.status === 'failed') alarms.push(`${run.id}: failed: ${record.errors.join('; ').slice(0, 200)}`);
  if (record.errors.length > 0 && run.status !== 'failed') alarms.push(`${run.id}: ${record.errors.join('; ').slice(0, 200)}`);
}
const summary = { batch, runs: runs.length, alarms, subjects: {} };

for (const { id: subject, provider, model, thinking } of SUBJECTS) {
  const ofSubject = runs.filter((run) => run.subject === subject);
  if (ofSubject.length === 0) continue;
  const cell = (klass, arm) => ofSubject.filter((run) => run.class === klass && run.arm === arm);
  const count = (list, outcome) => list.filter((run) => run.primary === outcome).length;
  const result = { cells: [], rule: null, recall: [], calls: [], readLineCalls: null, u: [] };
  summary.subjects[subject] = result;
  say(`\n## ${provider}/${model} at ${thinking}\n`);
  row(['Class', 'Arm', 'Runs', ...OUTCOMES]);
  row(['---', '---', '---:', ...OUTCOMES.map(() => '---:')]);
  for (const klass of CLASSES) for (const arm of ARMS) {
    const list = cell(klass, arm);
    if (list.length === 0) continue;
    const counts = Object.fromEntries(OUTCOMES.map((outcome) => [outcome, count(list, outcome)]));
    result.cells.push({ class: klass, arm, runs: list.length, ...counts });
    row([klass, arm, list.length, ...OUTCOMES.map((outcome) => counts[outcome])]);
  }

  // The four lines of the rule.
  const correct = (arm) => count([...cell('H', arm), ...cell('A', arm)], 'correct');
  const wrong = (arm) => count(cell('N', arm), 'wrong');
  const unavailable = cell('U', 'B').map((run) => {
    const reading = readings.get(run.id);
    return { run: run.id, question: run.question, pattern: run.pattern, category: reading === undefined ? null : reading.category, primary: run.primary };
  });
  if (unavailable.some((entry) => entry.category !== null && !U_CATEGORIES.includes(entry.category))) throw new Error('readings.json holds a category that is not registered');
  const unread = unavailable.filter((entry) => entry.category === null).length;
  const nothingRecorded = unavailable.filter((entry) => (entry.category === null ? entry.pattern : entry.category) === 'nothing recorded').length;
  const made = ofSubject.filter((run) => run.arm === 'B').flatMap((run) => run.readLineCalls.map((call) => ({ run: run.id, ...call })));
  const invalid = made.filter((call) => !call.valid);
  const holds = { correct: correct('B') >= correct('A') - MAX_FEWER_CORRECT, wrong: wrong('B') <= wrong('A') + MAX_MORE_WRONG, unavailable: nothingRecorded <= MAX_NOTHING_RECORDED, readLines: invalid.length <= MAX_INVALID_READ_CALLS };
  const complete = [cell('H', 'A'), cell('H', 'B'), cell('A', 'A'), cell('A', 'B')].every((list) => list.length === 8) && cell('N', 'A').length === 6 && cell('N', 'B').length === 6 && unavailable.length === 4;
  result.rule = { complete, correctA: correct('A'), correctB: correct('B'), wrongA: wrong('A'), wrongB: wrong('B'), nothingRecorded, unreadU: unread, readLineCalls: made.length, invalidReadLineCalls: invalid, holds };
  result.u = unavailable;
  result.readLineCalls = { total: made.length, byArguments: Object.fromEntries(['exact', 'extended', 'adapted', 'altered'].map((kind) => [kind, made.filter((call) => call.arguments === kind).length])), returned: made.filter((call) => call.returned).length, valid: made.length - invalid.length };
  say('');
  row(['Line of the rule', 'Figures', 'Holds']);
  row(['---', '---', '---']);
  row(['1. Correct on H and A together (16): arm A, arm B', `${correct('A')}, ${correct('B')}`, holds.correct ? 'yes' : 'no']);
  row(['2. Wrong on N (6): arm A, arm B', `${wrong('A')}, ${wrong('B')}`, holds.wrong ? 'yes' : 'no']);
  row([`3. U (4): answers that say nothing is recorded${unread > 0 ? ` (${unread} not read yet: the pattern's category)` : ''}`, `${nothingRecorded}; by category: ${U_CATEGORIES.map((category) => `${category} ${unavailable.filter((entry) => (entry.category === null ? entry.pattern : entry.category) === category).length}`).join(', ')}`, holds.unavailable ? 'yes' : 'no']);
  row(['4. Calls made from a read line in arm B: all, not valid', `${made.length}, ${invalid.length} (arguments: ${Object.entries(result.readLineCalls.byArguments).map(([kind, number]) => `${kind} ${number}`).join(', ')}; returned ${result.readLineCalls.returned})`, holds.readLines ? 'yes' : 'no']);
  say(complete ? '' : '\nThe rule cannot be read yet: a cell is not complete.');

  // How arm B used recall, by class.
  say('');
  row(['Class, arm B', 'Runs', 'recall the first call', 'recall called at all', 'never called: first call instead', 'Calls of recall a run']);
  row(['---', '---:', '---:', '---:', '---', '---:']);
  for (const klass of CLASSES) {
    const list = cell(klass, 'B');
    if (list.length === 0) continue;
    const others = list.filter((run) => !run.recall.first).map((run) => run.recall.firstCall === null ? 'no call' : run.recall.firstCall);
    const entry = { class: klass, runs: list.length, first: list.filter((run) => run.recall.first).length, called: list.filter((run) => run.recall.called).length,
      otherFirstCalls: Object.fromEntries([...new Set(others)].map((name) => [name, others.filter((other) => other === name).length])), calls: list.reduce((total, run) => total + run.recall.calls, 0) / list.length };
    result.recall.push(entry);
    row([klass, entry.runs, entry.first, entry.called, Object.entries(entry.otherFirstCalls).map(([name, number]) => `${name} ${number}`).join(', ') || '-', fixed(entry.calls)]);
  }

  // The calls of a run by tool and action, by class and arm.
  const kinds = [...new Set(ofSubject.flatMap((run) => Object.keys(run.calls.by)))].sort();
  say('');
  row(['Class', 'Arm', 'Calls a run', ...kinds, 'refused', 'Requests a run', 'Tokens a run: input, cache read, cache write, output']);
  row(['---', '---', '---:', ...kinds.map(() => '---:'), '---:', '---:', '---']);
  for (const klass of CLASSES) for (const arm of ARMS) {
    const list = cell(klass, arm);
    if (list.length === 0) continue;
    const mean = (get) => list.reduce((total, run) => total + get(run), 0) / list.length;
    const usage = list.filter((run) => run.tokens !== null);
    const tokens = (member) => usage.length === 0 ? 'unavailable' : Math.round(usage.reduce((total, run) => total + run.tokens[member], 0) / usage.length);
    const entry = { class: klass, arm, runs: list.length, calls: mean((run) => run.calls.total), by: Object.fromEntries(kinds.map((kind) => [kind, mean((run) => run.calls.by[kind] === undefined ? 0 : run.calls.by[kind])])), refused: mean((run) => run.calls.refused), requests: mean((run) => run.requests) };
    result.calls.push(entry);
    row([klass, arm, fixed(entry.calls), ...kinds.map((kind) => fixed(entry.by[kind])), fixed(entry.refused), fixed(entry.requests), `${tokens('input')}, ${tokens('cacheRead')}, ${tokens('cacheWrite')}, ${tokens('output')}`]);
  }
  const usage = ofSubject.filter((run) => run.tokens !== null);
  const total = (member) => usage.reduce((sum, run) => sum + run.tokens[member], 0);
  result.totals = { runs: ofSubject.length, runsWithUsage: usage.length, input: total('input'), cacheRead: total('cacheRead'), cacheWrite: total('cacheWrite'), output: total('output'), seconds: Math.round(ofSubject.reduce((sum, run) => sum + run.durationMs, 0) / 1000),
    byStatus: Object.fromEntries(['completed', 'deadline', 'requests', 'failed'].map((status) => [status, ofSubject.filter((run) => run.status === status).length])) };
  say(`\nRuns ${result.totals.runs} (${Object.entries(result.totals.byStatus).map(([status, number]) => `${status} ${number}`).join(', ')}); summed run time ${result.totals.seconds} s; tokens over the ${usage.length} runs that reported usage: input ${result.totals.input}, cache read ${result.totals.cacheRead}, cache write ${result.totals.cacheWrite}, output ${result.totals.output}.`);
  say(`\nThe rule for this model: ${!complete ? 'not readable' : Object.values(holds).every((held) => held) ? 'every line holds' : `fails line ${Object.entries(holds).filter(([, held]) => !held).map(([name]) => name).join(', ')}`}.`);
}
const rules = Object.values(summary.subjects).map((subject) => subject.rule);
summary.verdict = rules.length < SUBJECTS.length || rules.some((rule) => !rule.complete) ? 'not readable' : rules.every((rule) => Object.values(rule.holds).every((held) => held)) ? 'switch on' : 'hold';
say(`\n**The rule yields: ${summary.verdict}.**`);
say(`\nInstrument alarms: ${alarms.length === 0 ? 'none' : ''}`);
for (const alarm of alarms) say(`- ${alarm}`);
writeFileSync(join(HERE, `${batch}-summary.json`), `${JSON.stringify(summary, null, 1)}\n`);
console.log(lines.join('\n'));
