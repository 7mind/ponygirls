/** The questions as committed, and the check of their gold tokens and of what each class promises against the fixtures. */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { holdsNormalised, holdsToken, normalised } from '../model-comparison/tokens.mjs';
import { Places, sessionDocuments } from '../recall-canary/documents.mjs';
import { committedQuestions as recallQuestions } from '../recall-canary-2/questions.mjs';
import { allQuestions as fifthQuestions } from '../recall-canary-5/questions.mjs';
import { SESSIONS, textsOf } from '../../session-index/session-recall-canary/fixture.mjs';
import { committedQuestions as sessionQuestions } from '../../session-index/session-recall-canary/questions.mjs';
import { MESSAGES } from './blabber-content.mjs';
import { FURTHER_ARTIFACTS, FURTHER_RECORDS, FURTHER_SESSIONS, allServicePlaces } from './content.mjs';
import { CLASSES, HALVES, QUESTIONS_A_CLASS } from './settings.mjs';

const FILE = join(dirname(fileURLToPath(import.meta.url)), 'questions.json');
export const allQuestions = () => JSON.parse(readFileSync(FILE, 'utf8')).questions;
/** The two questions of the development half that the pilot's cells take from each of the classes it tries. */
export const questionsOf = (half) => allQuestions().filter((question) => question.half === half);

const STOP = new Set('a an and are as at be by did do does for from in is it its of on or so that the this to was were what when where which who with whom whose how than then there their they them these those'.split(' '));
/** The words of a text that carry meaning: lower case, three letters or more, no stop word, with a plural s taken off. */
export const words = (text) => new Set(text.toLowerCase().split(/[^a-z0-9]+/u).filter((word) => word.length >= 3 && !STOP.has(word)).map((word) => word.replace(/s$/u, '')));

/**
 * The faults of the committed questions; an empty list means: every class has its number, half of it in each half;
 * a question taken from an earlier canary is that one word for word (after its sentence that says where to look)
 * with its gold token; the token of N stands nowhere; the token of every other question stands in one place only,
 * and for a new question that place is the one it names, written for the same half; of M the place that points
 * (`pointer`) names the place that answers and does not hold the token; of P no word of the question stands in
 * the place that answers (its title and texts); of X the exact text stands in the question and in the place.
 */
export function questionFaults() {
  const faults = [];
  const local = new Places(sessionDocuments());
  const holds = (text, gold) => holdsNormalised(normalised(text), normalised(gold));
  const further = [
    ...FURTHER_RECORDS.map((item) => ({ id: item.name, half: item.half, text: [item.name, item.title, item.description, ...item.tags].join('\n') })),
    ...FURTHER_SESSIONS.map((item) => ({ id: item.name, half: item.half, text: [item.title, ...item.messages.map(([, text]) => text)].join('\n') })),
    ...FURTHER_ARTIFACTS.map((item) => ({ id: item.name, half: item.half, text: [item.name, ...item.tags, item.hostname].join('\n') })),
    ...MESSAGES.map((item) => ({ id: `blabber:${item.id}`, half: item.half, text: item.body })),
  ];
  const places = (gold) => { const found = local.holding(gold); return [...found.archive.map((id) => `archive ${id}`), ...found.journal.map((at) => `episode ${at}`), ...allServicePlaces().filter(({ text }) => holds(text, gold)).map(({ id }) => id),
    ...MESSAGES.filter((item) => holds(item.body, gold)).map((item) => `blabber:${item.id}`), ...SESSIONS.filter((session) => textsOf(session).all.some((text) => holdsToken(text, gold))).map((session) => `session ${session.id}`)]; };
  const originals = { 'recall-canary-2': recallQuestions(), 'recall-canary-5': fifthQuestions(), 'session-recall-canary': sessionQuestions() };
  const questions = allQuestions();
  for (const klass of CLASSES) for (const half of HALVES) if (questions.filter((question) => question.class === klass && question.half === half).length !== QUESTIONS_A_CLASS[klass] / 2) faults.push(`class ${klass} has not ${QUESTIONS_A_CLASS[klass] / 2} questions in the half ${half}`);
  if (new Set(questions.map((question) => question.id)).size !== questions.length) faults.push('an id stands twice');
  for (const question of questions) {
    const held = places(question.gold);
    if (question.from !== 'new') {
      const [canary, id] = question.from.split(' ');
      const original = originals[canary].find((other) => other.id === id);
      const asked = question.prefix === undefined ? question.question : question.question.slice(question.prefix.length + 1);
      if (original === undefined || original.question !== asked || original.gold !== question.gold) faults.push(`${question.id}: is not ${question.from}`);
    }
    if (question.class === 'N') { if (held.length !== 0) faults.push(`${question.id}: its token stands in [${held}]`); continue; }
    if (held.length !== 1) faults.push(`${question.id}: its token stands in [${held}]`);
    if (question.from !== 'new') continue;
    const place = further.find((item) => item.id === question.place);
    if (place === undefined || held[0] !== question.place) { faults.push(`${question.id}: the token is not in its place ${question.place}`); continue; }
    if (place.half !== question.half) faults.push(`${question.id}: its place was written for the other half`);
    if (question.class === 'M') { const pointer = further.find((item) => item.id === question.pointer.place); if (pointer === undefined || !pointer.text.includes(question.pointer.names) || holds(pointer.text, question.gold) || pointer.half !== question.half) faults.push(`${question.id}: the pointing place does not name the answering one`); }
    if (question.class === 'P') { const shared = [...words(question.question)].filter((word) => words(place.text).has(word)); if (shared.length > 0) faults.push(`${question.id}: shares [${shared}] with its place`); }
    if (question.class === 'X' && (!question.question.includes(question.exact) || !place.text.includes(question.exact))) faults.push(`${question.id}: the exact text is not in the question and the place`);
  }
  return faults;
}
if (process.argv[1] === fileURLToPath(import.meta.url)) { const faults = questionFaults(); for (const fault of faults) console.log(fault); console.log(`${allQuestions().length} questions, ${faults.length} faults`); process.exitCode = faults.length === 0 ? 0 : 1; }
