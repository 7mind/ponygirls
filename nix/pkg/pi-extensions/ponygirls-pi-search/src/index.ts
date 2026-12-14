import { INDEX_VERSIONS, openSearchIndexOfVersions, type SearchIndex } from './search-index.ts';

/** Opens the search index that lives in `directory`, creating it; `null` opens one in memory. */
export function openSearchIndex(options: { readonly directory: string | null }): SearchIndex {
  return openSearchIndexOfVersions(options.directory, INDEX_VERSIONS);
}

export { MAX_NAME_UNITS, MAX_PAGE_LIMIT, MIN_PAGE_LIMIT, REMOVE_GROUP_CHUNKS, ReadBodyNotSynchronous, WriteInsideRead, type Synchronous } from './search-index.ts';
export type { Candidates, GroupRemoval, IndexCounts, Page, Scope, SearchDocument, SearchIndex, WordHit, WordPage } from './search-index.ts';
export { IndexDirectoryNotNameable, IndexDirectoryNotPrivate, IndexVersionChanged, SearchRefusal, type Refusal } from './errors.ts';
export { enableWal } from './sqlite.ts';
export { MAX_CHUNK_BYTES } from './chunks.ts';
export { MAX_QUERY_UNITS, MAX_WORD_BYTES } from './word-tokens.ts';
export { MAX_LITERAL_UNITS } from './literal.ts';
export { fold, parts, runs, spaced, wordCharacter, words } from './word-rule.ts';
export * from './embedding/index.ts';
export * from './vectors/index.ts';
export * from './graph/index.ts';
export * from './semantic/index.ts';
export * from './settings/index.ts';
