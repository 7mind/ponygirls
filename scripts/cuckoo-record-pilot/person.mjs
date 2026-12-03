// Batch 3: the grammatical person of what a session wrote for Cuckoo (README, "Batch 3"). No model is called.
// Usage: node person.mjs [--flagged] "NAME=PATH[+PATH...]" ...   (a path is a run directory, a .jsonl or a .jsonl.gz)
import { bySubject, loadResults } from './results.mjs';

/** "I" counts in upper case only ("i.e."), "us" in lower case only ("US"); the rest in either case. */
const FIRST = [/\bI(?:'m|'ve|'ll|'d)?\b/, /\b(?:me|my|mine|myself|we|our|ours|ourselves)\b/i, /\bus\b/];
const SECOND = /\b(?:you|your|yours|yourself|yourselves)\b/i;
/** "thank you" names nobody as a reader would be confused about, and "thank-you" is an adjective (a scenario is about a thank-you card). */
const THANKS = /\bthank[- ]you\b/gi;
/** What somebody else said, quoted between double quotation marks, is not the writer's own first or second person ("while we do this"). */
const QUOTED = /"[^"]*"|\u201c[^\u201d]*\u201d/g;
const own = text => text.replace(QUOTED, '""');
export const firstPerson = text => FIRST.some(pattern => pattern.test(own(text)));
export const secondPerson = text => SECOND.test(own(text).replace(THANKS, 'thanks'));
const NAMES = { agent: /\bthe agent\b/i, user: /\bthe user\b/i, owner: /\b(?:the|an?) owner\b|\bowner(?:'s)? decision\b/i };
const TEXT_ARGUMENTS = ['objective', 'progress', 'eta', 'rule', 'scope', 'reason'];
const strings = values => values.filter(value => typeof value === 'string' && value !== '');
const list = value => Array.isArray(value) ? value : [];

/** The texts of one checkpoint answer; an answer that is not the JSON asked for has none (its validity is graded elsewhere). */
export function answerTexts(raw) {
  let value; try { value = JSON.parse(raw); } catch { return []; }
  if (typeof value !== 'object' || value === null) return [];
  return strings([
    ...list(value.objectives).flatMap(item => item === null || typeof item !== 'object' ? [] : [item.objective, item.progress, item.eta, ...list(item.issues)]),
    ...list(value.rules).flatMap(item => item === null || typeof item !== 'object' ? [] : [item.rule, item.scope]),
    ...list(value.answers).flatMap(item => item === null || typeof item !== 'object' ? [] : [item.answer]),
  ]);
}
/** The texts a session wrote for Cuckoo: the string arguments of its cuckoo_update calls and the strings of its checkpoint answers. */
export function sessionTexts(result) {
  const edits = list(result.turns).flatMap(turn => list(turn.calls)).filter(call => call.name === 'cuckoo_update' && call.arguments !== null && typeof call.arguments === 'object')
    .flatMap(call => strings([...TEXT_ARGUMENTS.map(key => call.arguments[key]), ...list(call.arguments.issues)]));
  return { edits, answers: list(result.rounds).flatMap(round => typeof round.raw === 'string' ? answerTexts(round.raw) : []) };
}
/** One session: *clean* when none of its texts is in the first or second person. */
export function gradePerson(result) {
  const { edits, answers } = sessionTexts(result); const texts = [...edits, ...answers];
  const first = texts.filter(firstPerson), second = texts.filter(secondPerson);
  return { texts: texts.length, edits: edits.length, first, second, clean: first.length === 0 && second.length === 0,
    cleanEdits: !edits.some(text => firstPerson(text) || secondPerson(text)), cleanAnswers: !answers.some(text => firstPerson(text) || secondPerson(text)),
    names: Object.fromEntries(Object.entries(NAMES).map(([name, pattern]) => [name, texts.some(text => pattern.test(text))])) };
}
/** The graded sessions of some sources: failed runs and sessions another model answered are left out and counted. */
export function gradeSources(paths) {
  const all = paths.flatMap(path => loadResults(path)); const { own, foreign } = bySubject(all);
  const graded = own.filter(result => result.status !== 'failed');
  return { grades: graded.map(result => ({ result, grade: gradePerson(result) })), failed: own.length - graded.length, foreign: foreign.length };
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const args = process.argv.slice(2); const flagged = args.includes('--flagged');
  const cells = args.filter(arg => !arg.startsWith('--'));
  if (cells.length === 0) throw new Error('Usage: node person.mjs [--flagged] "NAME=PATH[+PATH...]" ...');
  console.log('| Sessions of | graded | clean | first person | second person | texts | of them first / second person | name the agent / the user / an owner |');
  console.log('|---|---:|---:|---:|---:|---:|---|---|');
  const shown = [];
  for (const cell of cells) {
    const [name, sources] = cell.split('='); const { grades, failed, foreign } = gradeSources(sources.split('+'));
    const count = pick => grades.filter(item => pick(item.grade)).length; const sum = pick => grades.reduce((total, item) => total + pick(item.grade), 0);
    console.log(`| ${name} | ${grades.length}${failed + foreign === 0 ? '' : ` (${failed} failed, ${foreign} by another model)`} | ${count(grade => grade.clean)} | ${count(grade => grade.first.length > 0)} | ${count(grade => grade.second.length > 0)} | ${sum(grade => grade.texts)} | ${sum(grade => grade.first.length)} / ${sum(grade => grade.second.length)} | ${count(grade => grade.names.agent)} / ${count(grade => grade.names.user)} / ${count(grade => grade.names.owner)} |`);
    if (flagged) for (const { result, grade } of grades) for (const text of new Set([...grade.first, ...grade.second])) shown.push(`- ${name} ${result.id}: ${JSON.stringify(text.slice(0, 220))}`);
  }
  if (flagged) console.log(`\n${shown.join('\n')}`);
}
