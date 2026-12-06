#!/usr/bin/env node
/**
 * Reads the stored runs of a batch and prints its tables and the figures of the rule; runs nothing. Every figure
 * is of the primary coding unless its row says "broad".
 *
 *   node report.mjs BATCH            # the runs of runs/BATCH; writes runs/BATCH-summary.json
 */
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { Random, seedFor } from '../semantic-check/random.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { OUTCOMES, scoredRuns } from './score.mjs';
import { ARMS, BOOTSTRAP_RESAMPLES, GAIN_POINTS, INTERVAL_HIGH, INTERVAL_LOW, NEW_ERROR_POINTS, SEED, SPLITS, SUBJECTS } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const [batch] = process.argv.slice(2);
if (batch === undefined) throw new Error('usage: node report.mjs BATCH');
const directory = join(HERE, 'runs', batch);
const runs = scoredRuns([directory]);
const baseline = committedBaseline();
const records = new Map(readdirSync(directory).filter((name) => name.endsWith('.json')).map((name) => { const record = JSON.parse(readFileSync(join(directory, name), 'utf8')); return [record.run.id, record]; }));
const RECALL = ['Rp', 'Rm'];
/** The reader's notes (amendment 1): the questions that another passage of the session answers as well. */
const READINGS_FILE = join(HERE, 'readings.json');
const ambiguous = new Set(JSON.parse(readFileSync(READINGS_FILE, 'utf8')).ambiguous.map((entry) => entry.question));
const unambiguous = (cell) => cell.filter((run) => !ambiguous.has(run.question));
const points = (share) => 100 * share;
const fixed = (value) => value.toFixed(1);

/** The runs of a cell: one subject, arm, history, split, repetition, and a class or the two recall halves together. */
function cellOf({ subject, arm, history, split, klass, repetition }) {
  const classes = klass === 'R' ? RECALL : [klass];
  return runs.filter((run) => run.subject === subject && run.arm === arm && run.history === history && run.split === split && classes.includes(run.class) && run.id.endsWith(`-${repetition}`));
}
const counted = (cell, coding) => Object.fromEntries(OUTCOMES.map((outcome) => [outcome, cell.filter((run) => run[coding] === outcome).length]));
const byQuestion = (cell) => new Map(cell.map((run) => [run.question, run]));

/** The paired difference of two arms in points of 100, over the questions both arms ran, with its bootstrap interval over the questions. */
function pairedDifference(first, second, hit, name) {
  const left = byQuestion(first);
  const right = byQuestion(second);
  const questions = [...left.keys()].filter((question) => right.has(question)).sort();
  if (questions.length === 0) return null;
  const gains = questions.map((question) => (hit(right.get(question)) ? 1 : 0) - (hit(left.get(question)) ? 1 : 0));
  const mean = (values) => values.reduce((total, value) => total + value, 0) / values.length;
  const random = new Random(seedFor(SEED, `bootstrap ${name}`));
  const resampled = Array.from({ length: BOOTSTRAP_RESAMPLES }, () => mean(Array.from({ length: gains.length }, () => gains[random.below(gains.length)]))).sort((a, b) => a - b);
  const at = (quantile) => resampled[Math.min(resampled.length - 1, Math.floor(quantile * resampled.length))];
  return { questions: questions.length, firstHits: questions.filter((question) => hit(left.get(question))).length, secondHits: questions.filter((question) => hit(right.get(question))).length,
    onlyFirst: questions.filter((question) => hit(left.get(question)) && !hit(right.get(question))), onlySecond: questions.filter((question) => !hit(left.get(question)) && hit(right.get(question))),
    difference: points(mean(gains)), low: points(at(INTERVAL_LOW)), high: points(at(INTERVAL_HIGH)) };
}

const summary = { batch, runs: runs.length, subjects: {} };
const lines = [];
const say = (line) => lines.push(line);
const row = (cells) => say(`| ${cells.join(' | ')} |`);

// Instrument: what must hold of every run before its outcome means anything.
const alarms = [];
for (const run of runs) {
  const faults = profileFaults(records.get(run.id), baseline);
  if (faults.length > 0) alarms.push(`${run.id}: ${faults.join('; ')}`);
  if (run.calls.maxPending > 0 || run.calls.maxUnindexed > 0) alarms.push(`${run.id}: an answer reported pending ${run.calls.maxPending}, unindexed ${run.calls.maxUnindexed}`);
  if (run.calls.otherTool > 0) alarms.push(`${run.id}: ${run.calls.otherTool} calls of a tool that is not declared`);
  if (run.arm === 'A' && run.calls.hybrid > 0 && run.calls.refused === 0) alarms.push(`${run.id}: a hybrid find was answered in arm A`);
  const record = records.get(run.id);
  if (record.respondingModels.some((model) => model !== record.run.model)) alarms.push(`${run.id}: answered by ${record.respondingModels.join(', ')}`);
  if (run.status === 'failed') alarms.push(`${run.id}: failed: ${record.errors.join('; ').slice(0, 200)}`);
}
summary.alarms = alarms;

