/** The questions as committed, and the check of their gold tokens against the fixtures. */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { holdsNormalised, holdsToken, normalised } from '../model-comparison/tokens.mjs';
import { Places, sessionDocuments } from '../recall-canary/documents.mjs';
import { servicePlaces } from '../recall-canary-2/content.mjs';
import { committedQuestions as recallQuestions } from '../recall-canary-2/questions.mjs';
import { allQuestions as fourthQuestions } from '../recall-canary-4/questions.mjs';
import { SESSIONS, textsOf } from '../../session-index/session-recall-canary/fixture.mjs';
import { committedQuestions as sessionQuestions } from '../../session-index/session-recall-canary/questions.mjs';
import { furtherPlaces } from './content.mjs';
import { CLASSES, QUESTIONS_A_CLASS } from './settings.mjs';

const FILE = join(dirname(fileURLToPath(import.meta.url)), 'questions.json');
export const countedQuestions = () => JSON.parse(readFileSync(FILE, 'utf8')).questions;
export const pilotQuestions = () => JSON.parse(readFileSync(FILE, 'utf8')).pilot;
/** The questions that the excerpt check tried for the class L after the committed ones failed it (amendment 1). */
export const candidateQuestions = () => { const { candidates } = JSON.parse(readFileSync(FILE, 'utf8')); return candidates === undefined ? [] : candidates; };
export const allQuestions = () => [...countedQuestions(), ...pilotQuestions()];
/** The most of a hit's excerpt that `recall` shows (EXCERPT_MAX_CHARS of its answer.ts). */
export const EXCERPT_CHARS = 300;

/**
 * The faults of the committed questions; an empty list means: every class has its number; a question taken from an
 * earlier canary is that one word for word with its gold token; the token of K and of L stands in one place of the
 * earlier fixtures (the six sources, or one fixture session) and in none of the further content; the token of N
 * nowhere; the token of D in no place of the earlier fixtures and in one place of the further content only, and
 * there beyond what a hit shows: in a Chronicle message after its first 300 characters, and in no other message
 * or title; in a Manure artifact's record (the host's name), and in no name or tag. The token of the new question
 * of L stands in the further record of Haystack only, after the first 400 characters of its description.
 */
export function questionFaults() {
  const faults = [];
  const places = new Places(sessionDocuments());
  const services = servicePlaces();
  const further = furtherPlaces();
  const holds = (text, gold) => holdsNormalised(normalised(text), normalised(gold));
  const inSix = (gold) => { const local = places.holding(gold); return [...local.archive, ...local.journal.map((at) => `episode ${at}`), ...Object.values(services).flat().filter(({ text }) => holds(text, gold)).map(({ id }) => id)]; };
  const inSessions = (gold) => SESSIONS.filter((session) => textsOf(session).all.some((text) => holdsToken(text, gold))).map((session) => session.id);
  const inFurther = (gold) => [...further.haystack.filter((item) => holds([item.shown, item.description].join('\n'), gold)), ...further.chronicle.filter((item) => holds([item.title, ...item.messages].join('\n'), gold)), ...further.manure.filter((item) => holds([item.shown, ...item.record].join('\n'), gold))].map((item) => item.id);
  const originals = { 'recall-canary-2': recallQuestions(), 'recall-canary-4': fourthQuestions(), 'session-recall-canary': sessionQuestions() };
  for (const klass of CLASSES) if (countedQuestions().filter((question) => question.class === klass).length !== QUESTIONS_A_CLASS[klass]) faults.push(`class ${klass} has not ${QUESTIONS_A_CLASS[klass]} questions`);
  if (new Set(allQuestions().map((question) => question.id)).size !== allQuestions().length) faults.push('an id stands twice');
  for (const question of allQuestions()) {
    const { gold } = question;
    const earlier = [...inSix(gold), ...inSessions(gold).map((id) => `session ${id}`)];
    const here = inFurther(gold);
    if (question.from !== 'new') {
      const [canary, id] = question.from.split(' ');
      const original = originals[canary].find((other) => other.id === id);
      if (original === undefined || original.question !== question.question || original.gold !== question.gold) faults.push(`${question.id}: is not ${question.from}`);
    }
    if (question.class === 'L' && question.from === 'new') {
      const item = further.haystack.find((other) => other.id === question.place);
      if (earlier.length !== 0 || here.length !== 1 || item === undefined || holds(item.shown, gold) || holds(item.description.slice(0, EXCERPT_CHARS + 100), gold)) faults.push(`${question.id}: the token is not at the end of that record's description only`);
    } else if ((question.class === 'K' || question.class === 'L') && (earlier.length !== 1 || here.length !== 0)) faults.push(`${question.id}: held by [${earlier}] and the further content [${here}]`);
    if (question.class === 'N' && (earlier.length !== 0 || here.length !== 0)) faults.push(`${question.id}: held by [${earlier}] and the further content [${here}]`);
    if (question.class === 'D') {
      if (earlier.length !== 0 || here.length !== 1 || here[0] !== question.place) faults.push(`${question.id}: held by [${earlier}] and the further content [${here}]`);
      const session = further.chronicle.find((item) => item.id === question.place);
      const artifact = further.manure.find((item) => item.id === question.place);
      if (question.source === 'chronicle') {
        const holding = session === undefined ? [] : session.messages.filter((text) => holds(text, gold));
        if (holding.length !== 1 || holds(session.title, gold) || holds(holding[0].slice(0, EXCERPT_CHARS + 100), gold)) faults.push(`${question.id}: the token is not in one message only, beyond what an excerpt shows`);
      } else if (artifact === undefined || holds(artifact.shown, gold) || !artifact.record.some((value) => holds(value, gold))) faults.push(`${question.id}: the token is not in the artifact's record only`);
    }
  }
  return faults;
}
if (process.argv[1] === fileURLToPath(import.meta.url)) { const faults = questionFaults(); for (const fault of faults) console.log(fault); console.log(`${countedQuestions().length} questions, ${faults.length} faults`); process.exitCode = faults.length === 0 ? 0 : 1; }
