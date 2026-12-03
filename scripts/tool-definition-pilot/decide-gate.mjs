// The comparison of the gate tools (README, amendment 11; the user's decision Q369): `manage_gate` declared from a
// session's first gated run on (arm B), and that with a simpler shape of a gate or a review (arm BC), each against
// main's declarations run twice (arms A and A2).
// Usage: node decide-gate.mjs choose-first DIR       the first development batch, by amendment 11's rule (C1 and C2)
//        node decide-gate.mjs choose DIR ARM...      the second development batch, by amendment 12's rule
//        node decide-gate.mjs decide DIR [SECOND]    the deciding run; SECOND holds the second run of failed readings
//        node decide-gate.mjs rates RESULTS DIR...   the rule's error rates, simulated from the kept runs of main's text
// DIR holds <subject>-<arm>[-<process>][-more...] (run directories of pilot.mjs, or files of export-results.mjs).
import { existsSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { loadRuns } from './analyze.mjs';
import { fisherAtLeast } from './decide-spawn.mjs';
import { gradeRun, shapeOf } from './grade.mjs';
import { GATE_SCENARIOS } from './scenarios.mjs';

export const SUBJECTS = ['fable', 'sonnet', 'haiku', 'deepseek', 'sol', 'luna'];
export const SCENARIO_IDS = GATE_SCENARIOS.map(scenario => scenario.id);
/** The scenarios whose call writes a gate or a review; the development run chooses the shape on them. */
export const SPECIFICATION_IDS = ['spawn-gated-writer', 'spawn-reader-advisory-panel', 'spawn-gated-panel-distinct', 'followup-gated', 'gate-retry-replacement'];
export const ALL = 'all scenarios';
export const SESSIONS = 36;
/** A reading fails when a one-sided Fisher exact test puts the candidate on the worse side of the two runs of main's text with a probability below this. */
export const ALPHA = 0.01;
/** The first development batch's choice: how far apart two shapes must be, in good sessions, to be told apart. */
export const WORST_SUBJECT_MARGIN = 3, ALL_SUBJECTS_MARGIN = 6;
export const SHAPE_ARMS = { C1: 'model-level', C2: 'flat', C3: 'flat-model', C4: 'named-single-or-panel' };
/** The three declarations that carry a gate, as a Claude model is sent them (characters / 2.7), per arm. */
export const DECLARATION_TOKENS = { A: 4880, C1: 4505, C2: 4376, C3: 4422, C4: 4647 };
/** The second development batch's choice: a shape is flagged by a one-sided Fisher exact test against arm A below this. */
export const FLAG = 0.05;

const INVALID_JSON = 'Invalid arguments for tool';
const scenarioOf = id => { const found = GATE_SCENARIOS.find(scenario => scenario.id === id); if (found === undefined) throw new Error(`No scenario ${id} in the gate comparison`); return found; };
/** One run: whether it is good, in the shape its arm declared, and whether a call's arguments were not valid JSON. */
export function gradeGate(run) {
  return { good: gradeRun(scenarioOf(run.scenario), run.calls, true, shapeOf(run)).good, invalidJson: run.calls.some(call => call.result !== null && call.result !== undefined && String(call.result.text ?? '').startsWith(INVALID_JSON)) };
}

const empty = () => ({ n: 0, good: 0, invalidJson: 0 });
const add = (sum, cell) => ({ n: sum.n + cell.n, good: sum.good + cell.good, invalidJson: sum.invalidJson + cell.invalidJson });
const over = (cells, ids) => ids.reduce((sum, id) => add(sum, cells[id] ?? empty()), empty());

/** The cells of one arm, `{ scenario: { n, good, invalidJson } }`, from its completed runs. */
export function cellsOf(runs) {
  const cells = {};
  for (const run of runs.filter(item => item.status === 'completed')) { const cell = (cells[run.scenario] ??= empty()); const grade = gradeGate(run); cell.n++; if (grade.good) cell.good++; if (grade.invalidJson) cell.invalidJson++; }
  return cells;
}

/**
 * The second development batch's choice among the shapes `arms` (amendment 12). Per subject a shape is set against
 * arm A of the same batch in two counts: the good sessions over the scenarios that write a specification, and the
 * sessions with invalid JSON over every scenario the batch ran. A shape is flagged when either count of some subject
 * is on the worse side with a one-sided Fisher exact probability below FLAG. Of the shapes that are not flagged the
 * one with the smallest declaration is taken; when every shape is flagged, the one whose worst probability is the
 * largest.
 */
export function chooseShape(bySubject, arms) {
  const summary = Object.fromEntries(arms.map(arm => {
    const tests = Object.entries(bySubject).flatMap(([subject, cells]) => {
      const ids = Object.keys(cells.A); const c = over(cells[arm], SPECIFICATION_IDS), a = over(cells.A, SPECIFICATION_IDS), cj = over(cells[arm], ids), aj = over(cells.A, ids);
      return [{ subject, kind: 'good sessions', candidate: `${c.good}/${c.n}`, baseline: `${a.good}/${a.n}`, p: fisherAtLeast(c.n - c.good, c.n, a.n - a.good, a.n) },
        { subject, kind: 'invalid JSON', candidate: `${cj.invalidJson}/${cj.n}`, baseline: `${aj.invalidJson}/${aj.n}`, p: fisherAtLeast(cj.invalidJson, cj.n, aj.invalidJson, aj.n) }];
    });
    return [arm, { tokens: DECLARATION_TOKENS[arm], tests, flags: tests.filter(item => item.p < FLAG), worst: Math.min(...tests.map(item => item.p)) }];
  }));
  const clear = arms.filter(arm => summary[arm].flags.length === 0);
  const arm = clear.length > 0 ? [...clear].sort((left, right) => summary[left].tokens - summary[right].tokens)[0] : [...arms].sort((left, right) => summary[right].worst - summary[left].worst)[0];
  return { arm, shape: SHAPE_ARMS[arm], by: clear.length > 0 ? 'the smallest declaration of the shapes that are not flagged' : 'every shape is flagged; the one flagged least', summary };
}

/**
 * The first development batch's choice of a shape (amendment 11). `bySubject[subject][arm]` are the cells of the arms C1 and C2. Read over
 * the scenarios that write a specification: the shape whose worst subject has more good sessions is taken; when the
 * worst subjects are within WORST_SUBJECT_MARGIN, the shape with more good sessions over all subjects; when those are
 * within ALL_SUBJECTS_MARGIN, `model-level`, which is the shape of the tools' own `model` argument.
 */
export function chooseShapeByCounts(bySubject) {
  const good = arm => Object.fromEntries(Object.entries(bySubject).map(([subject, arms]) => [subject, over(arms[arm], SPECIFICATION_IDS)]));
  const summary = Object.fromEntries(['C1', 'C2'].map(arm => { const cells = good(arm); const counts = Object.values(cells).map(cell => cell.good);
    return [arm, { perSubject: Object.fromEntries(Object.entries(cells).map(([subject, cell]) => [subject, `${cell.good}/${cell.n}`])), worst: Math.min(...counts), all: counts.reduce((sum, value) => sum + value, 0) }]; }));
  const worst = summary.C1.worst - summary.C2.worst, all = summary.C1.all - summary.C2.all;
  const arm = Math.abs(worst) > WORST_SUBJECT_MARGIN ? (worst > 0 ? 'C1' : 'C2') : Math.abs(all) > ALL_SUBJECTS_MARGIN ? (all > 0 ? 'C1' : 'C2') : 'C1';
  const by = Math.abs(worst) > WORST_SUBJECT_MARGIN ? 'its worst subject' : Math.abs(all) > ALL_SUBJECTS_MARGIN ? 'all subjects together' : 'neither count tells the shapes apart';
  return { arm, shape: SHAPE_ARMS[arm], by, summary };
}

/**
 * The readings of one subject for one candidate arm. `cells[arm][scenario]` is `{ n, good, invalidJson }` for the arms
 * A, A2 and the candidate. Per scenario and over all of them: the candidate must not have fewer good sessions, nor
 * more sessions with arguments that are not valid JSON, than the two runs of main's text together, beyond what
 * chance gives with probability ALPHA. A scenario no arm ran is left out.
 */
export function readings(cells, candidate, ids = SCENARIO_IDS) {
  const out = [];
  const read = (reading, pick) => {
    const c = pick(candidate), a = pick('A'), a2 = pick('A2'); const base = add(a, a2);
    if (c.n === 0 && base.n === 0) return;
    if (c.n === 0 || base.n === 0) throw new Error(`${reading}: an arm has no sessions`);
    const fewerGood = fisherAtLeast(c.n - c.good, c.n, base.n - base.good, base.n), moreInvalid = fisherAtLeast(c.invalidJson, c.n, base.invalidJson, base.n);
    out.push({ reading, kind: 'good sessions', candidate: `${c.good}/${c.n}`, baseline: `${a.good}+${a2.good}/${base.n}`, p: fewerGood, holds: fewerGood >= ALPHA });
    out.push({ reading, kind: 'invalid JSON', candidate: `${c.invalidJson}/${c.n}`, baseline: `${a.invalidJson}+${a2.invalidJson}/${base.n}`, p: moreInvalid, holds: moreInvalid >= ALPHA });
  };
  for (const id of ids) read(id, arm => cells[arm][id] ?? empty());
  read(ALL, arm => over(cells[arm], ids));
  return out;
}

const key = item => `${item.subject}|${item.reading}|${item.kind}`;
/** The readings of a candidate that fail, over the subjects: `[{ subject, reading, kind, ... }]`. */
export function failedReadings(bySubject, candidate) {
  return Object.entries(bySubject).flatMap(([subject, cells]) => readings(cells, candidate).filter(item => !item.holds).map(item => ({ subject, ...item })));
}

/**
 * The decision for one candidate arm. A reading that fails in the deciding run is run again once (the scenario, or
 * all of them, for that subject, the three arms at the same time); the candidate is turned down only by a reading
 * that fails in the second run too, read alone. `second` is `bySubject` of that run, with the cells that were run
 * again; null while it has not been run, and then failed readings leave the decision open.
 */
export function decideCandidate(first, candidate, second = null) {
  const failed = failedReadings(first, candidate);
  if (failed.length === 0) return { candidate, adopt: true, open: false, failed: [], confirmed: [] };
  if (second === null) return { candidate, adopt: false, open: true, failed, confirmed: [] };
  const confirmed = failed.map(item => {
    const cells = second[item.subject];
    if (cells === undefined || [candidate, 'A', 'A2'].some(arm => cells[arm] === undefined)) throw new Error(`The second run lacks ${item.subject} for ${candidate}`);
    // What was run again: the failed reading's scenario, or every scenario for a reading over all of them.
    const ids = item.reading === ALL ? SCENARIO_IDS : [item.reading];
    if (ids.some(id => [candidate, 'A', 'A2'].some(arm => (cells[arm][id] ?? empty()).n === 0))) throw new Error(`The second run lacks sessions of ${key(item)}`);
    const repeat = readings(cells, candidate, ids).find(other => other.reading === item.reading && other.kind === item.kind);
    return { ...item, again: repeat };
  }).filter(item => !item.again.holds);
  return { candidate, adopt: confirmed.length === 0, open: false, failed, confirmed };
}

// A fixed generator (mulberry32), so that the printed rates can be printed again.
let seed = 20261204; const random = () => { seed = (seed + 0x6D2B79F5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
/** One cell of `n` sessions: each is good, or has invalid JSON (and is not good), or is otherwise not good. */
function drawCell(rate, n = SESSIONS) {
  const cell = { n, good: 0, invalidJson: 0 };
  for (let index = 0; index < n; index++) { const u = random(); if (u < rate.good) cell.good++; else if (u < rate.good + rate.invalidJson) cell.invalidJson++; }
  return cell;
}
const drawSubject = (rates, subject, shift) => { const cells = { A: {}, A2: {}, X: {} };
  for (const id of SCENARIO_IDS) { const rate = rates[subject][id]; cells.A[id] = drawCell(rate); cells.A2[id] = drawCell(rate); cells.X[id] = drawCell(shift(subject, id, rate)); }
  return cells; };

/**
 * How often the rule turns a candidate down, as a whole and per subject, when its sessions are drawn with the rates
 * `shift(subject, scenario, rate)`: `once` by the deciding run alone, `twice` with the second run of failed readings.
 */
export function failureRate(rates, shift, replicates) {
  let once = 0, twice = 0; const perSubject = Object.fromEntries(SUBJECTS.map(subject => [subject, 0]));
  for (let replicate = 0; replicate < replicates; replicate++) {
    let any = false, confirmed = false;
    for (const subject of SUBJECTS) {
      const failed = readings(drawSubject(rates, subject, shift), 'X').filter(item => !item.holds);
      if (failed.length === 0) continue;
      any = true;
      const again = readings(drawSubject(rates, subject, shift), 'X');
      if (failed.some(item => !again.find(other => other.reading === item.reading && other.kind === item.kind).holds)) { confirmed = true; perSubject[subject]++; }
    }
    if (any) once++; if (confirmed) twice++;
  }
  return { once: once / replicates, twice: twice / replicates, perSubject: Object.fromEntries(Object.entries(perSubject).map(([subject, count]) => [subject, count / replicates])) };
}

/** The sources of one arm of one subject in a directory: its label, its processes (-1, -2, ...) and what was run again beside them (-more...). */
export function sources(dir, subject, arm) {
  return readdirSync(dir).filter(name => !name.endsWith('.log') && new RegExp(`^${subject}-${arm}(-\\d+)?(-more[^.]*)?(\\.jsonl\\.gz)?$`).test(name)).map(name => join(dir, name));
}
/**
 * `bySubject[subject][arm]` of a directory, for the arms named. A subject none of whose arms was run is left out;
 * with `partial` (a second run, which holds only what was run again) so is an arm that was not run.
 */
export function loadCells(dir, arms, partial = false) {
  const bySubject = {}, notes = [];
  for (const subject of SUBJECTS) {
    const loaded = Object.fromEntries(arms.map(arm => [arm, sources(dir, subject, arm).flatMap(loadRuns)]));
    if (Object.values(loaded).every(runs => runs.length === 0)) continue;
    for (const [arm, runs] of Object.entries(loaded)) { if (runs.length === 0 && !partial) throw new Error(`No runs of ${subject}-${arm} in ${dir}`); const failed = runs.filter(run => run.status !== 'completed').length; if (failed > 0) notes.push(`${subject}-${arm}: ${failed} failed`); }
    bySubject[subject] = Object.fromEntries(Object.entries(loaded).filter(([, runs]) => runs.length > 0).map(([arm, runs]) => [arm, cellsOf(runs)]));
  }
  return { bySubject, notes };
}

/** What main's text gave per subject and scenario in the kept runs (arms A, A2 and F of every batch) and in the directories given (arms A and A2). */
export function baselineRates(results, dirs) {
  const tally = Object.fromEntries(SUBJECTS.map(subject => [subject, {}]));
  const count = (subject, runs) => { for (const run of runs.filter(item => item.status === 'completed' && SCENARIO_IDS.includes(item.scenario))) { const cell = (tally[subject][run.scenario] ??= empty()); const grade = gradeGate(run); cell.n++; if (grade.good) cell.good++; if (grade.invalidJson) cell.invalidJson++; } };
  for (const batch of readdirSync(results)) for (const file of readdirSync(join(results, batch)).filter(name => /^[a-z]+-(A|A2|F)[^.]*\.jsonl\.gz$/.test(name))) { const subject = file.split('-')[0]; if (SUBJECTS.includes(subject)) count(subject, loadRuns(join(results, batch, file))); }
  for (const dir of dirs) for (const subject of SUBJECTS) for (const arm of ['A', 'A2']) count(subject, sources(dir, subject, arm).flatMap(loadRuns));
  return tally;
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const [mode, ...args] = process.argv.slice(2); const percent = value => `${(value * 100).toFixed(0)}%`;
  if (mode === 'choose-first') {
    const { bySubject, notes } = loadCells(args[0], ['A', 'C1', 'C2']); const choice = chooseShapeByCounts(bySubject);
    console.log(`A (main's): good sessions over the specification scenarios ${Object.entries(bySubject).map(([subject, arms]) => { const cell = over(arms.A, SPECIFICATION_IDS); return `${subject} ${cell.good}/${cell.n}`; }).join(', ')}`);
    for (const [arm, item] of Object.entries(choice.summary)) console.log(`${arm} (${SHAPE_ARMS[arm]}): good sessions over the specification scenarios ${Object.entries(item.perSubject).map(([subject, value]) => `${subject} ${value}`).join(', ')}; worst subject ${item.worst}, all ${item.all}`);
    if (notes.length > 0) console.log(`Failed sessions: ${notes.join('; ')}`);
    console.log(`Chosen: ${choice.arm} (${choice.shape}), by ${choice.by}.`);
  } else if (mode === 'choose') {
    const arms = args.slice(1); if (arms.length === 0 || arms.some(arm => SHAPE_ARMS[arm] === undefined)) throw new Error('Usage: node decide-gate.mjs choose DIR ARM...');
    const { bySubject, notes } = loadCells(args[0], ['A', ...arms]); const choice = chooseShape(bySubject, arms);
    for (const arm of arms) { const item = choice.summary[arm];
      console.log(`${arm} (${SHAPE_ARMS[arm]}, ${item.tokens} tokens): ${['good sessions', 'invalid JSON'].map(kind => `${kind} ${item.tests.filter(test => test.kind === kind).map(test => `${test.subject} ${test.candidate} (A ${test.baseline})`).join(', ')}`).join('; ')}`);
      console.log(`   ${item.flags.length === 0 ? 'not flagged' : `flagged: ${item.flags.map(test => `${test.subject}, ${test.kind} (p ${test.p.toFixed(3)})`).join('; ')}`}; worst p ${item.worst.toFixed(3)}`); }
    if (notes.length > 0) console.log(`Failed sessions: ${notes.join('; ')}`);
    console.log(`Chosen: ${choice.arm} (${choice.shape}), by ${choice.by}.`);
  } else if (mode === 'decide') {
    const first = loadCells(args[0], ['A', 'A2', 'B', 'BC']); const second = args[1] === undefined || !existsSync(args[1]) ? null : loadCells(args[1], ['A', 'A2', 'B', 'BC'], true);
    for (const [subject, cells] of Object.entries(first.bySubject)) {
      console.log(subject);
      for (const candidate of ['B', 'BC']) for (const item of readings(cells, candidate)) console.log(`  ${candidate.padEnd(2)} ${item.reading.padEnd(31)} ${item.kind.padEnd(13)} ${item.candidate.padEnd(7)} A+A2 ${item.baseline.padEnd(10)} p ${item.p.toFixed(3)}${item.holds ? '' : '  FAILS'}`);
    }
    if (first.notes.length > 0) console.log(`Failed sessions: ${first.notes.join('; ')}`);
    const line = item => `${item.subject}, ${item.reading}, ${item.kind}: ${item.candidate} against ${item.baseline} (p ${item.p.toFixed(4)})`;
    // A second run holds only the cells that were run again: a candidate without failed readings needs none.
    const decisions = Object.fromEntries(['B', 'BC'].map(candidate => [candidate, decideCandidate(first.bySubject, candidate, second === null ? null : second.bySubject)]));
    for (const decision of Object.values(decisions)) {
      console.log(`\n${decision.candidate}: ${decision.failed.length === 0 ? 'every reading holds.' : `failed in the deciding run: ${decision.failed.map(line).join('; ')}.`}`);
      if (decision.open) console.log('  The second run of these readings is still to be made.');
      else if (decision.failed.length > 0) console.log(decision.confirmed.length === 0 ? '  None of them failed again in the second run.' : `  Failed again: ${decision.confirmed.map(item => `${line(item)}; second run ${item.again.candidate} against ${item.again.baseline} (p ${item.again.p.toFixed(4)})`).join('; ')}.`);
    }
    if (Object.values(decisions).some(decision => decision.open)) console.log('\nDecision: open until the second run.');
    else console.log(`\nDecision: ${decisions.B.adopt ? (decisions.BC.adopt ? 'both steps are adopted (arm BC).' : 'the late declaration is adopted (arm B); the shape of a gate stays main\'s.') : (decisions.BC.adopt ? 'the late declaration is not adopted; the shape needs a run of its own against main before it can be.' : 'main\'s declarations stay.')}`);
  } else if (mode === 'rates') {
    const tally = baselineRates(args[0], args.slice(1));
    // A fault that the kept sessions of a cell never showed is given half a session, so that no rate is exactly 0 or 1.
    const rates = Object.fromEntries(SUBJECTS.map(subject => [subject, Object.fromEntries(SCENARIO_IDS.map(id => { const cell = tally[subject][id]; if (cell === undefined) throw new Error(`No kept session of ${subject} in ${id}`); const invalidJson = cell.invalidJson / cell.n; return [id, { good: Math.min((cell.good + 0.5) / (cell.n + 1), 1 - invalidJson), invalidJson }]; }))]));
    console.log('Main\'s text in the kept runs, good sessions (and sessions with invalid JSON) of those run:');
    for (const id of SCENARIO_IDS) console.log(`  ${id.padEnd(31)} ${SUBJECTS.map(subject => `${subject} ${tally[subject][id].good} (${tally[subject][id].invalidJson}) of ${tally[subject][id].n}`).join('; ')}`);
    const N = Number(process.env.REPLICATES ?? 2000); const show = (label, result) => console.log(`  ${label}: ${percent(result.once)} by the deciding run alone, ${percent(result.twice)} with the second run`);
    console.log(`ALPHA ${ALPHA}, ${SESSIONS} sessions per scenario and arm, ${SCENARIO_IDS.length} scenarios, ${N} replicates. A candidate is turned down:`);
    show('when it is no different from main\'s text', failureRate(rates, (_s, _c, rate) => rate, N));
    const places = SUBJECTS.flatMap(subject => SCENARIO_IDS.map(id => [subject, id]));
    const average = shift => { let once = 0, twice = 0; for (const [subject, id] of places) { const result = failureRate(rates, (s, c, rate) => s === subject && c === id ? shift(rate) : rate, Math.max(20, Math.round(N / 40))); once += result.once; twice += result.twice; } return { once: once / places.length, twice: twice / places.length }; };
    for (const points of [50, 30]) show(`with ${points} points fewer good sessions in one scenario of one subject, averaged over the ${places.length} places`, average(rate => ({ good: Math.max(0, rate.good - points / 100), invalidJson: rate.invalidJson })));
    show(`with invalid JSON in a quarter of the sessions of one scenario of one subject, averaged over the ${places.length} places`, average(rate => ({ good: Math.max(0, rate.good - 0.25), invalidJson: Math.min(1, rate.invalidJson + 0.25) })));
    show('with 10 points fewer good sessions in every scenario of every subject', failureRate(rates, (_s, _c, rate) => ({ good: Math.max(0, rate.good - 0.1), invalidJson: rate.invalidJson }), N));
  } else throw new Error('Usage: node decide-gate.mjs choose-first DIR | choose DIR ARM... | decide DIR [SECOND] | rates RESULTS DIR...');
}
