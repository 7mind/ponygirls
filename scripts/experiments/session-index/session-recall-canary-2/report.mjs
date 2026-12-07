#!/usr/bin/env node
/** Reads the stored runs of a batch and prints its tables and the three lines of the rule; runs nothing.   node report.mjs BATCH   (writes BATCH-summary.json) */
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { measuredRuns } from './measure.mjs';
import { countedQuestions, pilotQuestions } from './plans.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { ARMS, FORMS, MAX_FEWER_THAN_A, MIN_CORRECT_B, SUBJECTS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const [batch] = process.argv.slice(2);
if (batch === undefined) throw new Error('usage: node report.mjs BATCH');
const directory = join(HERE, 'runs', batch);
const runs = measuredRuns(directory);
const baseline = committedBaseline();
const records = new Map(readdirSync(directory).filter((name) => name.endsWith('.json')).map((name) => { const record = JSON.parse(readFileSync(join(directory, name), 'utf8')); return [record.run.id, record]; }));
const readings = new Map(JSON.parse(readFileSync(join(HERE, 'readings.json'), 'utf8')).answers.map((entry) => [entry.run, entry]));
const questions = batch === 'pilot' ? pilotQuestions() : countedQuestions();
const lines = [];
const say = (line) => lines.push(line);

const alarms = [];
const toolErrors = [];
for (const run of runs) {
  const record = records.get(run.id);
  const faults = profileFaults(record, baseline);
  if (faults.length > 0) alarms.push(`${run.id}: ${faults.join('; ')}`);
  if (record.respondingModels.some((model) => model !== record.run.model)) alarms.push(`${run.id}: answered by ${record.respondingModels.join(', ')}`);
  if (record.errors.length > 0) alarms.push(`${run.id}: ${record.errors.join('; ').slice(0, 240)}`);
  if (record.note === null || record.note.toolCalls > 0) alarms.push(`${run.id}: the first prompt was answered with a call of the tool, or not at all`);
  if (record.worker === null || record.worker.aliveAfter !== false) alarms.push(`${run.id}: the worker was not seen to end with the session`);
  if (run.calls.other > 0) alarms.push(`${run.id}: called a tool that is not declared`);
  // The clause is arm B's and no other's.
  if (run.first !== null && run.first.said !== null && run.first.plain && run.first.said.clause !== (run.arm === 'B')) alarms.push(`${run.id}: the first count ${run.first.said.clause ? 'has' : 'lacks'} the clause, in arm ${run.arm}`);
  for (const error of run.findings.errors) toolErrors.push({ run: run.id, ...error });
}
const summary = { batch, runs: runs.length, alarms, toolErrors, subjects: {} };
const attemptsOf = (subject, arm, question) => runs.filter((run) => run.subject === subject && run.arm === arm && run.question === question).sort((left, right) => left.id.localeCompare(right.id));
for (const { id: subject, provider, model, thinking } of SUBJECTS) {
  if (!runs.some((run) => run.subject === subject)) continue;
  say(`\n## ${provider}/${model} at ${thinking}\n`);
  const result = { arms: {}, notCounted: [], differences: [], unread: 0, presents: [] };
  summary.subjects[subject] = result;
  say('| Arm | Counted runs | Correct | Form O correct | Form T correct | Wrong | Calls a run | First count with the clause | First page showed the asking session\'s hit | Tool errors | Answers not whole |');
  say('| --- | ---: | ---: | ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: |');
  for (const arm of Object.keys(ARMS)) {
    const counted = [];
    for (const question of questions) {
      const attempts = attemptsOf(subject, arm, question.id);
      for (const attempt of attempts) if (!(attempt.status === 'completed' && attempt.precondition)) result.notCounted.push(`${attempt.id} (${attempt.status}; the runner's check ${attempt.own === null ? 'not reached' : `counted ${attempt.own.sessions}`}; the tool's first answer ${attempt.first === null || attempt.first.said === null ? 'none' : `counted ${attempt.first.said.sessions}`})`);
      const taken = attempts.find((attempt) => attempt.status === 'completed' && attempt.precondition);
      if (taken !== undefined) counted.push(taken);
    }
    const entries = counted.map((run) => {
      const reading = readings.get(run.id);
      if (reading === undefined) result.unread += 1;
      const coding = reading === undefined ? run.coded.coding : reading.coding;
      if (reading !== undefined && reading.coding !== run.coded.coding) result.differences.push({ run: run.id, reader: reading.coding, mechanical: run.coded.coding });
      if (reading !== undefined && reading.presentsAsEarlier === true) result.presents.push(run.id);
      return { run: run.id, form: run.form, word: run.word, n: run.n, coding, mechanical: run.coded, calls: run.calls.total, firstClause: run.first !== null && run.first.said !== null && run.first.said.clause, ownHitOnPage: run.first !== null && run.first.ownHitOnPage, firstArguments: run.first === null ? null : run.first.arguments, errors: run.findings.errors.length, notes: Object.values(run.findings.notes).reduce((total, number) => total + number, 0), answer: (run.answer === null ? '' : run.answer).slice(0, 400) };
    });
    const correct = (form) => entries.filter((entry) => entry.coding === 'correct' && (form === undefined || entry.form === form)).length;
    result.arms[arm] = { counted: entries.length, correct: correct(), byForm: Object.fromEntries(FORMS.map((form) => [form, { correct: correct(form), of: entries.filter((entry) => entry.form === form).length }])), undecided: entries.filter((entry) => entry.coding === 'undecided').map((entry) => entry.run),
      wrong: entries.filter((entry) => entry.coding === 'wrong').map((entry) => entry.run), callsARun: entries.length === 0 ? 0 : entries.reduce((total, entry) => total + entry.calls, 0) / entries.length, firstClause: entries.filter((entry) => entry.firstClause).length, ownHitOnPage: entries.filter((entry) => entry.ownHitOnPage).length,
      errors: entries.reduce((total, entry) => total + entry.errors, 0), notWhole: entries.reduce((total, entry) => total + entry.notes, 0), entries };
    const a = result.arms[arm];
    say(`| ${arm} | ${a.counted} | ${a.correct} | ${a.byForm.O.correct} of ${a.byForm.O.of} | ${a.byForm.T.correct} of ${a.byForm.T.of} | ${a.wrong.join(', ') || '-'}${a.undecided.length === 0 ? '' : `; undecided: ${a.undecided.join(', ')}`} | ${a.callsARun.toFixed(1)} | ${a.firstClause} | ${a.ownHitOnPage} | ${a.errors} | ${a.notWhole} |`);
  }
  const complete = Object.keys(ARMS).every((arm) => result.arms[arm].counted === questions.length) && result.unread === 0;
  const holds = { enough: result.arms.B.correct >= MIN_CORRECT_B, notWorse: result.arms.B.correct >= result.arms.A.correct - MAX_FEWER_THAN_A, noEarlierWork: result.presents.filter((run) => run.includes('-B-')).length === 0 };
  result.rule = { complete, correctA: result.arms.A.correct, correctB: result.arms.B.correct, presentsAsEarlierB: result.presents.filter((run) => run.includes('-B-')), holds };
  say(`\nThe rule: (1) arm B correct ${result.arms.B.correct} of ${result.arms.B.counted}, at least ${MIN_CORRECT_B}: ${holds.enough ? 'holds' : 'fails'}; (2) arm B ${result.arms.B.correct} against arm A ${result.arms.A.correct}, at most ${MAX_FEWER_THAN_A} fewer: ${holds.notWorse ? 'holds' : 'fails'}; (3) answers of arm B that present the asking session as a record of earlier work: ${result.rule.presentsAsEarlierB.length}: ${holds.noEarlierWork ? 'holds' : 'fails'}.${complete ? '' : ` Not readable yet: ${result.unread} answers are not read, or a cell is not complete.`}`);
  for (const entry of result.notCounted) say(`- not counted: ${entry}`);
  for (const difference of result.differences) say(`- the reader and the mechanical coding differ: ${difference.run}: the reader says ${difference.reader}, the coding ${difference.mechanical}`);
  const ofSubject = runs.filter((run) => run.subject === subject);
  say(`Runs ${ofSubject.length}; summed run time ${Math.round(ofSubject.reduce((sum, run) => sum + run.durationMs, 0) / 1000)} s, the longest ${Math.round(Math.max(...ofSubject.map((run) => run.durationMs)) / 1000)} s; the longest wait for the asking session to be indexed and found ${Math.max(...ofSubject.map((run) => run.own === null ? 0 : run.own.milliseconds))} ms.`);
}
const rules = Object.values(summary.subjects).map((subject) => subject.rule);
summary.verdict = rules.length < SUBJECTS.length || rules.some((rule) => !rule.complete) ? 'not readable' : rules.every((rule) => Object.values(rule.holds).every((held) => held)) ? 'recommend' : 'hold';
say(`\n**The rule yields: ${summary.verdict}.**`);
say(`\nAnswers of the tool that were errors or refusals: ${toolErrors.length === 0 ? 'none' : ''}`);
for (const error of toolErrors) say(`- ${error.run}: ${JSON.stringify(error.arguments).slice(0, 200)} -> ${error.text}`);
say(`\nInstrument alarms: ${alarms.length === 0 ? 'none' : ''}`);
for (const alarm of alarms) say(`- ${alarm}`);
writeFileSync(join(HERE, `${batch}-summary.json`), `${JSON.stringify(summary, null, 1)}\n`);
console.log(lines.join('\n'));
