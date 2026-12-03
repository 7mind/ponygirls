// Batch 3: the registered decision rule (README, "Batch 3") applied to stored runs. No model is called.
// Usage: node batch3.mjs DIR   (DIR holds <subject>-<arm>-<cell> as run directories, .jsonl or .jsonl.gz files)
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { combinedHolds, evaluateAdoption, pooledReading } from './adoption.mjs';
import { gradePerson } from './person.mjs';
import { bySubject, loadResults } from './results.mjs';

const SUBJECTS = ['sonnet', 'fable', 'haiku'], CELLS = ['tools-builtins', 'checkpoint-visible', 'checkpoint-compacted'];
/**
 * The registered decision. `combined[arm]`: whether the combined reading holds for the arm against A.
 * `unclean[arm][subject]`: the subject's sessions of the arm with a string in the first or second person.
 */
export function decide(combined, unclean) {
  const description = combined.D2 ? 'D2' : combined.D1 ? 'D1' : null;
  if (description === null) return { description, personArm: null, enough: [], person: false };
  const personArm = `${description}P`;
  const enough = SUBJECTS.map(subject => ({ subject, a: unclean.A[subject], b: unclean[personArm][subject] })).map(item => ({ ...item, pass: item.b <= 2 || item.b * 2 <= item.a }));
  return { description, personArm, enough, person: combined[personArm] && enough.every(item => item.pass) };
}
if (import.meta.url !== `file://${process.argv[1]}`) { /* imported for its rule: nothing is read */ } else {
const [dir] = process.argv.slice(2);
if (dir === undefined) throw new Error('Usage: node batch3.mjs DIR');
const notes = new Set();
/** The sessions of a label that the subject itself answered; a missing label is an error, not an empty cell. */
function load(label) {
  const path = [join(dir, label), join(dir, `${label}.jsonl`), join(dir, `${label}.jsonl.gz`)].find(candidate => existsSync(candidate));
  if (path === undefined) throw new Error(`No runs for ${label} under ${dir}`);
  const { own, foreign } = bySubject(loadResults(path));
  if (foreign.length > 0) notes.add(`note: ${label}: ${foreign.length} session(s) answered by another model are left out`);
  const failed = own.filter(result => result.status === 'failed').length;
  if (failed > 0) notes.add(`note: ${label}: ${failed} failed run(s), not graded`);
  return own;
}
/** Per subject: the sessions of an arm that hold a string in the first or second person, of those graded. */
function person(arm) {
  return Object.fromEntries(SUBJECTS.map(subject => {
    const grades = CELLS.flatMap(cell => load(`${subject}-${arm}-${cell}`)).filter(result => result.status !== 'failed').map(gradePerson);
    return [subject, { graded: grades.length, unclean: grades.filter(grade => !grade.clean).length, strings: grades.reduce((sum, grade) => sum + grade.texts, 0), flagged: grades.reduce((sum, grade) => sum + grade.first.length + grade.second.length, 0) }];
  }));
}
const readings = arm => { const options = { reference: 'A', candidate: arm, noWorse: true }; const registered = evaluateAdoption(load, options), pooled = pooledReading(load, options);
  return { registered, pooled, combined: combinedHolds(registered, pooled) }; };

const ARMS = ['A2', 'D1', 'D2', 'D1P', 'D2P']; const read = Object.fromEntries(ARMS.map(arm => [arm, readings(arm)])); const people = Object.fromEntries(['A', ...ARMS].map(arm => [arm, person(arm)]));
console.log('| Arm against A | combined reading (decides) | registered points that fail | pooled reading | all six registered points |');
console.log('|---|---|---|---|---|');
for (const arm of ARMS) {
  const { registered, pooled, combined } = read[arm];
  const failing = registered.verdicts.filter(([, , pass]) => !pass).map(([number]) => number);
  console.log(`| ${arm} | ${combined ? 'holds' : 'DOES NOT HOLD'} | ${failing.length === 0 ? 'none' : failing.join(', ')} | ${pooled.holds ? 'holds' : 'does not hold'} | ${registered.holds ? 'hold' : 'do not hold'} |`);
}
console.log('\n| Arm | sessions with a string in the first or second person, of those graded: sonnet, fable, haiku | such strings of all strings |');
console.log('|---|---|---|');
for (const arm of ['A', ...ARMS]) console.log(`| ${arm} | ${SUBJECTS.map(subject => `${people[arm][subject].unclean} of ${people[arm][subject].graded}`).join(', ')} | ${SUBJECTS.reduce((sum, subject) => sum + people[arm][subject].flagged, 0)} of ${SUBJECTS.reduce((sum, subject) => sum + people[arm][subject].strings, 0)} |`);

// The decision rule.
const decision = decide(Object.fromEntries(ARMS.map(arm => [arm, read[arm].combined])), Object.fromEntries(Object.entries(people).map(([arm, subjects]) => [arm, Object.fromEntries(SUBJECTS.map(subject => [subject, subjects[subject].unclean]))])));
console.log(`\n1. Description: ${decision.description === null ? 'the shipped description stays (the combined reading holds for neither D2 nor D1)' : `${decision.description} is adopted (the combined reading holds for ${decision.description}${decision.description === 'D1' ? ' and not for D2' : ''})`}.`);
if (decision.description === null) console.log('2. Person wording: not adopted from this batch; it was not run on the shipped description.');
else console.log(`2. Person wording on ${decision.description} (arm ${decision.personArm}): the combined reading ${read[decision.personArm].combined ? 'holds' : 'DOES NOT HOLD'}; sessions not clean, A against ${decision.personArm}: ${decision.enough.map(item => `${item.subject} ${item.a} against ${item.b} (${item.pass ? 'enough' : 'NOT enough'})`).join(', ')}: ${decision.person ? 'adopted' : 'not adopted'}.`);
console.log(`3. Control A2: the combined reading ${read.A2.combined ? 'holds' : 'DOES NOT HOLD'}; the six registered points ${read.A2.registered.holds ? 'hold' : `do not hold (point${read.A2.registered.verdicts.filter(([, , pass]) => !pass).length === 1 ? '' : 's'} ${read.A2.registered.verdicts.filter(([, , pass]) => !pass).map(([number]) => number).join(', ')})`}.`);
if (notes.size > 0) console.log(`\n${[...notes].join('\n')}`);
}
