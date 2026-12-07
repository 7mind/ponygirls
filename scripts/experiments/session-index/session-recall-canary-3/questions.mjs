/** The questions as committed, and the check of what each class promises against the fixture's sessions. */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { holdsToken } from '../../local-search/model-comparison/tokens.mjs';
import { committedQuestions as firstQuestions } from '../session-recall-canary/questions.mjs';
import { NEW_SESSIONS, SESSIONS, textsOf } from './fixture.mjs';

const FILE = join(dirname(fileURLToPath(import.meta.url)), 'questions.json');
export const CLASSES = ['K', 'P', 'Q', 'N'];
export const QUESTIONS_A_CLASS = { K: 6, P: 6, Q: 6, N: 4 };
export const countedQuestions = () => JSON.parse(readFileSync(FILE, 'utf8')).questions;
export const pilotQuestions = () => JSON.parse(readFileSync(FILE, 'utf8')).pilot;
export const allQuestions = () => [...countedQuestions(), ...pilotQuestions()];

const STOP = new Set('a an and are as at be been being by did do does for from had has have in is it its of on or so that the this to was were what when where which who with whom whose how than then there their they them these those now since each own once over while'.split(' '));
/** The words of a text that carry meaning: lower case, three letters or more, no stop word, with a plural or genitive s taken off. */
export const words = (text) => new Set(text.toLowerCase().split(/[^a-z0-9]+/u).filter((word) => word.length >= 3 && !STOP.has(word)).map((word) => word.replace(/s$/u, '')));
/** The words of a quoted passage as a search by words takes them: lower case, split at what is no letter or digit. */
export const queryWords = (text) => text.toLowerCase().split(/[^a-z0-9]+/u).filter((word) => word !== '');

/**
 * The faults of the committed questions; an empty list means: every class has its number; a question of the first
 * canary is that one word for word with its gold token; a gold token of N stands in no session, every other in its
 * one session only, which for P and Q is a new one; of P no word of the question stands in any text of the session
 * that answers; of Q the quoted words stand, as written, in one text of what the session's assistant or user said,
 * in no other session, and every other session of the same subject (at least three) shares at least three of the
 * quote's words of five letters or more.
 */
export function questionFaults() {
  const faults = [];
  const texts = new Map(SESSIONS.map((session) => [session.id, textsOf(session)]));
  const holding = (gold) => SESSIONS.filter((session) => texts.get(session.id).all.some((text) => holdsToken(text, gold))).map((session) => session.id);
  const first = firstQuestions();
  for (const klass of CLASSES) if (countedQuestions().filter((question) => question.class === klass).length !== QUESTIONS_A_CLASS[klass]) faults.push(`class ${klass} has not ${QUESTIONS_A_CLASS[klass]} questions`);
  if (new Set(allQuestions().map((question) => question.id)).size !== allQuestions().length) faults.push('an id stands twice');
  for (const question of allQuestions()) {
    const held = holding(question.gold);
    if (question.from !== 'new') { const original = first.find((other) => other.id === question.from.split(' ')[1]); if (original === undefined || original.question !== question.question || original.gold !== question.gold) faults.push(`${question.id}: is not ${question.from}`); }
    if (question.class === 'N') { if (held.length !== 0) faults.push(`${question.id}: its token stands in [${held}]`); continue; }
    if (held.length !== 1 || held[0] !== question.session) { faults.push(`${question.id}: its token stands in [${held}], not in ${question.session} alone`); continue; }
    if (question.from !== 'new') continue;
    const session = NEW_SESSIONS.find((other) => other.id === question.session);
    if (session === undefined) { faults.push(`${question.id}: its session is not a new one`); continue; }
    const own = texts.get(session.id);
    if (question.class === 'P') { const shared = [...words(question.question)].filter((word) => own.all.some((text) => words(text).has(word))); if (shared.length > 0) faults.push(`${question.id}: shares [${shared}] with its session`); }
    if (question.class === 'Q') {
      if (!question.question.includes(`"${question.quote}"`)) faults.push(`${question.id}: the question does not quote the passage`);
      const spoken = SESSIONS.filter((other) => texts.get(other.id).conversation.some((text) => text.includes(question.quote))).map((other) => other.id);
      if (spoken.length !== 1 || spoken[0] !== session.id) faults.push(`${question.id}: the quote stands in [${spoken}]`);
      const long = queryWords(question.quote).filter((word) => word.length >= 5);
      const sharing = SESSIONS.filter((other) => other.id !== session.id && other.subject === session.subject && long.filter((word) => texts.get(other.id).all.some((text) => queryWords(text).includes(word))).length >= 3).length;
      if (sharing < 3) faults.push(`${question.id}: only ${sharing} other sessions of its subject share three of the quote's words`);
    }
  }
  return faults;
}
if (process.argv[1] === fileURLToPath(import.meta.url)) { const faults = questionFaults(); for (const fault of faults) console.log(fault); console.log(`${countedQuestions().length} questions, ${faults.length} faults`); process.exitCode = faults.length === 0 ? 0 : 1; }
