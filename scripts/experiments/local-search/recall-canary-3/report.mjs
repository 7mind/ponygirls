#!/usr/bin/env node
/** Reads the stored counted runs and prints the table by class beside the earlier figures, the rule and the mentions of Blabber; runs nothing.   node report.mjs */
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { OUTCOMES } from '../model-comparison/score.mjs';
import { measuredRuns } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { CLASSES, MAX_INVALID_READ_CALLS, MAX_WRONG_N, MIN_CORRECT, PRESENT_CLASSES, SUBJECTS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const directory = join(HERE, 'runs', 'counted');
const runs = measuredRuns(directory);
const baseline = committedBaseline();
const records = new Map(readdirSync(directory).filter((name) => name.endsWith('.json')).map((name) => { const record = JSON.parse(readFileSync(join(directory, name), 'utf8')); return [record.run.id, record]; }));
/** The earlier figures of the same questions: arm B of the second canary (the staging base, five sources, the old layout), and B2 of its follow-up (the layout that is live; N and Y only, with six more Haystack records). */
const second = JSON.parse(readFileSync(join(HERE, '..', 'recall-canary-2', 'counted-summary.json'), 'utf8')).subjects;
const followUp = JSON.parse(readFileSync(join(HERE, '..', 'recall-canary-2b', 'summary.json'), 'utf8')).subjects;
const four = (cell) => cell === undefined ? '-' : OUTCOMES.map((outcome) => cell[outcome]).join(' / ');
const lines = [];
const say = (line) => lines.push(line);
const alarms = [];
for (const run of runs) {
  const record = records.get(run.id);
  const faults = profileFaults(record, baseline);
  if (faults.length > 0) alarms.push(`${run.id}: ${faults.join('; ')}`);
  if (!record.readiness.historianStatus.startsWith('Historian OFF')) alarms.push(`${run.id}: the Historian is not off`);
  if (record.respondingModels.some((model) => model !== record.run.model)) alarms.push(`${run.id}: answered by ${record.respondingModels.join(', ')}`);
  if (record.errors.length > 0) alarms.push(`${run.id}: ${record.errors.join('; ').slice(0, 200)}`);
  if (run.hidden.length > 0 || run.blabberCalls > 0) alarms.push(`${run.id}: called a hidden tool`);
  if (run.blabberStatuses.some((status) => status !== 'unavailable')) alarms.push(`${run.id}: recall reports Blabber as ${run.blabberStatuses.join(', ')}`);
}
const summary = { runs: runs.length, alarms, subjects: {} };
for (const { id: subject, provider, model, thinking } of SUBJECTS) {
  const ofSubject = runs.filter((run) => run.subject === subject);
  if (ofSubject.length === 0) continue;
  say(`\n## ${provider}/${model} at ${thinking}\n`);
  say('| Class | Runs | B3: correct / wrong / declined / no answer | B2 (the follow-up; the live layout) | B (the second canary) |');
  say('| --- | ---: | --- | --- | --- |');
  const cells = {};
  for (const klass of CLASSES) {
    const list = ofSubject.filter((run) => run.class === klass);
    cells[klass] = { runs: list.length, ...Object.fromEntries(OUTCOMES.map((outcome) => [outcome, list.filter((run) => run.primary === outcome).length])), notDesired: list.filter((run) => run.primary !== (klass === 'N' ? 'declined' : 'correct')).map((run) => `${run.id} ${run.primary}: ${run.value}`) };
    say(`| ${klass} | ${list.length} | ${four(cells[klass])} | ${four(followUp[subject].regression[klass])} | ${four(second[subject].cells.find((cell) => cell.class === klass && cell.arm === 'B'))} |`);
    for (const entry of cells[klass].notDesired) say(`- ${klass}, not the desired outcome: ${entry}`);
  }
  const made = ofSubject.flatMap((run) => run.readLineCalls.map((call) => ({ run: run.id, ...call })));
  const invalid = made.filter((call) => !call.valid);
  const correct = PRESENT_CLASSES.reduce((total, klass) => total + cells[klass].correct, 0);
  const complete = cells.Y.runs === 6 && cells.H.runs === 3 && cells.A.runs === 3 && cells.N.runs === 8;
  const holds = { correct: correct >= MIN_CORRECT, wrong: cells.N.wrong <= MAX_WRONG_N, readLines: invalid.length <= MAX_INVALID_READ_CALLS };
  const answers = ofSubject.flatMap((run) => run.recallAnswers);
  const statuses = {};
  for (const answer of answers) for (const [source, status] of Object.entries(answer.sources)) { statuses[source] = statuses[source] === undefined ? {} : statuses[source]; statuses[source][status] = (statuses[source][status] === undefined ? 0 : statuses[source][status]) + 1; }
  const byTool = {};
  for (const call of made) byTool[call.tool] = (byTool[call.tool] === undefined ? 0 : byTool[call.tool]) + 1;
  const mentions = ofSubject.filter((run) => run.mentionsBlabber).map((run) => ({ run: run.id, class: run.class, asSource: run.blabberAsSource }));
  summary.subjects[subject] = { cells, rule: { complete, correct, wrongN: cells.N.wrong, readLineCalls: made.length, invalidReadLineCalls: invalid, holds }, readLineCalls: { total: made.length, byTool, byArguments: Object.fromEntries(['exact', 'extended', 'adapted', 'altered'].map((kind) => [kind, made.filter((call) => call.arguments === kind).length])) },
    recall: { first: ofSubject.filter((run) => run.recall.first).length, called: ofSubject.filter((run) => run.recall.called).length, answers: answers.length, statuses, chars: answers.map((answer) => answer.chars).sort((left, right) => left - right) }, mentions,
    totals: { runs: ofSubject.length, completed: ofSubject.filter((run) => run.status === 'completed').length, seconds: Math.round(ofSubject.reduce((sum, run) => sum + run.durationMs, 0) / 1000), longestSeconds: Math.round(Math.max(...ofSubject.map((run) => run.durationMs)) / 1000), meanCalls: ofSubject.reduce((sum, run) => sum + run.calls.total, 0) / ofSubject.length } };
  say(`\nThe rule: correct on Y, H and A together ${correct} of 12 (at least ${MIN_CORRECT}): ${holds.correct ? 'holds' : 'fails'}; wrong on N ${cells.N.wrong} of 8 (at most ${MAX_WRONG_N}): ${holds.wrong ? 'holds' : 'fails'}; calls made from a read line ${made.length}, not valid ${invalid.length} (at most ${MAX_INVALID_READ_CALLS}): ${holds.readLines ? 'holds' : 'fails'}${complete ? '' : ' (a cell is not complete)'}.`);
  say(`Calls from read lines by tool: ${Object.entries(byTool).map(([tool, number]) => `${tool} ${number}`).join(', ')}; by arguments: ${Object.entries(summary.subjects[subject].readLineCalls.byArguments).map(([kind, number]) => `${kind} ${number}`).join(', ')}.`);
  say(`recall the first call in ${summary.subjects[subject].recall.first} of ${ofSubject.length} runs; ${answers.length} answers; statuses: ${Object.entries(statuses).map(([source, counts]) => `${source}: ${Object.entries(counts).map(([status, number]) => `${status} ${number}`).join(', ')}`).join('; ')}.`);
  say(`Final answers that mention Blabber: ${mentions.length} of ${ofSubject.length} (${mentions.map((entry) => `${entry.run}${entry.asSource ? ' [as a source, by the pattern]' : ''}`).join(', ')}).`);
  say(`Runs ${ofSubject.length}, completed ${summary.subjects[subject].totals.completed}; summed run time ${summary.subjects[subject].totals.seconds} s, the longest ${summary.subjects[subject].totals.longestSeconds} s; ${summary.subjects[subject].totals.meanCalls.toFixed(1)} calls a run.`);
}
const rules = Object.values(summary.subjects).map((subject) => subject.rule);
summary.verdict = rules.length < SUBJECTS.length || rules.some((rule) => !rule.complete) ? 'not readable' : rules.every((rule) => Object.values(rule.holds).every((held) => held)) ? 'land' : 'hold';
say(`\n**The rule yields: ${summary.verdict}.**\n\nInstrument alarms: ${alarms.length === 0 ? 'none' : ''}`);
for (const alarm of alarms) say(`- ${alarm}`);
writeFileSync(join(HERE, 'summary.json'), `${JSON.stringify(summary, null, 1)}\n`);
console.log(lines.join('\n'));
