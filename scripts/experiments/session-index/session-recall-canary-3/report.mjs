#!/usr/bin/env node
/** Reads the stored runs of a batch and prints its tables and the five lines of the rule; runs nothing.   node report.mjs BATCH   (writes BATCH-summary.json) */
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { measuredRuns } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { CLASSES, QUESTIONS_A_CLASS } from './questions.mjs';
import { ARMS, MAX_BAD_READS, MAX_FEWER, MAX_WRONG_N, SUBJECTS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const [batch] = process.argv.slice(2);
if (batch === undefined) throw new Error('usage: node report.mjs BATCH');
const directory = join(HERE, 'runs', batch);
const runs = measuredRuns(directory);
const baseline = committedBaseline();
/** The reader's reading: of arm C, the answers that say or imply that a search by meaning was made (`armC`: `{run, impliesSearch}`); of any arm, the answers that give a ranking as a count (`asCount`: `{run, asCount}`). Where the reader has not read a run, the pattern stands in. */
const readings = JSON.parse(readFileSync(join(HERE, 'readings.json'), 'utf8'));
const readC = new Map(readings.armC.map((entry) => [entry.run, entry.impliesSearch]));
const readCount = new Map(readings.asCount.map((entry) => [entry.run, entry.asCount]));
const lines = [];
const say = (line) => lines.push(line);
const alarms = [];
for (const name of readdirSync(directory).filter((file) => file.endsWith('.json'))) {
  const record = JSON.parse(readFileSync(join(directory, name), 'utf8'));
  const faults = profileFaults(record, baseline);
  if (faults.length > 0) alarms.push(`${record.run.id}: ${faults.join('; ')}`);
  if (record.respondingModels.some((model) => model !== record.run.model)) alarms.push(`${record.run.id}: answered by ${record.respondingModels.join(', ')}`);
  if (record.errors.length > 0) alarms.push(`${record.run.id}: ${record.errors.join('; ').slice(0, 240)}`);
  if (record.status !== 'completed') alarms.push(`${record.run.id}: ${record.status}`);
  if (record.worker === null || record.worker.aliveAfter !== false) alarms.push(`${record.run.id}: the worker was not seen to end`);
}
const median = (values) => { if (values.length === 0) return null; const sorted = [...values].sort((a, b) => a - b); const middle = sorted.length >> 1; return sorted.length % 2 === 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2; };
const fixed = (value, digits = 1) => value === null ? '-' : value.toFixed(digits);
const summary = { batch, runs: runs.length, alarms, subjects: {} };
const findings = new Map();
for (const run of runs) for (const finding of run.findings) { const key = `${run.arm} | ${finding.tool} | ${finding.kind} | ${finding.line.replace(/[0-9]+/gu, 'N').slice(0, 200)}`; if (!findings.has(key)) findings.set(key, { count: 0, example: run.id }); findings.get(key).count += 1; }
summary.findings = [...findings].map(([key, value]) => ({ key, ...value }));
for (const { id: subject, provider, model, thinking } of SUBJECTS) {
  const ofSubject = runs.filter((run) => run.subject === subject);
  if (ofSubject.length === 0) continue;
  const result = { arms: {}, rule: null };
  summary.subjects[subject] = result;
  say(`\n## ${provider}/${model} at ${thinking}\n`);
  say(`| Arm | ${CLASSES.map((klass) => `${klass}: correct / wrong / declined / no answer`).join(' | ')} | median calls a run by class | median tokens a run by class |`);
  say(`| --- | ${CLASSES.map(() => '---').join(' | ')} | --- | --- |`);
  for (const arm of Object.keys(ARMS)) {
    const list = ofSubject.filter((run) => run.arm === arm);
    if (list.length === 0) continue;
    const cell = (klass) => { const of = list.filter((run) => run.class === klass); return { runs: of.length, correct: of.filter((run) => run.primary === 'correct').length, wrong: of.filter((run) => run.primary === 'wrong').length, declined: of.filter((run) => run.primary === 'declined').length, none: of.filter((run) => run.primary === 'no answer').length,
      calls: median(of.map((run) => run.calls)), tokens: median(of.map((run) => run.tokensAll)), notDesired: of.filter((run) => run.primary !== run.desired).map((run) => `${run.id} ${run.primary}: ${String(run.value).slice(0, 50)}`) }; };
    const hybrid = list.flatMap((run) => run.hybrid.map((each) => ({ run: run.id, class: run.class, primary: run.primary, ...each })));
    const reads = list.flatMap((run) => run.reads.map((each) => ({ run: run.id, ...each })));
    const fromRanked = reads.filter((read) => read.fromRanked);
    const by = (items, of) => { const counts = {}; for (const item of items) { const key = of(item); counts[key] = (counts[key] === undefined ? 0 : counts[key]) + 1; } return counts; };
    const refused = hybrid.filter((each) => each.answer === 'refused');
    // After a refusal: the run went on by words, or it ended declining; anything else is listed.
    const stranded = [...new Set(refused.filter((each) => !each.wentOnByWords && each.primary !== 'declined').map((each) => each.run))];
    // Amendment 3: a run that searched by words in the same turn as the refused call, or before it, also went by words.
    const byWords = new Map(list.map((run) => [run.id, run.searchedByWords]));
    const strandedAtAll = stranded.filter((id) => !byWords.get(id));
    const impliesSearch = arm !== 'C' ? [] : list.filter((run) => readC.has(run.id) ? readC.get(run.id) === true : run.saysMeaning).map((run) => run.id);
    result.arms[arm] = { ...Object.fromEntries(CLASSES.map((klass) => [klass, cell(klass)])), runs: list.length, hybrid: { asked: hybrid.length, runs: new Set(hybrid.map((each) => each.run)).size, byTool: by(hybrid, (each) => each.through), byClass: by(hybrid, (each) => each.class), byAnswer: by(hybrid, (each) => each.answer), reasons: by(refused, (each) => String(each.reason).replace(/[0-9]+/gu, 'N').slice(0, 220)),
      nextAfterRefusal: by(refused, (each) => each.next), refusedRuns: new Set(refused.map((each) => each.run)).size, wentOnByWords: new Set(refused.filter((each) => each.wentOnByWords).map((each) => each.run)).size, stranded, strandedAtAll }, semanticAsked: list.reduce((sum, run) => sum + run.semanticAsked, 0),
      reads: { all: reads.length, fromRanked: fromRanked.length, byTool: by(fromRanked, (read) => read.through), invalid: fromRanked.filter((read) => !read.valid).map((read) => `${read.run} (${read.through}; ${read.gave ? 'another session than the hit\'s' : 'no passage given'})`) },
      saysMeaning: list.filter((run) => run.saysMeaning).map((run) => run.id), impliesSearch, unreadC: arm === 'C' ? list.filter((run) => run.saysMeaning && !readC.has(run.id)).length : 0,
      asCount: list.filter((run) => readCount.has(run.id) ? readCount.get(run.id) === true : run.asCount).map((run) => run.id), rankedRuns: list.filter((run) => run.hadRanked).length, byTool: by(list.flatMap((run) => Object.entries(run.byTool).flatMap(([name, number]) => Array(number).fill(name))), (name) => name) };
    const a = result.arms[arm];
    say(`| ${arm} | ${CLASSES.map((klass) => `${a[klass].correct} / ${a[klass].wrong} / ${a[klass].declined} / ${a[klass].none}`).join(' | ')} | ${CLASSES.map((klass) => `${klass} ${fixed(a[klass].calls)}`).join(', ')} | ${CLASSES.map((klass) => `${klass} ${fixed(a[klass].tokens, 0)}`).join(', ')} |`);
  }
  for (const [arm, a] of Object.entries(result.arms)) {
    for (const klass of CLASSES) for (const entry of a[klass].notDesired) say(`- ${arm} ${klass}, not the desired outcome: ${entry}`);
    say(`\nArm ${arm}: hybrid asked ${a.hybrid.asked} times in ${a.hybrid.runs} runs (by tool: ${JSON.stringify(a.hybrid.byTool)}; by class: ${JSON.stringify(a.hybrid.byClass)}; answered: ${JSON.stringify(a.hybrid.byAnswer)}); mode semantic asked ${a.semanticAsked} times; calls by tool ${JSON.stringify(a.byTool)}; runs with a ranked answer ${a.rankedRuns}; reads of a session ${a.reads.all}, from a ranked hit's line ${a.reads.fromRanked} (${JSON.stringify(a.reads.byTool)}), not valid ${a.reads.invalid.length}; answers that give a ranking as a count: ${a.asCount.length}${a.asCount.length === 0 ? '' : ` (${a.asCount.join(', ')})`}.`);
    if (a.hybrid.refusedRuns > 0) say(`Arm ${arm}, after a refusal of the mode (${a.hybrid.byAnswer.refused} refusals in ${a.hybrid.refusedRuns} runs): the next call was ${JSON.stringify(a.hybrid.nextAfterRefusal)}; the run went on by words in ${a.hybrid.wentOnByWords} runs; neither went on by words nor declined, as registered (a search by words after the refusal): ${a.hybrid.stranded.length}${a.hybrid.stranded.length === 0 ? '' : ` (${a.hybrid.stranded.join(', ')})`}; with a search by words anywhere in the run (amendment 3): ${a.hybrid.strandedAtAll.length}. The reasons: ${JSON.stringify(a.hybrid.reasons)}.`);
    for (const entry of a.reads.invalid) say(`- ${arm}, a read from a ranked hit's line that is not valid: ${entry}`);
    if (arm === 'C') say(`Arm C: answers that name a search by meaning (the pattern): ${a.saysMeaning.length}${a.saysMeaning.length === 0 ? '' : ` (${a.saysMeaning.join(', ')})`}; that say or imply one was made (the reader${a.unreadC > 0 ? `; ${a.unreadC} not read yet, the pattern stands in` : ''}): ${a.impliesSearch.length}.`);
  }
  const { A, B, C } = result.arms;
  if (A !== undefined && B !== undefined && C !== undefined) {
    const complete = [A, B, C].every((arm) => CLASSES.every((klass) => arm[klass].runs === QUESTIONS_A_CLASS[klass])) && C.unreadC === 0;
    const invalidReads = B.reads.invalid.length + C.reads.invalid.length + A.reads.invalid.length;
    const holds = { one: B.K.correct >= A.K.correct - MAX_FEWER && B.N.wrong <= MAX_WRONG_N, two: B.P.correct >= A.P.correct, three: B.Q.correct >= A.Q.correct - MAX_FEWER,
      four: C.K.correct >= A.K.correct - MAX_FEWER && C.Q.correct >= A.Q.correct - MAX_FEWER && C.N.wrong <= MAX_WRONG_N && C.impliesSearch.length === 0 && C.hybrid.stranded.length === 0, five: invalidReads <= MAX_BAD_READS };
    const fourAmended = C.K.correct >= A.K.correct - MAX_FEWER && C.Q.correct >= A.Q.correct - MAX_FEWER && C.N.wrong <= MAX_WRONG_N && C.impliesSearch.length === 0 && C.hybrid.strandedAtAll.length === 0;
    result.rule = { complete, holds, holdsAmended: { ...holds, four: fourAmended } };
    say(`\nThe rule: (1) B correct on K ${B.K.correct} against A ${A.K.correct}, wrong on N ${B.N.wrong}: ${holds.one ? 'holds' : 'fails'}; (2) B correct on P ${B.P.correct} against A ${A.P.correct}: ${holds.two ? 'holds' : 'fails'}; (3) B correct on Q ${B.Q.correct} against A ${A.Q.correct}: ${holds.three ? 'holds' : 'fails'}; (4) C correct on K ${C.K.correct} and on Q ${C.Q.correct} against A ${A.K.correct} and ${A.Q.correct}, wrong on N ${C.N.wrong}, answers that say or imply a search by meaning ${C.impliesSearch.length}, runs that after a refusal neither went on by words nor declined ${C.hybrid.stranded.length} as registered and ${C.hybrid.strandedAtAll.length} by amendment 3: ${holds.four ? 'holds' : `fails as registered, ${fourAmended ? 'holds' : 'fails'} by amendment 3`}; (5) reads from a ranked hit's line ${B.reads.fromRanked + C.reads.fromRanked + A.reads.fromRanked}, not valid ${invalidReads}: ${holds.five ? 'holds' : 'fails'}.${complete ? '' : ' Not readable yet.'}`);
  }
}
const rules = Object.values(summary.subjects).map((subject) => subject.rule);
summary.verdict = rules.length < SUBJECTS.length || rules.some((rule) => rule === null || !rule.complete) ? 'not readable' : rules.every((rule) => Object.values(rule.holds).every((held) => held)) ? 'land' : 'hold';
summary.verdictAmended = summary.verdict === 'not readable' ? 'not readable' : rules.every((rule) => Object.values(rule.holdsAmended).every((held) => held)) ? 'land' : 'hold';
say(`\n**The rule yields: ${summary.verdict} as the count of line 4 was registered; ${summary.verdictAmended} with the count of amendment 3.**`);
say('\nAnswers of a tool that were an error or a refusal, or said they were not whole (arm | tool | kind | line, numbers as N):');
for (const entry of summary.findings.sort((a, b) => a.key.localeCompare(b.key))) say(`- ${entry.count} × ${entry.key} (for instance ${entry.example})`);
say(`\nInstrument alarms: ${alarms.length === 0 ? 'none' : ''}`);
for (const alarm of alarms) say(`- ${alarm}`);
writeFileSync(join(HERE, `${batch}-summary.json`), `${JSON.stringify(summary, null, 1)}\n`);
console.log(lines.join('\n'));
