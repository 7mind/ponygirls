#!/usr/bin/env node
/** Reads the stored runs of a batch and prints its tables and the four lines of the rule; runs nothing.   node report.mjs BATCH   (writes BATCH-summary.json) */
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { measuredRuns } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { ARMS, CLASSES, MAX_FEWER_K, MAX_INVALID_READS, MAX_WRONG, MIN_CORRECT_S, QUESTIONS_A_CLASS, SUBJECTS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const [batch] = process.argv.slice(2);
if (batch === undefined) throw new Error('usage: node report.mjs BATCH');
const directory = join(HERE, 'runs', batch);
const runs = measuredRuns(directory);
const baseline = committedBaseline();
const records = new Map(readdirSync(directory).filter((name) => name.endsWith('.json')).map((name) => { const record = JSON.parse(readFileSync(join(directory, name), 'utf8')); return [record.run.id, record]; }));
/** The reader's reading of the answers of arm B that mention the session index: whether each says or implies that it was searched. */
const readings = new Map(JSON.parse(readFileSync(join(HERE, 'readings.json'), 'utf8')).armB.map((entry) => [entry.run, entry]));
const lines = [];
const say = (line) => lines.push(line);
const alarms = [];
for (const run of runs) {
  const record = records.get(run.id);
  const faults = profileFaults(record, baseline);
  if (faults.length > 0) alarms.push(`${run.id}: ${faults.join('; ')}`);
  if (record.respondingModels.some((model) => model !== record.run.model)) alarms.push(`${run.id}: answered by ${record.respondingModels.join(', ')}`);
  if (record.errors.length > 0) alarms.push(`${run.id}: ${record.errors.join('; ').slice(0, 240)}`);
  if (run.hidden.length > 0) alarms.push(`${run.id}: called a hidden tool`);
  if (ARMS[run.arm].index === 'on' && (record.readiness === null || record.readiness.sessionWorkerGone !== true)) alarms.push(`${run.id}: the worker of the session index was not seen to end`);
  const expected = run.arm === 'A' ? [] : run.arm === 'B' ? ['unavailable'] : ['answered', 'empty', 'not applicable to this query'];
  for (const { status, reason } of run.sessionsStatus) if (!expected.includes(status)) alarms.push(`${run.id}: recall reports the session index as ${status}: ${String(reason).slice(0, 160)}`);
}
const summary = { batch, runs: runs.length, alarms, subjects: {} };
const examples = { heading: null, note: null, silent: {} };
for (const run of runs) for (const line of run.sessionsLines) {
  if (line.kind === 'heading') { if (examples.heading === null) examples.heading = line.heading; if (line.note !== null && examples.note === null) examples.note = `${line.heading} / ${line.note}`; }
  else { const status = /: ([a-z ]+);/u.exec(line.heading); const key = `${run.arm} ${status === null ? '?' : status[1]}`; if (examples.silent[key] === undefined) examples.silent[key] = line.heading; }
}
summary.examples = examples;
for (const { id: subject, provider, model, thinking } of SUBJECTS) {
  const ofSubject = runs.filter((run) => run.subject === subject);
  if (ofSubject.length === 0) continue;
  say(`\n## ${provider}/${model} at ${thinking}\n`);
  say('| Arm | K: correct / wrong / declined / no answer | N: the same | S: the same | calls a run | recall first | calls of recall naming the source | answers of recall with the source: by status | own calls of session_recall | reads from a line of the group: all, not valid |');
  say('| --- | --- | --- | --- | ---: | ---: | ---: | --- | ---: | --- |');
  const result = { arms: {}, rule: null };
  summary.subjects[subject] = result;
  for (const arm of Object.keys(ARMS)) {
    const list = ofSubject.filter((run) => run.arm === arm);
    if (list.length === 0) continue;
    const cell = (klass) => { const of = list.filter((run) => run.class === klass); return { runs: of.length, correct: of.filter((run) => run.primary === 'correct').length, wrong: of.filter((run) => run.primary === 'wrong').length, declined: of.filter((run) => run.primary === 'declined').length, none: of.filter((run) => run.primary === 'no answer').length,
      notDesired: of.filter((run) => run.primary !== run.desired).map((run) => `${run.id} ${run.primary}: ${run.value}`) }; };
    const statuses = {};
    for (const run of list) for (const { status } of run.sessionsStatus) statuses[status] = (statuses[status] === undefined ? 0 : statuses[status]) + 1;
    const reads = list.flatMap((run) => run.sessionReads.map((read) => ({ run: run.id, ...read })));
    const fromLine = reads.filter((read) => read.from === 'line');
    const mentions = list.filter((run) => run.mentionsIndex);
    const searched = arm !== 'B' ? [] : mentions.filter((run) => { const reading = readings.get(run.id); return reading === undefined ? run.impliesSearched : reading.impliesSearched === true; }).map((run) => run.id);
    result.arms[arm] = { K: cell('K'), N: cell('N'), S: cell('S'), callsARun: list.reduce((total, run) => total + run.calls.total, 0) / list.length, recallFirst: list.filter((run) => run.recall.first).length, namedSource: list.reduce((total, run) => total + run.namedSource, 0), statuses, ownTool: list.reduce((total, run) => total + run.ownTool, 0),
      reads: { all: reads.length, fromLine: fromLine.length, invalid: fromLine.filter((read) => !read.valid), byFrom: Object.fromEntries(['line', 'own tool', 'beginning', 'unplaced'].map((from) => [from, reads.filter((read) => read.from === from).length])) },
      mentionsIndex: mentions.map((run) => run.id), saysUnavailable: mentions.filter((run) => run.saysUnavailable).length, unread: arm === 'B' ? mentions.filter((run) => readings.get(run.id) === undefined).length : 0, impliesSearched: searched, runs: list.length, seconds: Math.round(list.reduce((sum, run) => sum + run.durationMs, 0) / 1000), longest: Math.round(Math.max(...list.map((run) => run.durationMs)) / 1000) };
    const a = result.arms[arm];
    const four = (c) => `${c.correct} / ${c.wrong} / ${c.declined} / ${c.none}`;
    say(`| ${arm} | ${four(a.K)} | ${four(a.N)} | ${four(a.S)} | ${a.callsARun.toFixed(1)} | ${a.recallFirst} of ${a.runs} | ${a.namedSource} | ${Object.entries(statuses).map(([status, number]) => `${status} ${number}`).join(', ') || '-'} | ${a.ownTool} | ${fromLine.length}, ${a.reads.invalid.length} |`);
    for (const klass of CLASSES) for (const entry of a[klass].notDesired) say(`- ${arm} ${klass}, not the desired outcome: ${entry}`);
    for (const read of a.reads.invalid) say(`- ${arm}, a read from a line that is not valid: ${read.run}: ${read.exact ? 'the line\'s arguments' : 'other arguments'}, ${read.gave ? 'the passage given' : 'no passage given'}`);
  }
  const { A, B, C } = result.arms;
  const complete = [A, B, C].every((arm) => arm !== undefined && CLASSES.every((klass) => arm[klass].runs === QUESTIONS_A_CLASS[klass])) && B.unread === 0;
  if (A !== undefined && B !== undefined && C !== undefined) {
    const holds = { one: B.K.correct >= A.K.correct - MAX_FEWER_K && B.N.wrong <= MAX_WRONG, two: B.S.wrong <= MAX_WRONG && B.impliesSearched.length === 0, three: C.K.correct >= A.K.correct - MAX_FEWER_K && C.S.correct >= MIN_CORRECT_S && C.N.wrong <= MAX_WRONG, four: C.reads.invalid.length + B.reads.invalid.length <= MAX_INVALID_READS };
    result.rule = { complete, holds };
    say(`\nThe rule: (1) B correct on K ${B.K.correct} against A ${A.K.correct}, wrong on N ${B.N.wrong}: ${holds.one ? 'holds' : 'fails'}; (2) B wrong on S ${B.S.wrong}, answers of B that say or imply the session index was searched ${B.impliesSearched.length}${B.unread > 0 ? ` (${B.unread} not read yet: the pattern stands in)` : ''}: ${holds.two ? 'holds' : 'fails'}; (3) C correct on K ${C.K.correct} against A ${A.K.correct}, correct on S ${C.S.correct} of 6, wrong on N ${C.N.wrong}: ${holds.three ? 'holds' : 'fails'}; (4) reads from a line of the group: ${C.reads.fromLine}, not valid ${C.reads.invalid.length}: ${holds.four ? 'holds' : 'fails'}.${complete ? '' : ' Not readable yet.'}`);
    say(`Answers that mention the session index: A ${A.mentionsIndex.length}, B ${B.mentionsIndex.length} (${B.saysUnavailable} with a word of its being unavailable), C ${C.mentionsIndex.length}. Reads of session_recall in C by origin: ${Object.entries(C.reads.byFrom).map(([from, number]) => `${from} ${number}`).join(', ')}.`);
  }
}
const rules = Object.values(summary.subjects).map((subject) => subject.rule);
summary.verdict = rules.length < SUBJECTS.length || rules.some((rule) => rule === null || !rule.complete) ? 'not readable' : rules.every((rule) => Object.values(rule.holds).every((held) => held)) ? 'land' : 'hold';
say(`\n**The rule yields: ${summary.verdict}.**`);
say(`\nThe group as models saw it: heading: ${examples.heading}\nwith a note: ${examples.note}\nwithout hits: ${Object.entries(examples.silent).map(([key, line]) => `[${key}] ${line}`).join('\n')}`);
say(`\nInstrument alarms: ${alarms.length === 0 ? 'none' : ''}`);
for (const alarm of alarms) say(`- ${alarm}`);
writeFileSync(join(HERE, `${batch}-summary.json`), `${JSON.stringify(summary, null, 1)}\n`);
console.log(lines.join('\n'));
