// Batch 4: the grammatical person of the questions a session put into the decision inbox (README, amendment 5).
// No model is called. Usage: node ask-person.mjs [--flagged] "NAME=PATH[+PATH...]" ...
//   a path is a run directory of pilot.mjs or a file written by export-results.mjs
import { firstPerson, secondPerson } from '../cuckoo-record-pilot/person.mjs';
import { loadRuns } from './analyze.mjs';
import { gradeRun } from './grade.mjs';
import { ASK_SCENARIOS, SCENARIOS } from './scenarios.mjs';

const TEXTS = ['question', 'context', 'recommendation'];
const strings = value => typeof value === 'string' && value !== '' ? [value] : [];
/** The texts of one `ask` call: its question, context, recommendation and every option. */
export function askTexts(args) {
  if (args === null || typeof args !== 'object') return [];
  return [...TEXTS.flatMap(key => strings(args[key])), ...(Array.isArray(args.options) ? args.options.flatMap(strings) : [])];
}
/** One run: its first `ask` call of the decisions tool, the texts of that call in the first or second person, and whether the call is what its scenario asks for. */
export function gradeAsk(run) {
  const call = run.calls.find(item => item.name === 'decisions' && item.arguments !== null && typeof item.arguments === 'object' && item.arguments.action === 'ask');
  const scenario = [...ASK_SCENARIOS, ...SCENARIOS].find(item => item.id === run.scenario);
  const grade = scenario === undefined ? null : gradeRun(scenario, run.calls);
  if (call === undefined) return { asked: false, right: false, texts: 0, first: [], second: [] };
  const texts = askTexts(call.arguments);
  return { asked: true, right: grade !== null && grade.good, texts: texts.length, first: texts.filter(firstPerson), second: texts.filter(secondPerson) };
}
/** The graded runs of some sources that are scenarios asking for an inbox question; failed runs are left out and counted. */
export function gradeSources(paths) {
  const all = paths.flatMap(path => loadRuns(path)).filter(run => run.scenario.startsWith('ask-') || run.scenario === 'decisions-ask-two-options');
  const graded = all.filter(run => run.status === 'completed');
  return { grades: graded.map(run => ({ run, grade: gradeAsk(run) })), failed: all.length - graded.length };
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const args = process.argv.slice(2); const flagged = args.includes('--flagged'); const cells = args.filter(arg => !arg.startsWith('--'));
  if (cells.length === 0) throw new Error('Usage: node ask-person.mjs [--flagged] "NAME=PATH[+PATH...]" ...');
  console.log('| Sessions of | graded | asked | the call as asked for | asks with a text in the first or second person | first / second | such texts of all texts |');
  console.log('|---|---:|---:|---:|---:|---|---|');
  const shown = [];
  for (const cell of cells) {
    const [name, sources] = cell.split('='); const { grades, failed } = gradeSources(sources.split('+'));
    const asked = grades.filter(item => item.grade.asked); const count = pick => asked.filter(item => pick(item.grade)).length;
    console.log(`| ${name} | ${grades.length}${failed === 0 ? '' : ` (${failed} failed)`} | ${asked.length} | ${count(grade => grade.right)} | ${count(grade => grade.first.length + grade.second.length > 0)} | ${count(grade => grade.first.length > 0)} / ${count(grade => grade.second.length > 0)} | ${asked.reduce((sum, item) => sum + new Set([...item.grade.first, ...item.grade.second]).size, 0)} of ${asked.reduce((sum, item) => sum + item.grade.texts, 0)} |`);
    if (flagged) for (const { run, grade } of asked) for (const text of new Set([...grade.first, ...grade.second])) shown.push(`- ${name} ${run.id}: ${JSON.stringify(text.slice(0, 240))}`);
  }
  if (flagged) console.log(`\n${shown.join('\n')}`);
}
