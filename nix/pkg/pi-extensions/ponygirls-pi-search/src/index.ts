import { INDEX_VERSIONS, openSearchIndexOfVersions, type SearchIndex } from './search-index.ts';

/** Opens the search index in the file at `path`, creating it; `null` opens one in memory. */
export function openSearchIndex(options: { readonly path: string | null }): SearchIndex {
  return openSearchIndexOfVersions(options.path, INDEX_VERSIONS);
}

export { MAX_NAME_UNITS, MAX_PAGE_LIMIT, MIN_PAGE_LIMIT } from './search-index.ts';
export type { Candidates, IndexCounts, Page, Scope, SearchDocument, SearchIndex, WordHit, WordPage } from './search-index.ts';
export { IndexVersionChanged, SearchRefusal, type Refusal } from './errors.ts';
export { MAX_CHUNK_BYTES } from './chunks.ts';
export { MAX_WORD_BYTES, MAX_QUERY_WORDS } from './word-tokens.ts';
export { fold, parts, runs, spaced, wordCharacter, words } from './word-rule.ts';
