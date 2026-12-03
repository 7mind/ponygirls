// The deciding run for spawn_agent alone (README, amendment 9; the user's decision Q364): main's text, run twice
// (arms A and A2), against the last shorter text (arm S).
// Usage: node decide-spawn.mjs DIR             reads DIR/<subject>-<A|A2|S> (run directories or .jsonl.gz) and decides
//        node decide-spawn.mjs --rates RESULTS  the rule's error rates, simulated from the kept runs of main's text
import { readdirSync } from 'node:fs';
import { join } from 'node:path';
import { loadRuns } from './analyze.mjs';
import { gradeRun } from './grade.mjs';
import { SCENARIOS } from './scenarios.mjs';

export const SPAWN_SCENARIOS = ['spawn-gated-writer', 'spawn-reader-advisory-panel', 'spawn-writer-prepared-worktree', 'spawn-writer-nested-repo'];
export const SUBJECTS = ['fable', 'sonnet', 'haiku', 'deepseek', 'sol', 'luna'];
export const SESSIONS = 36;
/** A reading fails when a one-sided Fisher exact test puts arm S on the worse side of the two runs of main's text with a probability below this. */
export const ALPHA = 0.01;

const INVALID_JSON = 'Invalid arguments for tool';
const scenarioOf = id => SCENARIOS.find(scenario => scenario.id === id);
/** One run: whether it is good, and whether a call's arguments were not valid JSON. */
export function gradeSpawn(run) {
  return { good: gradeRun(scenarioOf(run.scenario), run.calls).good, invalidJson: run.calls.some(call => call.result !== null && call.result !== undefined && String(call.result.text ?? '').startsWith(INVALID_JSON)) };
}

const logFactorials = [0];
const logFactorial = n => { while (logFactorials.length <= n) logFactorials.push(logFactorials.at(-1) + Math.log(logFactorials.length)); return logFactorials[n]; };
const logChoose = (n, k) => logFactorial(n) - logFactorial(k) - logFactorial(n - k);
/**
 * One-sided Fisher exact test: the probability that, of all `hits + otherHits` sessions with the fault among
 * `n + otherN`, at least `hits` fall into the `n` of the candidate when the fault is spread by chance alone.
 */
export function fisherAtLeast(hits, n, otherHits, otherN) {
  const total = n + otherN, marked = hits + otherHits; let p = 0;
  for (let k = hits; k <= Math.min(n, marked); k++) if (marked - k <= otherN) p += Math.exp(logChoose(marked, k) + logChoose(total - marked, n - k) - logChoose(total, n));
  return Math.min(1, p);
}

/**
 * The readings of one subject. `cells[arm][scenario]` is `{ n, good, invalidJson }` for the arms A, A2 and S. Per
 * scenario and over the four: arm S must not have fewer good sessions, nor more sessions with arguments that are
 * not valid JSON, than the two runs of main's text together, beyond what chance gives with probability ALPHA.
 */
export function readings(cells) {
  const out = [];
  const add = (reading, pick) => {
    const s = pick('S'), a = pick('A'), a2 = pick('A2'); const base = { n: a.n + a2.n, good: a.good + a2.good, invalidJson: a.invalidJson + a2.invalidJson };
    const fewerGood = fisherAtLeast(s.n - s.good, s.n, base.n - base.good, base.n), moreInvalid = fisherAtLeast(s.invalidJson, s.n, base.invalidJson, base.n);
    out.push({ reading, kind: 'good sessions', candidate: `${s.good}/${s.n}`, baseline: `${a.good}+${a2.good}/${base.n}`, p: fewerGood, holds: fewerGood >= ALPHA });
    out.push({ reading, kind: 'invalid JSON', candidate: `${s.invalidJson}/${s.n}`, baseline: `${a.invalidJson}+${a2.invalidJson}/${base.n}`, p: moreInvalid, holds: moreInvalid >= ALPHA });
  };
  for (const scenario of SPAWN_SCENARIOS) add(scenario, arm => cells[arm][scenario]);
  add('all four', arm => SPAWN_SCENARIOS.reduce((sum, scenario) => ({ n: sum.n + cells[arm][scenario].n, good: sum.good + cells[arm][scenario].good, invalidJson: sum.invalidJson + cells[arm][scenario].invalidJson }), { n: 0, good: 0, invalidJson: 0 }));
  return out;
}

