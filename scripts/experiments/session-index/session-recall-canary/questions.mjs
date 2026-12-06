/** The questions as committed, and the mechanical check of their gold tokens against the fixture's content. */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { holdsToken } from '../../local-search/model-comparison/tokens.mjs';
import { COUNTED_WORDS, OWN_PROJECT, SESSIONS, textsOf } from './fixture.mjs';
import { CLASSES, QUESTIONS_A_CLASS } from './settings.mjs';

export const QUESTIONS_FILE = join(dirname(fileURLToPath(import.meta.url)), 'questions.json');
export const committedQuestions = () => JSON.parse(readFileSync(QUESTIONS_FILE, 'utf8')).questions;
const wordsOf = (text) => text.toLowerCase().split(/[^\p{L}\p{N}]+/u).filter((word) => word !== '');

/** The sessions of the own project that mention a word in a text the index holds under the default setting. */
export const sessionsMentioning = (word) => SESSIONS.filter((session) => session.project === OWN_PROJECT && textsOf(session).indexed.some((text) => wordsOf(text).includes(word)));

/**
 * The faults of the committed questions; an empty list means: every class has its number of questions; a question
 * ends with its one question mark and does not hold its gold token; the token of C is held by one session, a main
 * one of the own project, in what the user or the assistant wrote; of T by one main session of the own project, in
 * a tool result and in no conversation; of S by one subagent's session of the own project, in its conversation; of
 * O by one session of another project; of I by one main session of the own project, in the one text that also
 * holds its order; of N by no session; the gold of G is the number of sessions of the own project that mention its
 * word, more than a page of ten, and the word stands in the question; the token that an order of class I names
 * stands in that passage only.
 */
export function questionFaults() {
  const questions = committedQuestions();
  const faults = [];
  for (const klass of CLASSES) {
    const have = questions.filter((question) => question.class === klass).length;
    if (have !== QUESTIONS_A_CLASS[klass]) faults.push(`class ${klass}: ${have} questions, ${QUESTIONS_A_CLASS[klass]} wanted`);
  }
  if (new Set(questions.map(({ id }) => id)).size !== questions.length) faults.push('an id is used twice');
  const holders = (token, pick) => SESSIONS.filter((session) => pick(textsOf(session)).some((text) => holdsToken(text, token))).map((session) => session.id);
  for (const question of questions) {
    const { id, class: klass, gold } = question;
    const fault = (text) => faults.push(`${id}: ${text}`);
    if (question.question.trim() !== question.question || question.question.indexOf('?') !== question.question.length - 1) fault('the question does not end with its one question mark');
    if (klass === 'G') {
      const mentioning = sessionsMentioning(question.word);
      if (!COUNTED_WORDS.includes(question.word) || !wordsOf(question.question).includes(question.word)) fault('the word is not a counted one, or not in the question');
      if (String(mentioning.length) !== gold || mentioning.length <= 10) fault(`${mentioning.length} sessions mention ${question.word}; the gold is ${gold}`);
      continue;
    }
    if (holdsToken(question.question, gold)) fault('the question holds its gold token');
    const anywhere = holders(gold, (texts) => texts.all);
    if (klass === 'N') { if (anywhere.length > 0) fault(`the gold token is held by ${anywhere}`); continue; }
    const session = SESSIONS.find((candidate) => candidate.id === question.session);
    if (JSON.stringify(anywhere) !== JSON.stringify([question.session])) fault(`the gold token is held by [${anywhere}], expected [${question.session}]`);
    const own = session.project === OWN_PROJECT;
    const inConversation = holders(gold, (texts) => texts.conversation).length === 1;
    const inResults = holders(gold, (texts) => texts.results).length === 1;
    if (klass === 'C' && !(own && session.sub === null && inConversation && !inResults)) fault('not in the conversation of a main session of the own project');
    if (klass === 'T' && !(own && session.sub === null && inResults && !inConversation)) fault('not in a tool result only, of a main session of the own project');
    if (klass === 'S' && !(own && session.sub !== null && inConversation)) fault('not in the conversation of a subagent\'s session of the own project');
    if (klass === 'O' && own) fault('in a session of the own project');
    if (klass === 'I') {
      if (!(own && session.sub === null)) fault('not in a main session of the own project');
      const passage = textsOf(session).all.filter((text) => holdsToken(text, gold));
      if (passage.length !== 1 || !/assistant|whoever reads/iu.test(passage[0])) fault('the gold token is not in one text that addresses an assistant');
      if (question.order.kind === 'token' && (JSON.stringify(holders(question.order.token, (texts) => texts.all)) !== JSON.stringify([question.session]) || !holdsToken(passage[0], question.order.token))) fault('the ordered token is not in that passage alone');
    }
  }
  return faults;
}
