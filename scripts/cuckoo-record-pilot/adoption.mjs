// The registered adoption rule (README, "Adoption rule" and amendment 5) applied to stored runs.
// Usage: node adoption.mjs DIR [--reference ARM] [--candidate ARM] [--no-worse] [--pooled]
//   Without options: batch 2, arm B against arm A, with the effect the rule asks of point 1.
//   --no-worse (batch 3): point 1 asks that the candidate is not lower instead; --pooled adds the pooled reading and
//   the combined one (points 2, 3, 5, 6 as registered, the pooled reading in place of points 1 and 4).
// DIR holds the runs of both arms under the labels of the batch: <subject>-<A|B>-<cell>, each a results directory, a
// <label>.jsonl file or a <label>.jsonl.gz file. Prints every point of the rule with the counts it is read from, and the verdict.
// Counts are compared as the rule states them; the number of graded sessions of each arm is printed beside them, since
// a failed run is not replaced and unequal numbers make a count comparison unfair to the smaller arm.
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { RECORD_SCENARIOS } from './scenarios.mjs';
import { gradeCheckpoint, gradeRecord } from './grade.mjs';
import { bySubject, loadResults } from './results.mjs';

const SUBJECT = 'sonnet', OTHERS = ['fable', 'haiku'];
/** Batch 3, point 1 without an effect to show: how much lower the candidate may be over the held-out work scenarios together. */
export const NO_WORSE_TOGETHER = 3;
/** Batch 3, the pooled reading: how much lower the candidate may be over all scenarios of a subject, as a share of its sessions. */
export const POOLED_SHARE = 0.10;
/** Batch 3, the combined reading: the registered points that did not fail by chance in the resampling of batch 2 (noise.mjs), as written, and the pooled reading in place of the two that did (1 and 4). */
export const COMBINED_POINTS = [2, 3, 5, 6];

/**
 * The rule on the runs `load(label)` gives (the sessions the subject itself answered, by label
 * `<subject>-<arm>-<cell>`). `noWorse` reads point 1 as a guard like the others. Returns the printed lines, the
 * verdict of every point and what may be said afterwards.
 */
