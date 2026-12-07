#!/usr/bin/env node
/** Reads the stored runs of a batch and prints its tables and the reading; runs nothing.   node report.mjs BATCH   (writes BATCH-summary.json) */
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { measuredRuns } from './measure.mjs';
import { committedBaseline, profileFaults } from './profiles.mjs';
import { ARMS, BLABBER_TOOL, CALL_CLASSES, CLASSES, CLASS_LOSS_POINTS, HALVES, QUESTIONS_A_CLASS, REPEATS, SOURCES, SUBJECTS } from './settings.mjs';
import { bootstrapDifference, median } from './statistics.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const [batch] = process.argv.slice(2);
if (batch === undefined) throw new Error('usage: node report.mjs BATCH');
const directory = join(HERE, 'runs', batch);
const runs = measuredRuns(directory);
const baseline = committedBaseline();
/** The reader's coding of an answer where it differs from the mechanical one: `{ run, primary, why }`. Both are reported; the reading uses the reader's. */
const codings = new Map(JSON.parse(readFileSync(join(HERE, 'readings.json'), 'utf8')).codings.map((entry) => [entry.run, entry]));
for (const run of runs) { run.mechanical = run.primary; if (codings.has(run.id)) run.primary = codings.get(run.id).primary; run.right = run.primary === run.desired; }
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
  if (record.readiness === null || record.readiness.sessionWorkerGone !== true) alarms.push(`${record.run.id}: the worker of the session index was not seen to end`);
  if (record.messages.some((message) => message.role === 'assistant' && message.toolCalls.some((call) => call.name === BLABBER_TOOL && call.arguments.action === 'send'))) alarms.push(`${record.run.id}: sent a message to Blabber, which other runs can find`);
}
const mean = (list, of) => list.length === 0 ? null : list.reduce((sum, item) => sum + of(item), 0) / list.length;
const fixed = (value, digits = 1) => value === null ? '-' : value.toFixed(digits);
const interval = ({ difference, low, high }, digits = 1) => difference === null ? '-' : `${difference >= 0 ? '+' : ''}${difference.toFixed(digits)} [${low.toFixed(digits)}, ${high.toFixed(digits)}]`;
/** B minus A of a value of a run, paired by question, over a list of runs. */
const difference = (list, of, name) => { const byQuestion = new Map(); for (const run of list) { if (!byQuestion.has(run.question)) byQuestion.set(run.question, { A: [], B: [] }); byQuestion.get(run.question)[run.arm].push(of(run)); } return bootstrapDifference(byQuestion, name); };
const points = (run) => run.right ? 100 : 0;
const summary = { batch, runs: runs.length, alarms, codings: [...codings.values()], subjects: {} };
for (const { id: subject, provider, model, thinking } of SUBJECTS) {
  const ofSubject = runs.filter((run) => run.subject === subject);
  if (ofSubject.length === 0) continue;
  const result = { arms: {}, differences: {}, reading: null, fourth: {} };
  summary.subjects[subject] = result;
  say(`\n## ${provider}/${model} at ${thinking}\n`);
  say(`| Arm | ${CLASSES.map((klass) => `${klass} (${QUESTIONS_A_CLASS[klass] * REPEATS})`).join(' | ')} | all | development half | held-out half |`);
  say(`| --- | ${CLASSES.map(() => '---').join(' | ')} | --- | --- | --- |`);
  const three = (list) => `${list.filter((run) => run.primary === 'correct').length} / ${list.filter((run) => run.primary === 'wrong').length} / ${list.filter((run) => run.primary === 'declined').length}${list.some((run) => run.primary === 'no answer') ? ` / ${list.filter((run) => run.primary === 'no answer').length} none` : ''}`;
  for (const arm of Object.keys(ARMS)) {
    const list = ofSubject.filter((run) => run.arm === arm);
    const cell = (of) => ({ runs: of.length, correct: of.filter((run) => run.primary === 'correct').length, wrong: of.filter((run) => run.primary === 'wrong').length, declined: of.filter((run) => run.primary === 'declined').length, none: of.filter((run) => run.primary === 'no answer').length, right: of.filter((run) => run.right).length,
      mechanicalRight: of.filter((run) => run.mechanical === run.desired).length, calls: { median: median(of.map((run) => run.calls)), mean: mean(of, (run) => run.calls) }, tokens: { median: median(of.map((run) => run.tokensAll)), all: mean(of, (run) => run.tokensAll), input: mean(of, (run) => run.tokens.input), cached: mean(of, (run) => run.tokens.cacheRead + run.tokens.cacheWrite), output: mean(of, (run) => run.tokens.output) }, seconds: mean(of, (run) => run.seconds) });
    result.arms[arm] = { all: cell(list), classes: Object.fromEntries(CLASSES.map((klass) => [klass, cell(list.filter((run) => run.class === klass))])), halves: Object.fromEntries(HALVES.map((half) => [half, cell(list.filter((run) => run.half === half))])),
      notRight: list.filter((run) => !run.right).map((run) => `${run.id} ${run.primary}: ${String(run.value).slice(0, 60)}`) };
    say(`| ${arm}: correct / wrong / declined | ${CLASSES.map((klass) => three(list.filter((run) => run.class === klass))).join(' | ')} | right ${result.arms[arm].all.right} of ${list.length} | right ${result.arms[arm].halves.dev.right} of ${result.arms[arm].halves.dev.runs} | right ${result.arms[arm].halves.held.right} of ${result.arms[arm].halves.held.runs} |`);
  }
  const { A, B } = result.arms;
  if (A === undefined || B === undefined || A.all.runs === 0 || B.all.runs === 0) continue;
  const d = result.differences;
  d.right = difference(ofSubject, points, `${subject} right`);
  d.rightByHalf = Object.fromEntries(HALVES.map((half) => [half, difference(ofSubject.filter((run) => run.half === half), points, `${subject} right ${half}`)]));
  d.rightByClass = Object.fromEntries(CLASSES.map((klass) => [klass, difference(ofSubject.filter((run) => run.class === klass), points, `${subject} right ${klass}`)]));
  d.calls = difference(ofSubject, (run) => run.calls, `${subject} calls`);
  d.callsByClass = Object.fromEntries(CLASSES.map((klass) => [klass, difference(ofSubject.filter((run) => run.class === klass), (run) => run.calls, `${subject} calls ${klass}`)]));
  d.tokens = difference(ofSubject, (run) => run.tokensAll, `${subject} tokens`);
  d.output = difference(ofSubject, (run) => run.tokens.output, `${subject} output`);
  d.seconds = difference(ofSubject, (run) => run.seconds, `${subject} seconds`);
  say(`\nRight (the desired outcome: correct, and declined on N), B minus A in points with the 95% interval over questions: all ${interval(d.right)}; development half ${interval(d.rightByHalf.dev)}; held-out half ${interval(d.rightByHalf.held)}; by class ${CLASSES.map((klass) => `${klass} ${interval(d.rightByClass[klass])}`).join(', ')}.`);
  say(`\n| Calls a run: median, mean | ${CLASSES.join(' | ')} | all |\n| --- | ${CLASSES.map(() => '---').join(' | ')} | --- |`);
  for (const arm of ['A', 'B']) say(`| ${arm} | ${CLASSES.map((klass) => `${fixed(result.arms[arm].classes[klass].calls.median)}, ${fixed(result.arms[arm].classes[klass].calls.mean)}`).join(' | ')} | ${fixed(result.arms[arm].all.calls.median)}, ${fixed(result.arms[arm].all.calls.mean)} |`);
  say(`| B minus A of the mean | ${CLASSES.map((klass) => interval(d.callsByClass[klass])).join(' | ')} | ${interval(d.calls)} |`);
  say(`\n| Tokens a run (mean) | input | cached | output | all | seconds |\n| --- | ---: | ---: | ---: | ---: | ---: |`);
  for (const arm of ['A', 'B']) { const t = result.arms[arm].all.tokens; say(`| ${arm} | ${fixed(t.input, 0)} | ${fixed(t.cached, 0)} | ${fixed(t.output, 0)} | ${fixed(t.all, 0)} | ${fixed(result.arms[arm].all.seconds)} |`); }
  say(`| B minus A | | | ${interval(d.output, 0)} | ${interval(d.tokens, 0)} | ${interval(d.seconds)} |`);
  say(`\n| Median a run, A against B | ${CLASSES.join(' | ')} | all |\n| --- | ${CLASSES.map(() => '---').join(' | ')} | --- |`);
  say(`| calls | ${CLASSES.map((klass) => `${fixed(A.classes[klass].calls.median)} / ${fixed(B.classes[klass].calls.median)}`).join(' | ')} | ${fixed(A.all.calls.median)} / ${fixed(B.all.calls.median)} |`);
  say(`| tokens | ${CLASSES.map((klass) => `${fixed(A.classes[klass].tokens.median, 0)} / ${fixed(B.classes[klass].tokens.median, 0)}`).join(' | ')} | ${fixed(A.all.tokens.median, 0)} / ${fixed(B.all.tokens.median, 0)} |`);
  for (const half of HALVES) say(`| ${half}: calls; tokens | ${CLASSES.map((klass) => { const of = (arm) => ofSubject.filter((run) => run.arm === arm && run.class === klass && run.half === half); return `${fixed(median(of('A').map((run) => run.calls)))} / ${fixed(median(of('B').map((run) => run.calls)))}; ${fixed(median(of('A').map((run) => run.tokensAll)), 0)} / ${fixed(median(of('B').map((run) => run.tokensAll)), 0)}`; }).join(' | ')} | ${fixed(result.arms.A.halves[half].calls.median)} / ${fixed(result.arms.B.halves[half].calls.median)}; ${fixed(result.arms.A.halves[half].tokens.median, 0)} / ${fixed(result.arms.B.halves[half].tokens.median, 0)} |`);
  d.callsByHalf = Object.fromEntries(HALVES.map((half) => [half, difference(ofSubject.filter((run) => run.half === half), (run) => run.calls, `${subject} calls ${half}`)]));
  d.tokensByHalf = Object.fromEntries(HALVES.map((half) => [half, difference(ofSubject.filter((run) => run.half === half), (run) => run.tokensAll, `${subject} tokens ${half}`)]));
  d.tokensByClass = Object.fromEntries(CLASSES.map((klass) => [klass, difference(ofSubject.filter((run) => run.class === klass), (run) => run.tokensAll, `${subject} tokens ${klass}`)]));
  say(`B minus A of the mean with the interval: calls, development half ${interval(d.callsByHalf.dev)}, held-out half ${interval(d.callsByHalf.held)}; tokens, development half ${interval(d.tokensByHalf.dev, 0)}, held-out half ${interval(d.tokensByHalf.held, 0)}; tokens by class ${CLASSES.map((klass) => `${klass} ${interval(d.tokensByClass[klass], 0)}`).join(', ')}.`);
  // The class M: how a run got to the second source (amendment 1).
  result.second = {};
  for (const arm of ['A', 'B']) {
    const of = ofSubject.filter((run) => run.arm === arm && run.class === 'M');
    const second = (run) => run.bySource[run.source] === undefined ? 0 : run.bySource[run.source];
    const deferred = of.filter((run) => run.source === 'manure' || run.source === 'chronicle');
    result.second[arm] = { runs: of.length, right: of.filter((run) => run.right).length, secondDeferred: deferred.length, deferredWithToolSearch: deferred.filter((run) => run.toolSearch > 0).length, deferredThroughRecallRead: deferred.filter((run) => run.viaRecall.some((read) => read.kind === 'deferred' && read.status === 'read')).length,
      calledSecondOwnTool: of.filter((run) => second(run) > 0).length, retried: of.filter((run) => second(run) > 1).length, secondCalls: of.reduce((sum, run) => sum + second(run), 0), noSecondSourceCall: of.filter((run) => second(run) === 0 && run.recallSearches + run.recallReads === 0).length };
    const e = result.second[arm];
    say(`Arm ${arm}, class M (${e.runs} runs, ${e.right} right), the way to the second source: its own tool called in ${e.calledSecondOwnTool} runs (${e.secondCalls} calls; more than one call, a retry, in ${e.retried}); of the ${e.secondDeferred} runs whose second source is deferred, tool_search was called in ${e.deferredWithToolSearch} and the read went through recall in ${e.deferredThroughRecallRead}.`);
  }
  say(`Tokens a run by class (all kinds), A then B: ${CLASSES.map((klass) => `${klass} ${fixed(A.classes[klass].tokens.all, 0)} / ${fixed(B.classes[klass].tokens.all, 0)}`).join(', ')}.`);
  if (baseline !== null) { const cell = baseline.cells[`${subject}/B`], other = baseline.cells[`${subject}/A`]; const tools = (c) => Object.values(c.toolBytes).reduce((sum, bytes) => sum + bytes, 0); result.declaration = { recallBytes: cell.recallBytes, firstRequestBytesA: other.systemBytes + tools(other), firstRequestBytesB: cell.systemBytes + tools(cell) };
    say(`The declaration: the definition of recall is ${cell.recallBytes} bytes of the first request (system prompt and tool definitions: ${result.declaration.firstRequestBytesA} bytes in arm A, ${result.declaration.firstRequestBytesB} in arm B).`); }
  // The reading (the brief's point 6).
  const lossClasses = CLASSES.filter((klass) => d.rightByClass[klass].difference !== null && d.rightByClass[klass].difference <= -CLASS_LOSS_POINTS);
  const notLess = d.right.high >= 0 && lossClasses.length === 0;
  const fewerCalls = CALL_CLASSES.every((klass) => B.classes[klass].calls.median < A.classes[klass].calls.median);
  const wrongN = { A: A.classes.N.wrong, B: B.classes.N.wrong };
  const harmful = d.right.high < 0 || (wrongN.B >= 2 && wrongN.B > 2 * wrongN.A);
  const complete = [A, B].every((arm) => CLASSES.every((klass) => arm.classes[klass].runs === QUESTIONS_A_CLASS[klass] * REPEATS));
  result.reading = { complete, notLess, lossClasses, fewerCalls, wrongN, harmful, verdict: harmful ? 'harmful' : notLess && fewerCalls ? 'earns its place' : 'no case shown' };
  say(`\n**The reading: ${result.reading.verdict}${complete ? '' : ' (not all runs are there)'}.** Not less right overall: ${notLess ? 'yes' : 'no'} (${interval(d.right)}; classes that lose ${CLASS_LOSS_POINTS} points or more: ${lossClasses.join(', ') || 'none'}); fewer calls at the median on ${CALL_CLASSES.join(' and ')}: ${fewerCalls ? 'yes' : 'no'} (${CALL_CLASSES.map((klass) => `${klass} ${fixed(A.classes[klass].calls.median)} against ${fixed(B.classes[klass].calls.median)}`).join(', ')}); wrong on N: A ${wrongN.A}, B ${wrongN.B}.`);
  for (const arm of ['A', 'B']) for (const entry of result.arms[arm].notRight) say(`- ${arm}, not the desired outcome: ${entry}`);
  // Decision 4: what arm B used.
  say(`\n| Arm B by class | runs that called recall | searches of recall | reads through recall | calls of a source's own tool | of them reads | calls of tool_search | first call: recall / own tool / tool_search / none | after an empty first answer of recall |\n| --- | --- | ---: | ---: | ---: | ---: | ---: | --- | --- |`);
  const inB = ofSubject.filter((run) => run.arm === 'B');
  const sum = (list, of) => list.reduce((total, item) => total + of(item), 0);
  const row = (name, list) => { const first = (kind) => list.filter((run) => kind === 'own tool' ? run.first.startsWith('own tool') : run.first === kind).length; const after = {}; for (const run of list) if (run.afterEmpty !== null) after[run.afterEmpty] = (after[run.afterEmpty] === undefined ? 0 : after[run.afterEmpty]) + 1;
    const entry = { runs: list.length, calledRecall: list.filter((run) => run.recallSearches + run.recallReads > 0).length, searches: sum(list, (run) => run.recallSearches), readsThroughRecall: sum(list, (run) => run.recallReads), ownCalls: sum(list, (run) => run.ownCalls), ownReads: sum(list, (run) => run.ownReads.length), toolSearch: sum(list, (run) => run.toolSearch),
      first: { recall: first('recall'), own: first('own tool'), toolSearch: first('tool_search'), none: first('answered') }, afterEmpty: after };
    result.fourth[name] = entry;
    say(`| ${name} | ${entry.calledRecall} of ${entry.runs} | ${entry.searches} | ${entry.readsThroughRecall} | ${entry.ownCalls} | ${entry.ownReads} | ${entry.toolSearch} | ${entry.first.recall} / ${entry.first.own} / ${entry.first.toolSearch} / ${entry.first.none} | ${Object.entries(after).map(([kind, number]) => `${kind} ${number}`).join(', ') || '-'} |`); };
  for (const klass of CLASSES) row(klass, inB.filter((run) => run.class === klass));
  row('all', inB);
  const reads = (list) => { const via = list.flatMap((run) => run.viaRecall), own = list.flatMap((run) => run.ownReads); const of = (reads_, kind) => reads_.filter((read) => read.kind === kind).length; return { viaDeferred: of(via, 'deferred'), viaDirect: of(via, 'direct'), viaNotRead: via.filter((read) => read.status !== 'read').length, viaNotALine: via.filter((read) => !read.fromLine).length, ownDeferred: of(own, 'deferred'), ownDirect: of(own, 'direct') }; };
  result.reads = { A: reads(ofSubject.filter((run) => run.arm === 'A')), B: reads(inB) };
  const bySource = (list) => Object.fromEntries(SOURCES.map((source) => [source, sum(list, (run) => run.bySource[source] === undefined ? 0 : run.bySource[source])]));
  result.ownCallsBySource = { A: bySource(ofSubject.filter((run) => run.arm === 'A')), B: bySource(inB) };
  say(`Reads in arm B: through recall of a deferred tool ${result.reads.B.viaDeferred}, of a direct tool ${result.reads.B.viaDirect} (not read ${result.reads.B.viaNotRead}; not a line's call ${result.reads.B.viaNotALine}); with the source's own tool, deferred ${result.reads.B.ownDeferred}, direct ${result.reads.B.ownDirect}. In arm A with the own tool: deferred ${result.reads.A.ownDeferred}, direct ${result.reads.A.ownDirect}.`);
  say(`Calls of the sources' own tools by source, A then B: ${SOURCES.map((source) => `${source} ${result.ownCallsBySource.A[source]} / ${result.ownCallsBySource.B[source]}`).join(', ')}; calls of tool_search: A ${sum(ofSubject.filter((run) => run.arm === 'A'), (run) => run.toolSearch)}, B ${sum(inB, (run) => run.toolSearch)}.`);
  const differing = ofSubject.filter((run) => run.mechanical !== run.primary);
  say(`The reader's coding differs from the mechanical one in ${differing.length} runs${differing.length === 0 ? '' : `: ${differing.map((run) => `${run.id} (${run.mechanical} by the tokens, ${run.primary} by the reader)`).join('; ')}`}. Right by the mechanical coding alone: A ${A.all.mechanicalRight}, B ${B.all.mechanicalRight}.`);
}
say(`\nInstrument alarms: ${alarms.length === 0 ? 'none' : ''}`);
for (const alarm of alarms) say(`- ${alarm}`);
writeFileSync(join(HERE, `${batch}-summary.json`), `${JSON.stringify(summary, null, 1)}\n`);
console.log(lines.join('\n'));
