/** The questions of the second check as committed, and the mechanical check of each against its target chunk. */
import { readJson } from './corpus.mjs';
import { lookupFault, sharedWords } from './questions.mjs';
import { MAX_RECALL_QUESTION_UNITS, SET_P, SHARED_WORD_UNITS, questionsFile2 } from './settings-2.mjs';
import { MAX_REWRITES } from './settings.mjs';

const QUESTION_MARK = '?';

/** The words of at least SHARED_WORD_UNITS that a question shares with a chunk, beyond the function words: of the
 *  words the engine's word index would hold for the question, those it holds for the chunk. */
export function sharedLongWords(engine, question, chunk) {
  return sharedWords(engine, question, chunk).filter((word) => word.length >= SHARED_WORD_UNITS);
}

/** Why a question of set R is not one sentence within its bound, or null. */
function recallFault(question) {
  if (question.trim() !== question || question.length === 0 || question.length > MAX_RECALL_QUESTION_UNITS) return 'is empty, padded or too long';
  if (question.indexOf(QUESTION_MARK) !== question.length - 1) return 'does not end with its one question mark';
  return null;
}

/**
 * The questions of a set with their targets, checked. The file holds `author`, `questions` (`target`, `question`,
 * `lookup`, and `failed`: the earlier wordings that failed the word rule) and `dropped` (`target`, `reason`,
 * `failed`). A question of set P shares no word with its chunk beyond the function words and was written again at
 * most MAX_REWRITES times; a question of set R is one sentence, under no word rule, and was not written again.
 * Returns the faults; an empty list means that every target of the set has a question that passes, or is dropped.
 */
export function checkedSet(engine, set, targets) {
  const file = readJson(questionsFile2(set));
  const ofSet = new Map(targets.filter((target) => target.split === set).map((target) => [target.id, target]));
  const faults = [];
  const seen = new Set();
  const claim = (id) => {
    if (!ofSet.has(id)) faults.push(`${id}: no target of ${set}`);
    else if (seen.has(id)) faults.push(`${id}: named twice`);
    seen.add(id);
    return ofSet.get(id);
  };
  const checkFailed = (id, target, failed) => {
    if (set !== SET_P && failed.length > 0) faults.push(`${id}: a question of ${set} was written again`);
    if (failed.length > MAX_REWRITES + 1) faults.push(`${id}: ${failed.length} failed wordings`);
    for (const wording of failed) if (sharedWords(engine, wording, target.text).length === 0) faults.push(`${id}: a wording recorded as failed passes the word rule`);
  };
  const questions = [];
  for (const { target: id, question, lookup, failed } of file.questions) {
    const target = claim(id);
    if (target === undefined) continue;
    if (set === SET_P) {
      const shared = sharedWords(engine, question, target.text);
      if (shared.length > 0) faults.push(`${id}: the question shares with its chunk: ${shared.join(', ')}`);
      if (failed.length > MAX_REWRITES) faults.push(`${id}: written again ${failed.length} times`);
    } else {
      const fault = recallFault(question);
      if (fault !== null) faults.push(`${id}: the question ${fault}`);
    }
    checkFailed(id, target, failed);
    const fault = lookupFault(engine, lookup, target.text);
    if (fault !== null) faults.push(`${id}: the lookup query is ${fault}`);
    questions.push({ target, question, lookup, rewrites: failed.length, sharedLong: sharedLongWords(engine, question, target.text) });
  }
  for (const { target: id, failed } of file.dropped) {
    const target = claim(id);
    if (target !== undefined) checkFailed(id, target, failed);
  }
  for (const id of ofSet.keys()) if (!seen.has(id)) faults.push(`${id}: neither asked nor dropped`);
  return { author: file.author, questions, dropped: file.dropped, faults };
}

/** How many questions share how many long words with their chunk: `[shared words, questions]`, ascending. */
export function sharedDistribution(questions) {
  const counts = new Map();
  for (const { sharedLong } of questions) counts.set(sharedLong.length, (counts.get(sharedLong.length) ?? 0) + 1);
  return [...counts].sort(([left], [right]) => left - right);
}