for (const { id: subject, provider, model, thinking } of SUBJECTS) {
  const ofSubject = runs.filter((run) => run.subject === subject);
  if (ofSubject.length === 0) continue;
  const result = { cells: [], rule: null, calls: [] };
  summary.subjects[subject] = result;
  say(`\n## ${provider}/${model} at ${thinking}\n`);
  row(['History', 'Split', 'Class', 'Arm', 'Runs', ...OUTCOMES, 'correct (broad)']);
  row(['---', '---', '---', '---', '---:', ...OUTCOMES.map(() => '---:'), '---:']);
  for (const history of ['C', 'V']) for (const split of [...SPLITS].reverse()) for (const klass of ['L', 'Rp', 'Rm', 'R', 'N']) for (const [arm, repetition] of [['A', 1], ['B', 1], ['A', 2]]) {
    const cell = cellOf({ subject, arm, history, split, klass, repetition });
    if (cell.length === 0) continue;
    const primary = counted(cell, 'primary');
    const label = repetition === 1 ? arm : `${arm}, second run`;
    result.cells.push({ history, split, class: klass, arm: label, runs: cell.length, ...primary, correctBroad: counted(cell, 'broad').correct });
    row([history, split, klass, label, cell.length, ...OUTCOMES.map((outcome) => primary[outcome]), counted(cell, 'broad').correct]);
  }

  // The rule, on the held-out half in history C; the same figures of the development half and of history V beside it.
  const figures = (history, split) => {
    const of = (klass, arm, repetition) => cellOf({ subject, arm, history, split, klass, repetition });
    const correct = (run) => run.primary === 'correct';
    const wrong = (run) => run.primary === 'wrong';
    const gain = pairedDifference(of('R', 'A', 1), of('R', 'B', 1), correct, `${subject} ${history} ${split} R`);
    const halves = Object.fromEntries(RECALL.map((klass) => [klass, pairedDifference(of(klass, 'A', 1), of(klass, 'B', 1), correct, `${subject} ${history} ${split} ${klass}`)]));
    const lostToB = pairedDifference(of('L', 'A', 1), of('L', 'B', 1), correct, `${subject} ${history} ${split} L B`);
    const lostToSecond = pairedDifference(of('L', 'A', 1), of('L', 'A', 2), correct, `${subject} ${history} ${split} L A2`);
    const errors = pairedDifference(of('N', 'A', 1), of('N', 'B', 1), wrong, `${subject} ${history} ${split} N`);
    // The refined coding: the same figures without the questions that another passage of the session answers as well.
    const refined = {
      gain: pairedDifference(unambiguous(of('R', 'A', 1)), unambiguous(of('R', 'B', 1)), correct, `${subject} ${history} ${split} R refined`),
      lostToB: pairedDifference(unambiguous(of('L', 'A', 1)), unambiguous(of('L', 'B', 1)), correct, `${subject} ${history} ${split} L B refined`),
      lostToSecond: pairedDifference(unambiguous(of('L', 'A', 1)), unambiguous(of('L', 'A', 2)), correct, `${subject} ${history} ${split} L A2 refined`),
    };
    return { history, split, gain, halves, lostToB, lostToSecond, errors, refined };
  };
  const ruled = figures('C', 'held-out');
  const holds = ruled.gain === null || ruled.lostToB === null || ruled.lostToSecond === null || ruled.errors === null ? null : {
    gain: ruled.gain.difference >= GAIN_POINTS && ruled.gain.low > 0,
    noLoss: ruled.lostToB.onlyFirst.length <= ruled.lostToSecond.onlyFirst.length,
    noNewError: ruled.errors.difference <= NEW_ERROR_POINTS,
    upperEndBelowGain: ruled.gain.high < GAIN_POINTS,
  };
  result.rule = { ...ruled, holds };
  result.beside = [figures('C', 'development'), figures('V', 'held-out'), figures('V', 'development')];
  const pair = (figure) => figure === null ? 'not run' : `${figure.firstHits} and ${figure.secondHits} of ${figure.questions}; ${fixed(figure.difference)} points (${fixed(figure.low)} to ${fixed(figure.high)}); only the first ${figure.onlyFirst.length}, only the second ${figure.onlySecond.length}`;
  say('');
  row(['Figure (first against second)', 'History C, held out', 'History C, development', 'History V, held out', 'History V, development']);
  row(['---', '---', '---', '---', '---']);
  const all = [ruled, ...result.beside];
  row(['Rule 1, class R correct: A against B', ...all.map((figure) => pair(figure.gain))]);
  for (const klass of RECALL) row([`of it ${klass}: A against B`, ...all.map((figure) => pair(figure.halves[klass]))]);
  row(['Rule 2, class L correct: A against B', ...all.map((figure) => pair(figure.lostToB))]);
  row(['Rule 2, class L correct: A against its second run', ...all.map((figure) => pair(figure.lostToSecond))]);
  row(['Rule 3, class N wrong: A against B', ...all.map((figure) => pair(figure.errors))]);
  row(['Refined coding, rule 1: A against B', ...all.map((figure) => pair(figure.refined.gain))]);
  row(['Refined coding, rule 2: A against B', ...all.map((figure) => pair(figure.refined.lostToB))]);
  row(['Refined coding, rule 2: A against its second run', ...all.map((figure) => pair(figure.refined.lostToSecond))]);
  say(holds === null ? '\nThe rule cannot be read: a cell of the held-out half in history C was not run.' : `\nRule on the held-out half, history C: gain ${holds.gain ? 'holds' : 'does not hold'}; no loss ${holds.noLoss ? 'holds' : 'does not hold'}; no new error ${holds.noNewError ? 'holds' : 'does not hold'}; the upper end of the interval of rule 1 is ${holds.upperEndBelowGain ? 'below' : 'not below'} ${GAIN_POINTS} points.`);

  // What the runs called, by arm and class, over both splits, per history.
  say('');
  row(['History', 'Class', 'Arm', 'Runs', 'Calls a run', 'list', 'read', 'literal', 'words', 'hybrid', 'refused', 'Runs with a hybrid find', 'Requests a run', 'Tokens a run: input, cache read, output']);
  row(['---', '---', '---', '---:', '---:', '---:', '---:', '---:', '---:', '---:', '---:', '---:', '---:', '---']);
  for (const history of ['C', 'V']) for (const klass of ['L', 'Rp', 'Rm', 'N']) for (const arm of ARMS) {
    // First runs only: the second run of arm A on class L is no cell of its own here.
    const cell = ofSubject.filter((run) => run.history === history && run.class === klass && run.arm === arm && run.id.endsWith('-1'));
    if (cell.length === 0) continue;
    const mean = (get) => cell.reduce((total, run) => total + get(run), 0) / cell.length;
    const withTokens = cell.filter((run) => run.tokens !== null);
    const tokens = (member) => withTokens.length === 0 ? 'unavailable' : Math.round(withTokens.reduce((total, run) => total + run.tokens[member], 0) / withTokens.length);
    const entry = { history, class: klass, arm, runs: cell.length, calls: mean((run) => run.calls.total), list: mean((run) => run.calls.list), read: mean((run) => run.calls.read), literal: mean((run) => run.calls.literal), words: mean((run) => run.calls.words),
      hybrid: mean((run) => run.calls.hybrid), refused: mean((run) => run.calls.refused), runsWithHybrid: cell.filter((run) => run.calls.hybrid > 0).length, requests: mean((run) => run.requests),
      tokens: { input: tokens('input'), cacheRead: tokens('cacheRead'), output: tokens('output'), runsWithUsage: withTokens.length } };
    result.calls.push(entry);
    row([history, klass, arm, cell.length, fixed(entry.calls), fixed(entry.list), fixed(entry.read), fixed(entry.literal), fixed(entry.words), fixed(entry.hybrid), fixed(entry.refused), entry.runsWithHybrid, fixed(entry.requests), `${entry.tokens.input}, ${entry.tokens.cacheRead}, ${entry.tokens.output}`]);
  }
  const usage = ofSubject.filter((run) => run.tokens !== null);
  const total = (member) => usage.reduce((sum, run) => sum + run.tokens[member], 0);
  result.totals = { runs: ofSubject.length, runsWithUsage: usage.length, input: total('input'), cacheRead: total('cacheRead'), cacheWrite: total('cacheWrite'), output: total('output'), seconds: Math.round(ofSubject.reduce((sum, run) => sum + run.durationMs, 0) / 1000),
    byStatus: Object.fromEntries(['completed', 'deadline', 'requests', 'failed'].map((status) => [status, ofSubject.filter((run) => run.status === status).length])) };
  say(`\nRuns ${result.totals.runs} (${Object.entries(result.totals.byStatus).map(([status, count]) => `${status} ${count}`).join(', ')}); summed run time ${result.totals.seconds} s; tokens over the ${usage.length} runs that reported usage: input ${result.totals.input}, cache read ${result.totals.cacheRead}, cache write ${result.totals.cacheWrite}, output ${result.totals.output}.`);
}

const verdicts = Object.values(summary.subjects).map((subject) => subject.rule === null ? null : subject.rule.holds);
summary.verdict = verdicts.length < SUBJECTS.length || verdicts.some((holds) => holds === null) ? 'not readable'
  : verdicts.every((holds) => holds.gain && holds.noLoss && holds.noNewError) ? 'embed'
    : verdicts.every((holds) => holds.upperEndBelowGain) ? 'do not embed' : 'mixed';
say(`\n**The rule yields: ${summary.verdict}.**`);
say(`\nQuestions left out of the refined coding: ${ambiguous.size === 0 ? 'none' : [...ambiguous].sort().join(', ')}.`);
say(`\nInstrument alarms: ${alarms.length === 0 ? 'none' : ''}`);
for (const alarm of alarms) say(`- ${alarm}`);
writeFileSync(join(HERE, 'runs', `${batch}-summary.json`), `${JSON.stringify(summary, null, 1)}\n`);
console.log(lines.join('\n'));
