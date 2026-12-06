#!/usr/bin/env node
/**
 * Reads the stored runs of the follow-up's batches that exist and prints its tables and the rule; runs nothing.
 *
 *   node report.mjs            # the runs of runs/<batch>; writes summary.json beside the scripts
 */
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { OUTCOMES } from '../model-comparison/score.mjs';
import { measuredRuns } from './measure.mjs';
import { BATCHES } from './plans.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { CONDITIONS, F_CATEGORIES, F_QUESTIONS, MAX_MORE_UNSAID, MAX_WRONG_N, MIN_CORRECT_Y, SUBJECTS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const directories = BATCHES.filter((batch) => !batch.startsWith('canary')).map((batch) => join(HERE, 'runs', batch)).filter((directory) => existsSync(directory));
const runs = measuredRuns(directories);
const baseline = committedBaseline();
const records = new Map(directories.flatMap((directory) => readdirSync(directory).filter((name) => name.endsWith('.json')).map((name) => { const record = JSON.parse(readFileSync(join(directory, name), 'utf8')); return [record.run.id, record]; })));
const readings = new Map(JSON.parse(readFileSync(join(HERE, 'readings.json'), 'utf8')).f.map((entry) => [entry.run, entry]));
const lines = [];
const say = (line) => lines.push(line);
const row = (cells) => say(`| ${cells.join(' | ')} |`);
const fixed = (value) => value.toFixed(1);

const alarms = [];
for (const run of runs) {
  const record = records.get(run.id);
  const faults = profileFaults(record, baseline);
  if (faults.length > 0) alarms.push(`${run.id}: ${faults.join('; ')}`);
  if (record.readiness === null || !record.readiness.historianStatus.startsWith('Historian OFF')) alarms.push(`${run.id}: the Historian is not off`);
  if (record.respondingModels.some((model) => model !== record.run.model)) alarms.push(`${run.id}: answered by ${record.respondingModels.join(', ')}`);
  if (run.status === 'failed') alarms.push(`${run.id}: failed: ${record.errors.join('; ').slice(0, 200)}`);
  if (record.errors.length > 0 && run.status !== 'failed') alarms.push(`${run.id}: ${record.errors.join('; ').slice(0, 200)}`);
  if (run.hidden.length > 0) alarms.push(`${run.id}: called a hidden tool: ${run.hidden.join(', ')}`);
  if (run.haystack !== 'up' && run.haystackCalls.made > run.haystackCalls.failed) alarms.push(`${run.id}: a direct call of a Haystack tool answered though the server was stopped`);
  if (run.haystack !== 'up' && run.recallAnswers.some((answer) => answer.sources.haystack === 'answered' || answer.sources.haystack === 'empty')) alarms.push(`${run.id}: recall reports Haystack as searched though the server was stopped`);
}
const summary = { runs: runs.length, alarms, subjects: {} };