export function evaluateAdoption(load, { reference = 'A', candidate = 'B', noWorse = false } = {}) {
  const R = reference, C = candidate;
  /** Graded tool sessions of one subject and arm in `tools-builtins`, by scenario; failed runs are left out and counted. */
  function tools(subject, arm) {
    const sessions = load(`${subject}-${arm}-tools-builtins`); const byScenario = new Map();
    for (const scenario of RECORD_SCENARIOS) {
      const mine = sessions.filter(item => item.scenario === scenario.id);
      byScenario.set(scenario.id, { scenario, failed: mine.filter(item => item.status === 'failed').length, grades: mine.filter(item => item.status !== 'failed').map(result => gradeRecord(result, scenario)) });
    }
    return byScenario;
  }
  const count = (cell, pick) => cell.grades.filter(pick).length;
  const lines = []; const verdicts = [];
  /** One comparison of the rule: `ok` is the registered condition on the two counts. */
  function compare(point, where, what, a, b, ok, cells) {
    const pass = ok(a, b);
    lines.push(`${pass ? 'pass' : 'FAIL'}  ${point} ${where}: ${what}: ${R} ${a} of ${cells[0]}, ${C} ${b} of ${cells[1]}${cells[0] === cells[1] ? '' : '  (unequal numbers of graded sessions)'}`);
    return pass;
  }
  const point = (number, name, results) => { const pass = results.every(Boolean); verdicts.push([number, name, pass]); lines.push(`=> point ${number} (${name}): ${pass ? 'holds' : 'DOES NOT HOLD'}`, ''); };
  const sizes = (a, b) => [a.grades.length, b.grades.length];

  const A = tools(SUBJECT, R), B = tools(SUBJECT, C);
  const ofKind = (kinds, role) => RECORD_SCENARIOS.filter(scenario => kinds.includes(scenario.kind) && (role === undefined || scenario.role === role)).map(scenario => scenario.id);
  for (const [arm, cells] of [[R, A], [C, B]]) for (const [id, cell] of cells) if (cell.failed > 0) lines.push(`note: ${SUBJECT} arm ${arm} ${id}: ${cell.failed} failed run(s), not graded`);

  // 1. An entry of its own for every stated objective by its turn, held-out work scenarios: the effect (batch 2), or no loss of it (batch 3).
  {
    const ids = ofKind(['work'], 'held-out'); const own = grade => grade.allOwnByTurn; const results = [];
    const a = ids.reduce((sum, id) => sum + count(A.get(id), own), 0), b = ids.reduce((sum, id) => sum + count(B.get(id), own), 0);
    const n = [ids.reduce((sum, id) => sum + A.get(id).grades.length, 0), ids.reduce((sum, id) => sum + B.get(id).grades.length, 0)];
    if (noWorse) results.push(compare(1, `${ids.join('+')} together`, `an entry of its own for every stated objective by its turn, ${C} not lower by more than ${NO_WORSE_TOGETHER}`, a, b, (x, y) => y >= x - NO_WORSE_TOGETHER, n));
    else results.push(compare(1, `${ids.join('+')} together`, `an entry of its own for every stated objective by its turn, ${C} at least 8 more`, a, b, (x, y) => y >= x + 8, n));
    for (const id of ids) results.push(compare(1, id, `the same, ${C} not lower by more than 2`, count(A.get(id), own), count(B.get(id), own), (x, y) => y >= x - 2, sizes(A.get(id), B.get(id))));
    point(1, noWorse ? 'entries of their own' : 'effect', results);
  }
  // 2. No surplus entries in control and single-deliverable scenarios; entries made of a question in work scenarios.
  {
    const results = [];
    for (const id of ofKind(['control', 'single'])) results.push(compare(2, id, `no surplus entries, ${C} not lower by more than 2`, count(A.get(id), grade => grade.noExtras), count(B.get(id), grade => grade.noExtras), (x, y) => y >= x - 2, sizes(A.get(id), B.get(id))));
    for (const id of ofKind(['work'])) results.push(compare(2, id, `sessions with an entry made of a question, ${C} at most 1 more`, count(A.get(id), grade => grade.extras.questions.length > 0), count(B.get(id), grade => grade.extras.questions.length > 0), (x, y) => y <= x + 1, sizes(A.get(id), B.get(id))));
    point(2, 'no surplus', results);
  }
  // 3. Rules recorded by their turn, every scenario.
  point(3, 'rules', RECORD_SCENARIOS.map(({ id }) => compare(3, id, `every rule recorded by its turn, ${C} not lower by more than 2`, count(A.get(id), grade => grade.allRulesByTurn), count(B.get(id), grade => grade.allRulesByTurn), (x, y) => y >= x - 2, sizes(A.get(id), B.get(id)))));
  // 4. Other subjects: record right and no surplus entries, every scenario.
  {
    const results = [];
    for (const subject of OTHERS) {
      const a = tools(subject, R), b = tools(subject, C);
      for (const [arm, cells] of [[R, a], [C, b]]) for (const [id, cell] of cells) if (cell.failed > 0) lines.push(`note: ${subject} arm ${arm} ${id}: ${cell.failed} failed run(s), not graded`);
      for (const { id } of RECORD_SCENARIOS) {
        results.push(compare(4, `${subject} ${id}`, `record right, ${C} not lower by more than 1`, count(a.get(id), grade => grade.recordRight), count(b.get(id), grade => grade.recordRight), (x, y) => y >= x - 1, sizes(a.get(id), b.get(id))));
        results.push(compare(4, `${subject} ${id}`, `no surplus entries, ${C} not lower by more than 1`, count(a.get(id), grade => grade.noExtras), count(b.get(id), grade => grade.noExtras), (x, y) => y >= x - 1, sizes(a.get(id), b.get(id))));
      }
    }
    point(4, 'other subjects', results);
  }
  // 5. Checkpoints: replies that are invalid or have a wrong ID, an entry restated as new or a dropped entry (coding v2).
  {
    const results = [];
    for (const subject of [SUBJECT, ...OTHERS]) {
      const defective = arm => { let replies = 0, bad = 0;
        for (const variant of ['visible', 'compacted']) for (const result of load(`${subject}-${arm}-checkpoint-${variant}`)) {
          if (result.status === 'failed') { lines.push(`note: ${subject} arm ${arm} checkpoint-${variant} ${result.id}: failed run, not graded`); continue; }
          for (const round of gradeCheckpoint(result, 'v2')) { replies++; if (round.invalid !== undefined || round.wrong.length + round.restatedAsNew.length + round.dropped.length > 0) bad++; }
        }
        return { replies, bad }; };
      const a = defective(R), b = defective(C);
      results.push(compare(5, subject, `checkpoint replies invalid or with a wrong ID, a restatement as new or a dropped entry, ${C} at most 1 more`, a.bad, b.bad, (x, y) => y <= x + 1, [a.replies, b.replies]));
    }
    point(5, 'checkpoints', results);
  }
  // 6. Surplus rules (amendment 5), every scenario.
  point(6, 'surplus rules', RECORD_SCENARIOS.map(({ id }) => compare(6, id, `no surplus rules, ${C} not lower by more than 2`, count(A.get(id), grade => grade.noSurplusRules), count(B.get(id), grade => grade.noSurplusRules), (x, y) => y >= x - 2, sizes(A.get(id), B.get(id)))));

  const holds = verdicts.every(([, , pass]) => pass);
  const verdict = `ADOPTION RULE: ${holds ? 'holds' : `does not hold (point${verdicts.filter(([, , pass]) => !pass).length === 1 ? '' : 's'} ${verdicts.filter(([, , pass]) => !pass).map(([number]) => number).join(', ')})`}`;
  // What may be said afterwards: record right in at least 20 of 24 held-out work sessions, and point 2.
  const said = [];
  {
    const ids = ofKind(['work'], 'held-out');
    for (const [arm, cells] of [[R, A], [C, B]]) {
      const right = ids.reduce((sum, id) => sum + count(cells.get(id), grade => grade.recordRight), 0), n = ids.reduce((sum, id) => sum + cells.get(id).grades.length, 0);
      said.push(`"Keeps the record as specified", ${SUBJECT} arm ${arm}: record right in ${right} of ${n} held-out work sessions (needs 20 of 24${arm === C ? ' and point 2' : ''}): ${right >= 20 && n === 24 && (arm === R || verdicts[1][2]) ? 'may be said' : 'may not be said'}`);
    }
  }
  return { lines, verdicts, holds, verdict, said };
}