/** The shorter text is adopted only if every reading of every subject holds. */
export function decide(bySubject) {
  const failed = Object.entries(bySubject).flatMap(([subject, cells]) => readings(cells).filter(item => !item.holds).map(item => `${subject}, ${item.reading}, ${item.kind}: ${item.candidate} against ${item.baseline} (p ${item.p.toFixed(4)})`));
  return { adopt: failed.length === 0, failed };
}

// A fixed generator (mulberry32), so that the printed rates can be printed again.
let seed = 20261203; const random = () => { seed = (seed + 0x6D2B79F5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
const binomial = (n, p) => { let count = 0; for (let index = 0; index < n; index++) if (random() < p) count++; return count; };

/** What main's text of spawn_agent gave per subject and scenario in the kept runs: arms A of every batch and the arms F. */
export function baselineRates(results) {
  const tally = {};
  for (const batch of readdirSync(results)) for (const file of readdirSync(join(results, batch)).filter(name => /^[a-z]+-(A|F)[^.]*\.jsonl\.gz$/.test(name))) {
    const subject = file.split('-')[0]; if (!SUBJECTS.includes(subject)) continue;
    for (const run of loadRuns(join(results, batch, file)).filter(item => item.status === 'completed' && SPAWN_SCENARIOS.includes(item.scenario))) {
      const cell = ((tally[subject] ??= {})[run.scenario] ??= { good: 0, invalidJson: 0, n: 0 }); const grade = gradeSpawn(run); cell.n++; if (grade.good) cell.good++; if (grade.invalidJson) cell.invalidJson++;
    }
  }
  return tally;
}

/** One cell of SESSIONS sessions: each is good, or has invalid JSON (and is not good), or is otherwise not good. */
function drawCell(rate) {
  const cell = { n: SESSIONS, good: 0, invalidJson: 0 };
  for (let index = 0; index < SESSIONS; index++) { const u = random(); if (u < rate.good) cell.good++; else if (u < rate.good + rate.invalidJson) cell.invalidJson++; }
  return cell;
}

/** How often the rule fails, per subject and as a whole, when arm S is drawn with the rates `shift(subject, scenario, rate)`. */
export function failureRate(rates, shift, replicates) {
  let whole = 0; const perSubject = Object.fromEntries(SUBJECTS.map(subject => [subject, 0]));
  for (let replicate = 0; replicate < replicates; replicate++) {
    let any = false;
    for (const subject of SUBJECTS) {
      const cells = { A: {}, A2: {}, S: {} };
      for (const scenario of SPAWN_SCENARIOS) { const rate = rates[subject][scenario]; cells.A[scenario] = drawCell(rate); cells.A2[scenario] = drawCell(rate); cells.S[scenario] = drawCell(shift(subject, scenario, rate)); }
      if (readings(cells).some(item => !item.holds)) { perSubject[subject]++; any = true; }
    }
    if (any) whole++;
  }
  return { whole: whole / replicates, perSubject: Object.fromEntries(Object.entries(perSubject).map(([subject, count]) => [subject, count / replicates])) };
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const args = process.argv.slice(2);
  if (args[0] === '--rates') {
    const tally = baselineRates(args[1]);
    // A fault that the few kept sessions of a cell never showed is given half a session, so that no rate is exactly 0 or 1.
    const rates = Object.fromEntries(SUBJECTS.map(subject => [subject, Object.fromEntries(SPAWN_SCENARIOS.map(scenario => { const cell = tally[subject][scenario]; const invalidJson = cell.invalidJson / cell.n; return [scenario, { good: Math.min((cell.good + 0.5) / (cell.n + 1), 1 - invalidJson), invalidJson }]; }))]));
    console.log('Main\'s text in the kept runs, good sessions (and sessions with invalid JSON) of those run, per scenario in the order ' + SPAWN_SCENARIOS.join(', ') + ':');
    for (const subject of SUBJECTS) console.log(`  ${subject}: ${SPAWN_SCENARIOS.map(scenario => `${tally[subject][scenario].good} (${tally[subject][scenario].invalidJson}) of ${tally[subject][scenario].n}`).join('; ')}`);
    const N = Number(process.env.REPLICATES ?? 4000); const percent = value => `${(value * 100).toFixed(0)}%`;
    const panel = (subject, scenario) => subject === 'sonnet' && scenario === 'spawn-reader-advisory-panel';
    const same = failureRate(rates, (_s, _c, rate) => rate, N);
    const seen = failureRate(rates, (s, c, rate) => panel(s, c) ? { good: 0.5, invalidJson: 0.5 } : rate, N);
    const half = failureRate(rates, (s, c, rate) => panel(s, c) ? { good: 0.75, invalidJson: 0.25 } : rate, N);
    const broad = failureRate(rates, (_s, _c, rate) => ({ good: Math.max(0, rate.good - 0.1), invalidJson: rate.invalidJson }), N);
    let oneCell = 0, oneJson = 0;
    for (const subject of SUBJECTS) for (const cell of SPAWN_SCENARIOS) {
      oneCell += failureRate(rates, (s, c, rate) => s === subject && c === cell ? { good: Math.max(0, rate.good - 0.3), invalidJson: rate.invalidJson } : rate, Math.round(N / 8)).perSubject[subject];
      oneJson += failureRate(rates, (s, c, rate) => s === subject && c === cell ? { good: Math.max(0, rate.good - 0.25), invalidJson: Math.min(1, rate.invalidJson + 0.25) } : rate, Math.round(N / 8)).perSubject[subject];
    }
    console.log(`ALPHA ${ALPHA}, ${SESSIONS} sessions per scenario and arm, ${N} replicates:`);
    console.log(`  an unchanged text fails: ${percent(same.whole)} (per subject ${SUBJECTS.map(subject => `${subject} ${percent(same.perSubject[subject])}`).join(', ')})`);
    console.log(`  the fault seen (sonnet, the panel scenario, invalid JSON in half of the sessions) is caught: ${percent(seen.perSubject.sonnet)}; in a quarter of the sessions: ${percent(half.perSubject.sonnet)}`);
    console.log(`  invalid JSON in a quarter of the sessions of one scenario of one subject, averaged over the 24 places: ${percent(oneJson / 24)}`);
    console.log(`  30 points fewer good sessions in one scenario of one subject, averaged over the 24 places: ${percent(oneCell / 24)}`);
    console.log(`  10 points fewer good sessions everywhere: ${percent(broad.whole)}`);
  } else {
    const dir = args[0]; if (dir === undefined) throw new Error('Usage: node decide-spawn.mjs DIR | --rates RESULTS');
    // The runs of an arm: its label, and what was run again after provider failures beside it (<label>-more...).
    const sources = label => readdirSync(dir).filter(name => { const bare = name.replace(/\.jsonl\.gz$/, ''); return (bare === label || bare.startsWith(`${label}-more`)) && !name.endsWith('.log'); }).map(name => join(dir, name));
    const bySubject = {};
    for (const subject of SUBJECTS) {
      const cells = {}; const notes = [];
      for (const arm of ['A', 'A2', 'S']) {
        const runs = sources(`${subject}-${arm}`).flatMap(loadRuns);
        if (runs.length === 0) throw new Error(`No runs of ${subject}-${arm} in ${dir}`);
        const done = runs.filter(run => run.status === 'completed').map(run => ({ run, ...gradeSpawn(run) }));
        cells[arm] = Object.fromEntries(SPAWN_SCENARIOS.map(scenario => { const mine = done.filter(item => item.run.scenario === scenario); return [scenario, { n: mine.length, good: mine.filter(item => item.good).length, invalidJson: mine.filter(item => item.invalidJson).length }]; }));
        if (runs.length !== done.length) notes.push(`${arm}: ${runs.length - done.length} failed`);
      }
      bySubject[subject] = cells;
      console.log(`${subject}${notes.length === 0 ? '' : ` (${notes.join(', ')})`}`);
      for (const item of readings(cells)) console.log(`  ${item.reading.padEnd(30)} ${item.kind.padEnd(13)} S ${item.candidate.padEnd(6)} A+A2 ${item.baseline.padEnd(9)} p ${item.p.toFixed(3)}${item.holds ? '' : '  FAILS'}`);
    }
    const decision = decide(bySubject);
    console.log(decision.adopt ? '\nDecision: the shorter text is adopted.' : `\nDecision: main's text stays. Failed: ${decision.failed.join('; ')}`);
  }
}
