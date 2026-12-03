// Batch 4: the registered decision rule (README, "Batch 4") applied to stored runs. No model is called.
// Usage: node batch4.mjs DIR   (DIR holds <subject>-<arm>-<cell> as run directories, .jsonl or .jsonl.gz files)
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { combinedHolds, evaluateAdoption, pooledReading } from './adoption.mjs';
import { gradeRecord } from './grade.mjs';
import { gradePerson } from './person.mjs';
import { bySubject, loadResults } from './results.mjs';
import { RECORD_SCENARIOS } from './scenarios.mjs';

const SUBJECTS = ['sonnet', 'fable', 'haiku'], CELLS = ['tools-builtins', 'checkpoint-visible', 'checkpoint-compacted'];
/** The guard for the small subject: how many sessions fewer than arm A, of those graded, arm AF may have on each of its two readings. */
export const SMALL_SUBJECT = 'haiku', GUARD_MARGIN = 7, GUARD_READINGS = [['record right', 'recordRight'], ['an entry of its own for every stated objective by its turn', 'allOwnByTurn']];
const enough = (a, b) => b <= 2 || b * 2 <= a;
/**
 * The registered decision. `combined[arm]`: the combined reading of the arm against A. `unclean[arm][subject]`:
 * `{ all, answers }`, the subject's sessions with a string in the first or second person among all its texts and
 * among the strings of its checkpoint answers. `guard`: `[{ reading, a, b }]` for the small subject, AF against A.
 */
export function decide(combined, unclean, guard) {
  const person = (arm, part) => SUBJECTS.map(subject => ({ subject, a: unclean.A[subject][part], b: unclean[arm][subject][part] })).map(item => ({ ...item, pass: enough(item.a, item.b) }));
  const AF = { combined: combined.AF, person: person('AF', 'all'), guard: guard.map(item => ({ ...item, pass: item.b >= item.a - GUARD_MARGIN })) };
  const AI = { combined: combined.AI, person: person('AI', 'answers') };
  const holds = arm => arm.combined && arm.person.every(item => item.pass) && (arm.guard === undefined || arm.guard.every(item => item.pass));
  return { AF, AI, adopted: holds(AF) ? 'AF' : holds(AI) ? 'AI' : null };
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const [dir] = process.argv.slice(2);
  if (dir === undefined) throw new Error('Usage: node batch4.mjs DIR');
  const notes = new Set();
  /** The sessions of a label that the subject itself answered; a missing label is an error, not an empty cell. */
  const load = label => {
    const path = [join(dir, label), join(dir, `${label}.jsonl`), join(dir, `${label}.jsonl.gz`)].find(candidate => existsSync(candidate));
    if (path === undefined) throw new Error(`No runs for ${label} under ${dir}`);
    const { own, foreign } = bySubject(loadResults(path));
    if (foreign.length > 0) notes.add(`note: ${label}: ${foreign.length} session(s) answered by another model are left out`);
    const failed = own.filter(result => result.status === 'failed').length;
    if (failed > 0) notes.add(`note: ${label}: ${failed} failed run(s), not graded`);
    return own;
  };
  const ARMS = ['AI', 'AF'];
  const people = Object.fromEntries(['A', ...ARMS].map(arm => [arm, Object.fromEntries(SUBJECTS.map(subject => {
    const grades = CELLS.flatMap(cell => load(`${subject}-${arm}-${cell}`)).filter(result => result.status !== 'failed').map(gradePerson);
    return [subject, { graded: grades.length, all: grades.filter(grade => !grade.clean).length, answers: grades.filter(grade => !grade.cleanAnswers).length, edits: grades.filter(grade => !grade.cleanEdits).length,
      strings: grades.reduce((sum, grade) => sum + grade.texts, 0), flagged: grades.reduce((sum, grade) => sum + grade.first.length + grade.second.length, 0) }];
  }))]));
  const read = Object.fromEntries(ARMS.map(arm => { const options = { reference: 'A', candidate: arm, noWorse: true }; const registered = evaluateAdoption(load, options), pooled = pooledReading(load, options);
    return [arm, { registered, pooled, combined: combinedHolds(registered, pooled) }]; }));
  const small = arm => load(`${SMALL_SUBJECT}-${arm}-tools-builtins`).filter(result => result.status !== 'failed').map(result => gradeRecord(result, RECORD_SCENARIOS.find(scenario => scenario.id === result.scenario)));
  const smallA = small('A'), smallAF = small('AF');
  const guard = GUARD_READINGS.map(([reading, key]) => ({ reading, a: smallA.filter(grade => grade[key]).length, b: smallAF.filter(grade => grade[key]).length, of: [smallA.length, smallAF.length] }));
  const decision = decide(Object.fromEntries(ARMS.map(arm => [arm, read[arm].combined])), people, guard);

  console.log('| Arm against A | combined reading | registered points that fail | pooled reading | all six registered points |');
  console.log('|---|---|---|---|---|');
  for (const arm of ARMS) { const { registered, pooled, combined } = read[arm]; const failing = registered.verdicts.filter(([, , pass]) => !pass).map(([number]) => number);
    console.log(`| ${arm} | ${combined ? 'holds' : 'DOES NOT HOLD'} | ${failing.length === 0 ? 'none' : failing.join(', ')} | ${pooled.holds ? 'holds' : 'does not hold'} | ${registered.holds ? 'hold' : 'do not hold'} |`); }
  console.log('\n| Arm | sessions with a string in the first or second person, of those graded: sonnet, fable, haiku | of them in the checkpoint answer | in a record edit | such strings of all strings |');
  console.log('|---|---|---|---|---|');
  for (const arm of ['A', ...ARMS]) console.log(`| ${arm} | ${SUBJECTS.map(subject => `${people[arm][subject].all} of ${people[arm][subject].graded}`).join(', ')} | ${SUBJECTS.map(subject => people[arm][subject].answers).join(', ')} | ${SUBJECTS.map(subject => people[arm][subject].edits).join(', ')} | ${SUBJECTS.reduce((sum, subject) => sum + people[arm][subject].flagged, 0)} of ${SUBJECTS.reduce((sum, subject) => sum + people[arm][subject].strings, 0)} |`);
  const personLine = items => items.map(item => `${item.subject} ${item.a} against ${item.b} (${item.pass ? 'enough' : 'NOT enough'})`).join(', ');
  console.log(`\nAF (the clause in the description and the checkpoint request): the combined reading ${decision.AF.combined ? 'holds' : 'DOES NOT HOLD'}; sessions not clean, A against AF: ${personLine(decision.AF.person)}; guard for ${SMALL_SUBJECT}: ${decision.AF.guard.map(item => `${item.reading} ${item.a} of ${item.of[0]} against ${item.b} of ${item.of[1]} (${item.pass ? 'holds' : 'FAILS'})`).join('; ')}.`);
  console.log(`AI (the checkpoint request only): the combined reading ${decision.AI.combined ? 'holds' : 'DOES NOT HOLD'}; sessions whose checkpoint answers are not clean, A against AI: ${personLine(decision.AI.person)}.`);
  console.log(`Decision: ${decision.adopted === null ? 'no person wording is adopted' : `${decision.adopted} is adopted`}.`);
  if (notes.size > 0) console.log(`\n${[...notes].join('\n')}`);
}
