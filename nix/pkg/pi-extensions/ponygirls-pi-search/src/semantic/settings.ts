// The named numbers of the semantic and hybrid search.
import { MAX_PAGE_LIMIT } from '../search-index.ts';
import { MAX_NEAREST } from '../vectors/vectors.ts';

/** The most chunks of one request to the embedding service. A chunk is at most 2,048 bytes, so a request holds
 *  about 33 kB of text, and a failure or a held answer loses at most this many chunks of work. It is the batch that
 *  the embedding configurations of this repository's services allow (`maxBatch = 16`). */
export const CHUNKS_PER_REQUEST = 16;

/** How many chunks without a vector are read from the store at a time while a request is put together. */
export const MISSING_PAGE_CHUNKS = 256;

/** How many of the best of each leg are ranked: a page lies within them. It is the most that one question to the
 *  graph answers (`MAX_NEAREST`) and the most that one page of the word search holds (`MAX_PAGE_LIMIT`), which are
 *  the same number; a larger window would need several questions to each leg. */
export const LEG_WINDOW = Math.min(MAX_NEAREST, MAX_PAGE_LIMIT);

/** The constant of the reciprocal rank: a chunk of rank `r` in a leg adds `1 / (RECIPROCAL_RANK_CONSTANT + r)`. It
 *  is the shared retrieval core's (`CandidatePolicy.reciprocalRankConstant`). */
export const RECIPROCAL_RANK_CONSTANT = 60;

/** After the first failed request the next one is not made for this long; the wait doubles with each further
 *  failure in a row, up to `BACKOFF_MAX_MILLISECONDS`. Both are the shared retrieval core's for a failed indexing
 *  attempt (`RetrievalUnit.RetryBase`, `RetryCap`): the same service is asked there. */
export const BACKOFF_FIRST_MILLISECONDS = 2_000;
export const BACKOFF_MAX_MILLISECONDS = 300_000;

/** The policy of the one process that writes a graph, for a consumer that has no reason for another: the graph is
 *  saved once it has taken in as many vectors as a search of the graph weighs, which a reader ranks exactly in
 *  about the time of such a search, and at most once a minute, because a save writes the whole graph. */
export const GRAPH_SAVE_AFTER_VECTORS = 1_024;
export const GRAPH_SAVE_INTERVAL_MILLISECONDS = 60_000;
