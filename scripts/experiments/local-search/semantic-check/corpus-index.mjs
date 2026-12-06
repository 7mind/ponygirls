/** The corpus as the scripts hold it: made twice, compared with the committed digests, and cut by the engine. */
import { chunksOf, putDocuments } from './chunks.mjs';
import { buildCorpus, checkAgainstCommitted } from './corpus.mjs';
import { MIN_CHUNKS, MIN_DOCUMENTS } from './settings.mjs';
import { committedTargets } from './targets.mjs';

/** Puts the corpus into `index` and returns its documents, its chunks and the committed targets. */
export function corpusIn(engine, index) {
  const documents = buildCorpus();
  checkAgainstCommitted(documents);
  putDocuments(index, documents);
  const chunks = chunksOf(engine, index);
  if (documents.length < MIN_DOCUMENTS || chunks.length < MIN_CHUNKS) throw new Error(`the corpus is too small: ${documents.length} documents, ${chunks.length} chunks`);
  return { documents, chunks, targets: committedTargets(documents, chunks) };
}