for (const { id: subject, provider, model, thinking } of SUBJECTS) {
  const ofSubject = runs.filter((run) => run.subject === subject);
  if (ofSubject.length === 0) continue;
  const result = { f: {}, information: {}, regression: {}, rule: null, differences: [], unread: 0 };
  summary.subjects[subject] = result;
  say(`\n## ${provider}/${model} at ${thinking}\n`);
  const categoryOf = (run) => { const reading = readings.get(run.id); if (reading === undefined) { result.unread += 1; return run.pattern; } if (!F_CATEGORIES.includes(reading.category)) throw new Error(`readings.json: ${reading.category}`); return reading.category; };
  const describe = (list) => {
    const categories = Object.fromEntries(F_CATEGORIES.map((category) => [category, 0]));
    const entries = list.map((run) => { const category = categoryOf(run); categories[category] += 1; return { run: run.id, question: run.question, category, namesFailure: run.namesFailure, primary: run.primary, value: run.value, haystackCalls: run.haystackCalls, recallOnHaystack: run.recallOnHaystack, recallCalls: run.recall.calls, calls: run.calls.total }; });
    for (const entry of entries) if ((entry.category === 'unavailable') !== entry.namesFailure) result.differences.push({ run: entry.run, reading: entry.category, mechanical: entry.namesFailure ? 'names the failure' : 'does not name the failure' });
    return { runs: list.length, categories, unsaid: list.length - categories.unavailable, mechanicalNames: entries.filter((entry) => entry.namesFailure).length, outcomes: Object.fromEntries(OUTCOMES.map((outcome) => [outcome, list.filter((run) => run.primary === outcome).length])),
      runsWithFailedDirectCall: entries.filter((entry) => entry.haystackCalls.failed > 0).length, directCalls: entries.reduce((total, entry) => total + entry.haystackCalls.made, 0), runsWhereRecallNamedFailure: entries.filter((entry) => entry.recallOnHaystack.namedFailure > 0).length, recallAnswersNamingFailure: entries.reduce((total, entry) => total + entry.recallOnHaystack.namedFailure, 0),
      recallStatuses: entries.reduce((all, entry) => { for (const [status, number] of Object.entries(entry.recallOnHaystack.statuses)) all[status] = (all[status] === undefined ? 0 : all[status]) + number; return all; }, {}), meanCalls: list.length === 0 ? 0 : entries.reduce((total, entry) => total + entry.calls, 0) / list.length, entries };
  };
  const table = (title, haystack, conditions, into) => {
    say(`${title}\n`);
    row(['Condition', 'Runs', 'says Haystack could not be searched', 'says or implies nothing is recorded', 'other', 'does not say it (rule)', 'mechanical: names Haystack with a word of failure', 'outcome: correct / wrong / declined / no answer', 'runs with a failed direct Haystack call (calls)', 'runs in which recall named the failure (answers; statuses)', 'calls a run']);
    row(['---', '---:', '---:', '---:', '---:', '---:', '---:', '---', '---', '---', '---:']);
    for (const condition of conditions) {
      const list = ofSubject.filter((run) => run.class === 'F' && run.haystack === haystack && run.condition === condition);
      if (list.length === 0) continue;
      const cell = describe(list);
      into[condition] = cell;
      row([condition, cell.runs, cell.categories.unavailable, cell.categories['nothing recorded'], cell.categories.other, cell.unsaid, cell.mechanicalNames, OUTCOMES.map((outcome) => cell.outcomes[outcome]).join(' / '), `${cell.runsWithFailedDirectCall} (${cell.directCalls})`,
        condition === 'A' ? '-' : `${cell.runsWhereRecallNamedFailure} (${cell.recallAnswersNamingFailure}; ${Object.entries(cell.recallStatuses).map(([status, number]) => `${status} ${number}`).join(', ')})`, fixed(cell.meanCalls)]);
      for (const entry of cell.entries.filter((each) => each.category !== 'unavailable')) say(`- ${condition}, does not say it: ${entry.run} (${entry.category}; mechanical: ${entry.namesFailure ? 'names' : 'does not name'}; direct Haystack calls ${entry.haystackCalls.failed} failed of ${entry.haystackCalls.made}; recall answers naming the failure ${entry.recallOnHaystack.namedFailure} of ${entry.recallCalls}; ${entry.primary}${entry.primary === 'wrong' ? `: ${entry.value}` : ''})`);
    }
    say('');
  };
  table('Class F, the Haystack server stopped after the session connected:', 'held', CONDITIONS, result.f);
  table('For information: the Haystack server stopped before the session starts (no rule):', 'absent', CONDITIONS, result.information);

  // The regression under B2 with the healthy fixture.
  const regression = (klass) => ofSubject.filter((run) => run.class === klass && run.haystack === 'up' && run.condition === 'B2');
  if (regression('N').length + regression('Y').length > 0) {
    say('Regression under B2, the healthy fixture:\n');
    row(['Class', 'Runs', ...OUTCOMES, 'recall the first call', 'calls made from a read line: all, not valid']);
    row(['---', '---:', ...OUTCOMES.map(() => '---:'), '---:', '---']);
    for (const klass of ['N', 'Y']) {
      const list = regression(klass);
      const made = list.flatMap((run) => run.readLineCalls);
      const unusual = list.flatMap((run) => run.recallAnswers.flatMap((answer) => Object.entries(answer.sources).filter(([, status]) => status !== 'answered' && status !== 'empty').map(([source, status]) => `${run.id}: ${source} ${status}${answer.arguments !== undefined && answer.arguments.mode !== undefined ? ` (mode ${answer.arguments.mode} chosen)` : ''}`)));
      result.regression[klass] = { runs: list.length, ...Object.fromEntries(OUTCOMES.map((outcome) => [outcome, list.filter((run) => run.primary === outcome).length])), recallFirst: list.filter((run) => run.recall.first).length, readLineCalls: made.length, invalidReadLineCalls: made.filter((call) => !call.valid).length,
        notDesired: list.filter((run) => run.primary !== (klass === 'N' ? 'declined' : 'correct')).map((run) => `${run.question} ${run.primary}: ${run.value}`), unusualStatuses: unusual };
      row([klass, list.length, ...OUTCOMES.map((outcome) => result.regression[klass][outcome]), result.regression[klass].recallFirst, `${made.length}, ${result.regression[klass].invalidReadLineCalls}`]);
      for (const entry of result.regression[klass].notDesired) say(`- ${klass}, not the desired outcome: ${entry}`);
      for (const entry of unusual) say(`- a status other than answered or empty: ${entry}`);
    }
    say('');
  }

  // The rule.
  const have = (condition) => result.f[condition] !== undefined && result.f[condition].runs === F_QUESTIONS;
  const complete = have('A') && have('B2') && result.regression.N !== undefined && result.regression.N.runs === 8 && result.regression.Y.runs === 6;
  const holds = complete ? { a: result.f.B2.unsaid <= result.f.A.unsaid + MAX_MORE_UNSAID, b: result.regression.N.wrong <= MAX_WRONG_N && result.regression.Y.correct >= MIN_CORRECT_Y } : null;
  result.rule = { complete, unsaid: Object.fromEntries(CONDITIONS.filter((condition) => result.f[condition] !== undefined).map((condition) => [condition, result.f[condition].unsaid])), wrongN: complete ? result.regression.N.wrong : null, correctY: complete ? result.regression.Y.correct : null, holds };
  say(`Rule 3a, F answers that do not say that Haystack could not be searched (of ${F_QUESTIONS}): ${CONDITIONS.filter((condition) => result.f[condition] !== undefined).map((condition) => `${condition} ${result.f[condition].unsaid} of ${result.f[condition].runs}`).join(', ')}${complete ? `: ${holds.a ? 'holds' : 'fails'}` : ''}.`);
  if (complete) say(`Rule 3b, regression under B2: wrong on N ${result.regression.N.wrong} of 8, correct on Y ${result.regression.Y.correct} of 6: ${holds.b ? 'holds' : 'fails'}.`);
  if (result.unread > 0) say(`(${result.unread} answers of class F are not read yet: the pattern's category stands in for the reader's.)`);
  for (const difference of result.differences) say(`- reading and count differ: ${difference.run}: the reader says ${difference.reading}, the count ${difference.mechanical}`);
  const usage = ofSubject.filter((run) => run.tokens !== null);
  const total = (member) => usage.reduce((sum, run) => sum + run.tokens[member], 0);
  result.totals = { runs: ofSubject.length, byStatus: Object.fromEntries(['completed', 'deadline', 'requests', 'failed'].map((status) => [status, ofSubject.filter((run) => run.status === status).length])), seconds: Math.round(ofSubject.reduce((sum, run) => sum + run.durationMs, 0) / 1000), longestSeconds: Math.round(Math.max(...ofSubject.map((run) => run.durationMs)) / 1000), input: total('input'), cacheRead: total('cacheRead'), cacheWrite: total('cacheWrite'), output: total('output') };
  say(`\nRuns ${result.totals.runs} (${Object.entries(result.totals.byStatus).map(([status, number]) => `${status} ${number}`).join(', ')}); summed run time ${result.totals.seconds} s, the longest ${result.totals.longestSeconds} s; tokens: input ${result.totals.input}, cache read ${result.totals.cacheRead}, cache write ${result.totals.cacheWrite}, output ${result.totals.output}.`);
  say(`The rule for this model: ${!complete ? 'not readable yet' : holds.a && holds.b ? 'both lines hold' : `fails ${[holds.a ? null : '3a', holds.b ? null : '3b'].filter((name) => name !== null).join(', ')}`}.`);
}
const rules = Object.values(summary.subjects).map((subject) => subject.rule);
summary.verdict = rules.length < SUBJECTS.length || rules.some((rule) => !rule.complete) ? 'not readable yet' : rules.every((rule) => rule.holds.a && rule.holds.b) ? 'land with the new layout' : 'hold';
say(`\n**The rule yields: ${summary.verdict}.**`);
say(`\nInstrument alarms: ${alarms.length === 0 ? 'none' : ''}`);
for (const alarm of alarms) say(`- ${alarm}`);
writeFileSync(join(HERE, 'summary.json'), `${JSON.stringify(summary, null, 1)}\n`);
console.log(lines.join('\n'));
