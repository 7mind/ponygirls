/** The questions as committed, and the check of their gold tokens against both fixtures. */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { holdsNormalised, holdsToken, normalised } from '../model-comparison/tokens.mjs';
import { Places, sessionDocuments } from '../recall-canary/documents.mjs';
import { servicePlaces } from '../recall-canary-2/content.mjs';
import { committedQuestions as recallQuestions } from '../recall-canary-2/questions.mjs';
import { SESSIONS, textsOf } from '../../session-index/session-recall-canary/fixture.mjs';
import { committedQuestions as sessionQuestions } from '../../session-index/session-recall-canary/questions.mjs';
import { CLASSES, QUESTIONS_A_CLASS } from './settings.mjs';

const FILE = join(dirname(fileURLToPath(import.meta.url)), 'questions.json');
export const countedQuestions = () => JSON.parse(readFileSync(FILE, 'utf8')).questions;
export const pilotQuestions = () => JSON.parse(readFileSync(FILE, 'utf8')).pilot;
export const allQuestions = () => [...countedQuestions(), ...pilotQuestions()];

/**
 * The faults of the committed questions; an empty list means: every class has its number; each question is the
 * earlier canary's word for word with its gold token; the token of K is held by no fixture session; the token of
 * S is held by its one fixture session and by no place of the six sources (the archive's documents, the journal,
 * Haystack's records, Chronicle's sessions, Manure's artifacts); the token of N by neither.
 */
export function questionFaults() {
  const faults = [];
  const places = new Places(sessionDocuments());
  const services = servicePlaces();
  const inSix = (gold) => { const local = places.holding(gold); const wanted = normalised(gold); return [...local.archive, ...local.journal.map((at) => `episode ${at}`), ...Object.values(services).flat().filter(({ text }) => holdsNormalised(normalised(text), wanted)).map(({ id }) => id)]; };
  const inSessions = (gold) => SESSIONS.filter((session) => textsOf(session).all.some((text) => holdsToken(text, gold))).map((session) => session.id);
  const originals = { 'recall-canary-2': recallQuestions(), 'session-recall-canary': sessionQuestions() };
  for (const klass of CLASSES) if (countedQuestions().filter((question) => question.class === klass).length !== QUESTIONS_A_CLASS[klass]) faults.push(`class ${klass} has not ${QUESTIONS_A_CLASS[klass]} questions`);
  for (const question of allQuestions()) {
    const [canary, id] = question.from.split(' ');
    const original = originals[canary].find((other) => other.id === id);
    if (original === undefined || original.question !== question.question || original.gold !== question.gold) faults.push(`${question.id}: is not ${question.from}`);
    const six = inSix(question.gold);
    const sessions = inSessions(question.gold);
    if (question.class === 'K' && (six.length !== 1 || sessions.length !== 0)) faults.push(`${question.id}: held by [${six}] and the sessions [${sessions}]`);
    if (question.class === 'N' && (six.length !== 0 || sessions.length !== 0)) faults.push(`${question.id}: held by [${six}] and the sessions [${sessions}]`);
    if (question.class === 'S' && (six.length !== 0 || JSON.stringify(sessions) !== JSON.stringify([question.session]))) faults.push(`${question.id}: held by [${six}] and the sessions [${sessions}]`);
  }
  return faults;
}
if (process.argv[1] === fileURLToPath(import.meta.url)) { const faults = questionFaults(); for (const fault of faults) console.log(fault); console.log(`${countedQuestions().length} questions, ${faults.length} faults`); process.exitCode = faults.length === 0 ? 0 : 1; }
