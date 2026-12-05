/** The chunks of the corpus as the engine cuts them: read back from an index, so the chunk rule is the engine's. */

const PAGE_CHUNKS = 1024;
/** A space that is never stored: `openVectors` writes nothing, and `missing` lists every chunk of the index. */
const LISTING_SPACE = { id: 'semantic-check-chunk-listing', dimensions: 1 };

/** Puts every document into `index`. */
export function putDocuments(index, documents) {
  index.transaction(() => { for (const { key, digest, text } of documents) index.put({ key, digest, text }); });
}

/** Every chunk of `index`, by key and then start: `{ key, digest, start, length }`. */
export function chunksOf(engine, index) {
  const vectors = engine.openVectors(index, LISTING_SPACE);
  const total = index.counts().chunks;
  const chunks = [];
  for (let page = vectors.missing(PAGE_CHUNKS); page.length > 0 && chunks.length < total; page = vectors.missingAfter(chunks.at(-1), PAGE_CHUNKS)) chunks.push(...page);
  if (chunks.length !== total) throw new Error(`listed ${chunks.length} chunks of ${total}`);
  return chunks;
}

/** The text of a chunk of a document of the corpus. */
export const chunkText = (document, chunk) => document.text.slice(chunk.start, chunk.start + chunk.length);
