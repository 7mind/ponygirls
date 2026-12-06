/** The questions as committed, and the mechanical check of each against its target chunk. */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { readJson } from './corpus.mjs';
import { FUNCTION_WORDS, MAX_LOOKUP_WORDS, MAX_REWRITES } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
export const SPLITS = ['development', 'held-out'];
export const questionsFile = (split) => join(HERE, 'questions', `${split}.json`);

/** Every word that the engine's word index holds for a text: its words, and the words of its spaced form. */
const indexedWords = (engine, text) => new Set([...engine.words(text), ...engine.parts(text)]);

/** The words that a question shares with a chunk beyond the function words; a paraphrase question shares none. */
export function sharedWords(engine, question, chunk) {
  const held = indexedWords(engine, chunk);
  return [...indexedWords(engine, question)].filter((word) => held.has(word) && !FUNCTION_WORDS.includes(word)).sort();
}

/** Why a lookup query is none for a chunk, or null: it is one to three words, each of which the word search finds
 *  in the chunk (all the words of the run, or all its parts). */
export function lookupFault(engine, lookup, chunk) {
  const queryRuns = engine.runs(lookup);
  if (queryRuns.length < 1 || queryRuns.length > MAX_LOOKUP_WORDS) return `${queryRuns.length} words`;
  const held = indexedWords(engine, chunk);
  const absent = queryRuns.filter((run) => !engine.words(run).every((word) => held.has(word)) && !engine.parts(run).every((word) => held.has(word)));
  return absent.length === 0 ? null : `not in the chunk: ${absent.join(', ')}`;
}

/**
 * The questions of a split with their targets, checked. The file holds `author`, `questions` (`target`,
 * `paraphrase`, `lookup`, and `failed`: the earlier wordings that failed the word rule) and `dropped` (`target`,
 * `reason`, `failed`). Returns the faults; an empty list means that every target of the split has a question that
 * passes, or is dropped.
 */
export function checkedQuestions(engine, split, targets) {
  const file = readJson(questionsFile(split));
  const ofSplit = new Map(targets.filter((target) => target.split === split).map((target) => [target.id, target]));
  const faults = [];
  const seen = new Set();
  const claim = (id) => {
    if (!ofSplit.has(id)) faults.push(`${id}: no target of the split ${split}`);
    else if (seen.has(id)) faults.push(`${id}: named twice`);
    seen.add(id);
    return ofSplit.get(id);
  };
  const checkFailed = (id, target, failed) => {
    if (failed.length > MAX_REWRITES + 1) faults.push(`${id}: ${failed.length} failed wordings`);
    for (const wording of failed) if (sharedWords(engine, wording, target.text).length === 0) faults.push(`${id}: a wording recorded as failed passes the word rule`);
  };
  const questions = [];
  for (const { target: id, paraphrase, lookup, failed } of file.questions) {
    const target = claim(id);
    if (target === undefined) continue;
    const shared = sharedWords(engine, paraphrase, target.text);
    if (shared.length > 0) faults.push(`${id}: the question shares with its chunk: ${shared.join(', ')}`);
    if (failed.length > MAX_REWRITES) faults.push(`${id}: written again ${failed.length} times`);
    checkFailed(id, target, failed);
    const fault = lookupFault(engine, lookup, target.text);
    if (fault !== null) faults.push(`${id}: the lookup query is ${fault}`);
    questions.push({ target, paraphrase, lookup, rewrites: failed.length });
  }
  for (const { target: id, failed } of file.dropped) {
    const target = claim(id);
    if (target !== undefined) checkFailed(id, target, failed);
  }
  for (const id of ofSplit.keys()) if (!seen.has(id)) faults.push(`${id}: neither asked nor dropped`);
  return { author: file.author, questions, dropped: file.dropped, faults };
}
