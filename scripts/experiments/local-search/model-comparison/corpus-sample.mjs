/** The corpus of the first check with this experiment's sample and targets, as the scripts here hold them. */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chunkText, chunksOf, putDocuments } from '../semantic-check/chunks.mjs';
import { buildCorpus, checkAgainstCommitted, readJson } from '../semantic-check/corpus.mjs';
import { holdsNormalised, normalised } from './tokens.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
export const SAMPLE_FILE = join(HERE, 'sample.json');
export const TARGETS_FILE = join(HERE, 'targets.json');

/**
 * The documents of the corpus by key, the archived and the recent documents of the sample in their order, and the
 * committed targets, each with its document and the text of its chunk. Fails where a target is no chunk of the
 * corpus as the engine cuts it.
 */
export function loadSample(engine) {
  const documents = buildCorpus();
  checkAgainstCommitted(documents);
  const byKey = new Map(documents.map((document) => [document.key, document]));
  const sample = readJson(SAMPLE_FILE);
  const index = engine.openSearchIndex({ directory: null });
  putDocuments(index, documents);
  const held = new Set(chunksOf(engine, index).map(({ key, digest, start, length }) => JSON.stringify([key, digest, start, length])));
  index.close();
  const targets = readJson(TARGETS_FILE).map((target) => {
    if (!held.has(JSON.stringify([target.key, target.digest, target.start, target.length]))) throw new Error(`target ${target.id} is no chunk of the corpus`);
    return { ...target, command: byKey.get(target.key).command, text: chunkText(byKey.get(target.key), target) };
  });
  const of = (keys) => keys.map((key) => byKey.get(key));
  return { archived: of(sample.archived), recent: of(sample.recent), targets };
}

/** Looks a token up in every document a session holds: the archived ones and the recent ones. */
export class SessionTexts {
  #texts;
  constructor({ archived, recent }) {
    this.#texts = [...archived, ...recent].map((document) => ({ key: document.key, text: normalised(document.text) }));
  }
  /** The keys of the documents that hold `token` as a whole token. */
  holding(token) {
    const wanted = normalised(token);
    return this.#texts.filter(({ text }) => holdsNormalised(text, wanted)).map(({ key }) => key);
  }
}
