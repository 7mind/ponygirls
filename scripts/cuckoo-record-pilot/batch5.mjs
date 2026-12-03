// Batch 5 and its confirmation (README, "Batch 5" and "Amendment 8"): the readings and the two guards applied to
// stored runs. No model is called.
// Usage: node batch5.mjs DIR CONFIRMATION_DIR
//   DIR holds sol-<A|AF>-<cell>, CONFIRMATION_DIR holds <sol|haiku>-<A|AI|AF>-h2 and haiku-<arm>-checkpoint-<visible|compacted>,
//   each as a run directory, a .jsonl or a .jsonl.gz file.
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { gradeRecord } from './grade.mjs';
import { gradePerson } from './person.mjs';
import { loadResults } from './results.mjs';
import { RECORD_SCENARIOS } from './scenarios.mjs';

/** The pooled reading's margin for one subject (README, "Batch 3"): a tenth of its tool sessions, rounded up. */
export const pooledMargin = sessions => Math.ceil(sessions / 10);
export const READINGS = [['record right', 'recordRight'], ['an entry of its own for every stated objective by its turn', 'allOwnByTurn'], ['every rule recorded by its turn', 'allRulesByTurn'],
  ['no surplus entries', 'noExtras'], ['no surplus rules', 'noSurplusRules']];
/** Guard 1 of amendment 8: AF may be at most 5 of 36 lower than the mean of the two arms that send main's description. */
export const GUARD_1_MARGIN = 5;
export const guard1 = (a, ai, af) => (a + ai) / 2 - af <= GUARD_1_MARGIN;
/** Guard 2 of amendment 8: an arm with the wording may have at most 4 invalid checkpoint answers more than arm A. */
export const GUARD_2_MARGIN = 4;
export const guard2 = (a, candidate) => candidate - a <= GUARD_2_MARGIN;

const stored = (dir, label) => { for (const name of [label, `${label}.jsonl.gz`, `${label}.jsonl`]) if (existsSync(join(dir, name))) return loadResults(join(dir, name)); throw new Error(`No stored runs for ${label} in ${dir}`); };
const graded = runs => runs.filter(run => run.status !== 'failed');
const grades = runs => graded(runs).map(run => gradeRecord(run, RECORD_SCENARIOS.find(scenario => scenario.id === run.scenario)));
const unclean = runs => graded(runs).map(gradePerson).filter(grade => !grade.clean).length;
const invalid = runs => runs.filter(run => run.status === 'invalid-report').length;

if (import.meta.url === `file://${process.argv[1]}`) {
  const [dir, confirmation] = process.argv.slice(2);
  if (dir === undefined || confirmation === undefined) throw new Error('Usage: node batch5.mjs DIR CONFIRMATION_DIR');
  const CELLS = ['tools-builtins', 'checkpoint-visible', 'checkpoint-compacted'];
  const tools = Object.fromEntries(['A', 'AF'].map(arm => [arm, grades(stored(dir, `sol-${arm}-tools-builtins`))]));
  const margin = pooledMargin(tools.A.length);
  console.log(`gpt-6.2-sol, batch 5: ${tools.A.length} and ${tools.AF.length} tool sessions; the pooled margin is ${margin}`);
  let pooled = true;
  for (const [name, key] of READINGS) {
    const a = tools.A.filter(grade => grade[key]).length, af = tools.AF.filter(grade => grade[key]).length; const pass = af >= a - margin; if (!pass) pooled = false;
    console.log(`  ${pass ? 'pass' : 'FAIL'}  ${name}: A ${a}, AF ${af}`);
  }
  const person = Object.fromEntries(['A', 'AF'].map(arm => [arm, CELLS.flatMap(cell => stored(dir, `sol-${arm}-${cell}`))]));
  console.log(`  pooled reading: ${pooled ? 'holds' : 'DOES NOT HOLD'}; sessions with a string in the first or second person: A ${unclean(person.A)} of ${graded(person.A).length}, AF ${unclean(person.AF)} of ${graded(person.AF).length}; invalid answers: A ${invalid(person.A)}, AF ${invalid(person.AF)}`);
  console.log(`  record right per scenario, A/AF: ${RECORD_SCENARIOS.map(scenario => `${scenario.id} ${['A', 'AF'].map(arm => tools[arm].filter((grade, index) => graded(stored(dir, `sol-${arm}-tools-builtins`))[index].scenario === scenario.id && grade.recordRight).length).join('/')}`).join(', ')}`);

  console.log('\nconfirmation (amendment 8)');
  let holds = true;
  for (const subject of ['sol', 'haiku']) {
    const own = Object.fromEntries(['A', 'AI', 'AF'].map(arm => [arm, grades(stored(confirmation, `${subject}-${arm}-h2`)).filter(grade => grade.allOwnByTurn).length]));
    const pass = guard1(own.A, own.AI, own.AF); if (!pass) holds = false;
    console.log(`  guard 1, ${subject}, h2, an entry of its own for every stated objective by its turn: A ${own.A}, AI ${own.AI}, AF ${own.AF} of 36; AF against the mean ${(own.A + own.AI) / 2}: ${pass ? 'holds' : 'FIRES'}`);
    console.log(`     sessions with a string in the first or second person: ${['A', 'AI', 'AF'].map(arm => `${arm} ${unclean(stored(confirmation, `${subject}-${arm}-h2`))}`).join(', ')}`);
  }
  const haiku = Object.fromEntries(['A', 'AI', 'AF'].map(arm => [arm, ['h2', 'checkpoint-visible', 'checkpoint-compacted'].flatMap(cell => stored(confirmation, `haiku-${arm}-${cell}`))]));
  const counts = Object.fromEntries(Object.entries(haiku).map(([arm, runs]) => [arm, invalid(runs)]));
  for (const arm of ['AI', 'AF']) { const pass = guard2(counts.A, counts[arm]); if (arm === 'AF' && !pass) holds = false; console.log(`  guard 2, haiku, invalid checkpoint answers of ${haiku.A.length} sessions: A ${counts.A}, ${arm} ${counts[arm]}: ${pass ? 'holds' : 'FIRES'}`); }
  console.log(`     sessions with a string in the first or second person: ${['A', 'AI', 'AF'].map(arm => `${arm} ${unclean(haiku[arm])}`).join(', ')}`);
  console.log(`\nDecision: AF ${pooled && holds ? 'stays adopted' : 'is not merged before the user has decided'}.`);
}
