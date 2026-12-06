/** The targets: which chunks may be one, and the committed sample with its split. */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { chunkText } from './chunks.mjs';
import { readJson } from './corpus.mjs';
import { MIN_PLAIN_SHARE, MIN_PLAIN_WORDS, MIN_TARGET_UNITS, PLAIN_WORD_UNITS_FROM, PLAIN_WORD_UNITS_TO } from './settings.mjs';

export const TARGETS_FILE = join(dirname(fileURLToPath(import.meta.url)), 'targets.json');
const LETTERS_ONLY = /^\p{L}+$/u;

/** Whether a chunk holds running text or code rather than numbers and hashes: it is long enough, has enough
 *  different plain words, and its plain words hold enough of its word characters. */
export function mayBeTarget(engine, text) {
  if (text.length < MIN_TARGET_UNITS) return false;
  const words = engine.words(text);
  const plain = words.filter((word) => LETTERS_ONLY.test(word) && word.length >= PLAIN_WORD_UNITS_FROM && word.length <= PLAIN_WORD_UNITS_TO);
  const units = (list) => list.reduce((total, word) => total + word.length, 0);
  return new Set(plain).size >= MIN_PLAIN_WORDS && units(plain) >= MIN_PLAIN_SHARE * units(words);
}

/** The committed targets of the first check. */
export function committedTargets(documents, chunks) {
  return targetsIn(TARGETS_FILE, documents, chunks);
}

/** The targets of a committed file, each with its document and the text of its chunk; fails where a target is no
 *  chunk of the corpus as the engine cuts it now. */
export function targetsIn(file, documents, chunks) {
  const byKey = new Map(documents.map((document) => [document.key, document]));
  const held = new Set(chunks.map(({ key, digest, start, length }) => JSON.stringify([key, digest, start, length])));
  return readJson(file).map((target) => {
    if (!held.has(JSON.stringify([target.key, target.digest, target.start, target.length]))) throw new Error(`target ${target.id} is no chunk of the corpus`);
    return { ...target, text: chunkText(byKey.get(target.key), target) };
  });
}
