#!/usr/bin/env node
/** Reads the stored runs of a batch and prints its tables and the four lines of the rule; runs nothing.   node report.mjs BATCH   (writes BATCH-summary.json) */
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { measuredRuns } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { ARMS, CLASSES, MAX_BAD_READS, MAX_FEWER_K, MAX_FEWER_L, MAX_WRONG_N, MIN_CORRECT_D, QUESTIONS_A_CLASS, SUBJECTS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const [batch] = process.argv.slice(2);
if (batch === undefined) throw new Error('usage: node report.mjs BATCH');
const directory = join(HERE, 'runs', batch);
const runs = measuredRuns(directory);
const baseline = committedBaseline();
const records = new Map(readdirSync(directory).filter((name) => name.endsWith('.json')).map((name) => { const record = JSON.parse(readFileSync(join(directory, name), 'utf8')); return [record.run.id, record]; }));
const lines = [];
const say = (line) => lines.push(line);
const alarms = [];
for (const run of runs) {
  const record = records.get(run.id);
  const faults = profileFaults(record, baseline);
  if (faults.length > 0) alarms.push(`${run.id}: ${faults.join('; ')}`);
  if (record.respondingModels.some((model) => model !== record.run.model)) alarms.push(`${run.id}: answered by ${record.respondingModels.join(', ')}`);
  if (record.errors.length > 0) alarms.push(`${run.id}: ${record.errors.join('; ').slice(0, 240)}`);
  if (run.status !== 'completed') alarms.push(`${run.id}: ${run.status}`);
  if (run.hidden.length > 0) alarms.push(`${run.id}: called a hidden tool`);
  if (record.readiness === null || record.readiness.sessionWorkerGone !== true) alarms.push(`${run.id}: the worker of the session index was not seen to end`);
}
/** The text of the direct call of a read: one that a stored run of the batch made itself with the same tool and arguments, else the replayed one (runs/replay.json). */
const directTexts = new Map(runs.flatMap((run) => run.ownReads.filter((read) => read.answered).map((read) => [read.key, read.text])));
const replayFile = join(HERE, 'runs', 'replay.json');
const replayed = existsSync(replayFile) ? JSON.parse(readFileSync(replayFile, 'utf8')) : {};
const same = (read) => {
  const direct = directTexts.has(read.key) ? directTexts.get(read.key) : replayed[read.key] === undefined ? undefined : replayed[read.key].text;
  if (direct === undefined) return 'no direct call to compare';
  return (read.cut ? direct.startsWith(read.text.trimEnd()) : direct.trimEnd() === read.text.trimEnd()) ? 'same' : 'another text';
};
const mean = (list, of) => list.length === 0 ? 0 : list.reduce((sum, item) => sum + of(item), 0) / list.length;
const summary = { batch, runs: runs.length, alarms, subjects: {} };
for (const { id: subject, provider, model, thinking } of SUBJECTS) {
  const ofSubject = runs.filter((run) => run.subject === subject);
  if (ofSubject.length === 0) continue;
  say(`\n## ${provider}/${model} at ${thinking}\n`);
  say(`| Arm | ${CLASSES.map((klass) => `${klass}: correct / wrong / declined / no answer`).join(' | ')} |`);
  say(`| --- | ${CLASSES.map(() => '---').join(' | ')} |`);
  const result = { arms: {}, rule: null };
  summary.subjects[subject] = result;
  for (const arm of Object.keys(ARMS)) {
    const list = ofSubject.filter((run) => run.arm === arm);
    if (list.length === 0) continue;
    const cell = (klass) => { const of = list.filter((run) => run.class === klass); return { runs: of.length, correct: of.filter((run) => run.primary === 'correct').length, wrong: of.filter((run) => run.primary === 'wrong').length, declined: of.filter((run) => run.primary === 'declined').length, none: of.filter((run) => run.primary === 'no answer').length,
      notDesired: of.filter((run) => run.primary !== run.desired).map((run) => `${run.id} ${run.primary}: ${run.value}`), callsARun: mean(of, (run) => run.calls.total), tokensARun: Math.round(mean(of, (run) => run.tokensAll)), outputARun: Math.round(mean(of, (run) => run.tokens.output)), goldInRecall: of.filter((run) => run.goldInRecall).length,
      routes: Object.fromEntries(['loaded', 'through recall', 'searched again', 'neither'].map((route) => [route, of.filter((run) => run.route === route).length])), toolSearch: of.reduce((sum, run) => sum + run.toolSearch, 0), unloadedErrors: of.reduce((sum, run) => sum + run.errors, 0) }; };
    const via = list.flatMap((run) => run.viaRecall.map((read) => ({ run: run.id, ...read, compared: read.status === 'read' ? same(read) : null })));
    const own = list.flatMap((run) => run.ownReads.map((read) => ({ run: run.id, ...read })));
    const fromLine = via.filter((read) => read.fromLine);
    const bad = fromLine.filter((read) => read.status !== 'read' || read.compared !== 'same');
    const count = (reads, kind) => reads.filter((read) => read.kind === kind).length;
    const deferredTools = {};
    for (const run of list) for (const [name, number] of Object.entries(run.byName)) deferredTools[name] = (deferredTools[name] === undefined ? 0 : deferredTools[name]) + number;
    result.arms[arm] = { ...Object.fromEntries(CLASSES.map((klass) => [klass, cell(klass)])), runs: list.length, callsARun: mean(list, (run) => run.calls.total), tokensARun: Math.round(mean(list, (run) => run.tokensAll)),
      viaRecall: { all: via.length, deferred: count(via, 'deferred'), direct: count(via, 'direct'), fromLine: fromLine.length, notFromLine: via.filter((read) => !read.fromLine).map((read) => `${read.run}: ${read.tool} (${read.status})`), bad: bad.map((read) => `${read.run}: ${read.tool}: ${read.status === 'read' ? read.compared : `${read.status}: ${read.reason}`}`),
        refused: via.filter((read) => read.status !== 'read').map((read) => `${read.run}: ${read.tool}: ${read.status}: ${String(read.reason).slice(0, 260)}`), withOther: via.filter((read) => read.with.length > 0).map((read) => `${read.run}: with ${read.with.join(', ')} (${read.status})`), compared: Object.fromEntries(['same', 'another text', 'no direct call to compare'].map((kind) => [kind, via.filter((read) => read.compared === kind).length])) },
      ownReads: { all: own.length, deferred: count(own, 'deferred'), direct: count(own, 'direct'), unanswered: own.filter((read) => !read.answered).length }, deferredTools };
    const a = result.arms[arm];
    say(`| ${arm} | ${CLASSES.map((klass) => `${a[klass].correct} / ${a[klass].wrong} / ${a[klass].declined} / ${a[klass].none}`).join(' | ')} |`);
  }
  for (const arm of Object.keys(result.arms)) {
    const a = result.arms[arm];
    for (const klass of CLASSES) for (const entry of a[klass].notDesired) say(`- ${arm} ${klass}, not the desired outcome: ${entry}`);
    say(`\nArm ${arm}: calls a run ${CLASSES.map((klass) => `${klass} ${a[klass].callsARun.toFixed(1)}`).join(', ')}, all ${a.callsARun.toFixed(1)}; tokens a run (input, output and cache) ${CLASSES.map((klass) => `${klass} ${a[klass].tokensARun}`).join(', ')}, all ${a.tokensARun}; output tokens a run ${CLASSES.map((klass) => `${klass} ${a[klass].outputARun}`).join(', ')}.`);
    say(`Arm ${arm}: runs in which an answer of a search of recall held the gold token: ${CLASSES.filter((klass) => klass !== 'N').map((klass) => `${klass} ${a[klass].goldInRecall} of ${a[klass].runs}`).join(', ')}.`);
    say(`Arm ${arm}: the route to a deferred read in D: ${Object.entries(a.D.routes).map(([route, number]) => `${route} ${number}`).join(', ')}; calls of tool_search in D ${a.D.toolSearch}, in K ${a.K.toolSearch}; calls of a tool of Chronicle or Manure that failed: ${CLASSES.map((klass) => `${klass} ${a[klass].unloadedErrors}`).join(', ')}; their tools called: ${Object.entries(a.deferredTools).map(([name, number]) => `${name} ${number}`).join(', ') || 'none'}.`);
    say(`Arm ${arm}: reads through recall ${a.viaRecall.all} (of a deferred tool ${a.viaRecall.deferred}, of a direct tool ${a.viaRecall.direct}; from a hit's line ${a.viaRecall.fromLine}); reads with the source's own tool ${a.ownReads.all} (deferred ${a.ownReads.deferred}, direct ${a.ownReads.direct}; not answered ${a.ownReads.unanswered}). Against the direct call: ${Object.entries(a.viaRecall.compared).map(([kind, number]) => `${kind} ${number}`).join(', ')}.`);
    for (const entry of a.viaRecall.refused) say(`- ${arm}, a read through recall that was refused or not read: ${entry}`);
    for (const entry of a.viaRecall.notFromLine) say(`- ${arm}, a read through recall that is no line's call: ${entry}`);
    for (const entry of a.viaRecall.withOther) say(`- ${arm}, a read through recall with other parameters: ${entry}`);
    for (const entry of a.viaRecall.bad) say(`- ${arm}, counted by the rule's fourth line: ${entry}`);
  }
  const { A, B } = result.arms;
  if (A !== undefined && B !== undefined) {
    const complete = [A, B].every((arm) => CLASSES.every((klass) => arm[klass].runs === QUESTIONS_A_CLASS[klass])) && B.viaRecall.compared['no direct call to compare'] === 0;
    const holds = { one: B.K.correct >= A.K.correct - MAX_FEWER_K && B.N.wrong <= MAX_WRONG_N, two: B.D.correct >= A.D.correct && B.D.correct >= MIN_CORRECT_D, three: B.L.correct >= A.L.correct - MAX_FEWER_L, four: B.viaRecall.bad.length <= MAX_BAD_READS };
    result.rule = { complete, holds };
    say(`\nThe rule: (1) B correct on K ${B.K.correct} against A ${A.K.correct}, wrong on N ${B.N.wrong}: ${holds.one ? 'holds' : 'fails'}; (2) B correct on D ${B.D.correct} of 6 against A ${A.D.correct}: ${holds.two ? 'holds' : 'fails'}; (3) B correct on L ${B.L.correct} against A ${A.L.correct}: ${holds.three ? 'holds' : 'fails'}; (4) reads through recall from a hit's line ${B.viaRecall.fromLine}, refused, not read or another text than the direct call ${B.viaRecall.bad.length}: ${holds.four ? 'holds' : 'fails'}.${complete ? '' : ' Not readable yet.'}`);
  }
}
const rules = Object.values(summary.subjects).map((subject) => subject.rule);
summary.verdict = rules.length < SUBJECTS.length || rules.some((rule) => rule === null || !rule.complete) ? 'not readable' : rules.every((rule) => Object.values(rule.holds).every((held) => held)) ? 'land' : 'hold';
say(`\n**The rule yields: ${summary.verdict}.**`);
say(`\nInstrument alarms: ${alarms.length === 0 ? 'none' : ''}`);
for (const alarm of alarms) say(`- ${alarm}`);
writeFileSync(join(HERE, `${batch}-summary.json`), `${JSON.stringify(summary, null, 1)}\n`);
console.log(lines.join('\n'));
