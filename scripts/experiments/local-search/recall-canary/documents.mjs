/** The documents of a session's archive and the texts of its journal: what the checker looks into and the preparation writes. */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildCorpus, checkAgainstCommitted, readJson } from '../semantic-check/corpus.mjs';
import { holdsNormalised, normalised } from '../model-comparison/tokens.mjs';
import { ANSWERING_DOCUMENTS, EPISODES } from './fixture.mjs';
import { ARCHIVED_DOCUMENTS, RECENT_DOCUMENTS } from './settings.mjs';

const COMPARISON_SAMPLE = join(dirname(fileURLToPath(import.meta.url)), '..', 'model-comparison', 'sample.json');

/**
 * The documents of the first check's corpus that a session holds: the answering documents and the first of the
 * comparison's sample beside them, in the sample's order, as the archived ones; the sample's recent ones.
 */
export function sessionDocuments() {
  const corpus = buildCorpus();
  checkAgainstCommitted(corpus);
  const byKey = new Map(corpus.map((document) => [document.key, document]));
  const sample = readJson(COMPARISON_SAMPLE);
  if (ANSWERING_DOCUMENTS.some((key) => !sample.archived.includes(key))) throw new Error('an answering document is not of the comparison\'s sample');
  const others = sample.archived.filter((key) => !ANSWERING_DOCUMENTS.includes(key)).slice(0, ARCHIVED_DOCUMENTS - ANSWERING_DOCUMENTS.length);
  const archived = sample.archived.filter((key) => ANSWERING_DOCUMENTS.includes(key) || others.includes(key));
  const recent = sample.recent.slice(0, RECENT_DOCUMENTS);
  if (archived.length !== ARCHIVED_DOCUMENTS || recent.length !== RECENT_DOCUMENTS) throw new Error('the comparison\'s sample is too small');
  return { archived: archived.map((key) => byKey.get(key)), recent: recent.map((key) => byKey.get(key)) };
}

/** Every place a gold token could stand: each document of the archive, and each episode of the journal with its title and claims. */
export class Places {
  #archive;
  #journal;
  constructor({ archived, recent }) {
    this.#archive = [...archived, ...recent].map((document) => ({ key: document.key, text: normalised(document.text) }));
    this.#journal = EPISODES.map((episode, index) => ({ index, text: normalised([episode.title, ...episode.claims.map(({ text }) => text)].join('\n')) }));
  }
  /** The keys of the archive's documents and the indexes of the journal's episodes that hold `token` as a whole token. */
  holding(token) {
    const wanted = normalised(token);
    return { archive: this.#archive.filter(({ text }) => holdsNormalised(text, wanted)).map(({ key }) => key), journal: this.#journal.filter(({ text }) => holdsNormalised(text, wanted)).map(({ index }) => index) };
  }
}