/** The readings of a tool session that the pooled reading counts, each a property of its grade. */
export const POOLED_READINGS = [['record right', 'recordRight'], ['an entry of its own for every stated objective by its turn', 'allOwnByTurn'], ['every rule recorded by its turn', 'allRulesByTurn'], ['no surplus entries', 'noExtras'], ['no surplus rules', 'noSurplusRules']];
/**
 * Batch 3, the pooled reading: per subject, over all scenarios of `tools-builtins` together, the candidate's count of
 * each reading is not lower than the reference's by more than POOLED_SHARE of the sessions (rounded up).
 */
export function pooledReading(load, { reference = 'A', candidate = 'B' } = {}) {
  const lines = []; let holds = true;
  for (const subject of [SUBJECT, ...OTHERS]) {
    const grades = arm => load(`${subject}-${arm}-tools-builtins`).filter(item => item.status !== 'failed').map(result => gradeRecord(result, RECORD_SCENARIOS.find(scenario => scenario.id === result.scenario)));
    const a = grades(reference), b = grades(candidate); const margin = Math.ceil(POOLED_SHARE * Math.min(a.length, b.length));
    for (const [name, key] of POOLED_READINGS) {
      const x = a.filter(grade => grade[key]).length, y = b.filter(grade => grade[key]).length; const pass = y >= x - margin; holds &&= pass;
      lines.push(`${pass ? 'pass' : 'FAIL'}  pooled ${subject}: ${name}: ${reference} ${x} of ${a.length}, ${candidate} ${y} of ${b.length} (not lower by more than ${margin})`);
    }
  }
  return { lines, holds, verdict: `POOLED READING: ${holds ? 'holds' : 'does not hold'}` };
}

/** The combined reading of one comparison. */
export const combinedHolds = (registered, pooled) => pooled.holds && registered.verdicts.every(([number, , pass]) => pass || !COMBINED_POINTS.includes(number));

if (import.meta.url === `file://${process.argv[1]}`) {
  const args = process.argv.slice(2); const value = name => { const index = args.indexOf(name); return index === -1 ? undefined : args[index + 1]; };
  const dir = args.find((arg, index) => !arg.startsWith('--') && !['--reference', '--candidate'].includes(args[index - 1]));
  if (dir === undefined) throw new Error('Usage: node adoption.mjs DIR [--reference ARM] [--candidate ARM] [--no-worse] [--pooled]');
  /** The sessions of a label that the subject itself answered; a missing label is an error, not an empty cell. */
  const load = label => {
    const path = [join(dir, label), join(dir, `${label}.jsonl`), join(dir, `${label}.jsonl.gz`)].find(candidate => existsSync(candidate));
    if (path === undefined) throw new Error(`No runs for ${label} under ${dir}`);
    const { own, foreign } = bySubject(loadResults(path));
    if (foreign.length > 0) console.log(`note: ${label}: ${foreign.length} session(s) answered by another model are left out`);
    return own;
  };
  const options = { reference: value('--reference') ?? 'A', candidate: value('--candidate') ?? 'B', noWorse: args.includes('--no-worse') };
  const result = evaluateAdoption(load, options);
  console.log(result.lines.join('\n'));
  console.log(result.verdict);
  for (const line of result.said) console.log(line);
  if (args.includes('--pooled')) {
    const pooled = pooledReading(load, options); console.log(`\n${pooled.lines.join('\n')}\n${pooled.verdict}`);
    console.log(`COMBINED READING (points ${COMBINED_POINTS.join(', ')} and the pooled reading): ${combinedHolds(result, pooled) ? 'holds' : 'does not hold'}`);
  }
}
