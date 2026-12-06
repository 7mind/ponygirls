// The named numbers of a graph. The first four are the settings of the measurement in section 4.3 of the proposal
// (docs/drafts/20261205-1815-local-search-engine.md); a graph is built and searched under them and no others.

/** The neighbours a vector keeps in the graph. */
export const GRAPH_CONNECTIVITY = 32;
/** The candidates looked at when a vector is inserted. */
export const GRAPH_EXPANSION_ADD = 256;
/** The candidates looked at when the graph is searched: the search effort. */
export const GRAPH_EXPANSION_SEARCH = 1024;
/** Insertion and search run on one thread: with more, the addon leaves inserted vectors unreachable
 *  (docs/drafts/20261205-1815-local-search-engine/usearch-addon-facts.md). */
export const GRAPH_THREADS = 1;
/** A scope of keys with at most this many live vectors is ranked exactly. It is the number of candidates a graph
 *  search weighs anyway, so the exact ranking of such a scope scores no more vectors than the graph would. */
export const SMALL_SCOPE_VECTORS = GRAPH_EXPANSION_SEARCH;
/** What the graph is first asked for under a scope of keys. The search weighs this many candidates whatever is
 *  asked, so asking for all of them costs no further search. */
export const SCOPE_FIRST_ASK = GRAPH_EXPANSION_SEARCH;
/** By how much the number asked of the graph grows while too few of its answers are live and in scope. */
export const ASK_GROWTH = 4;
/** How many keys of an answer of the graph are checked against the table at a time. */
export const CHECK_BATCH_KEYS = 128;

/** A graph of which more than this share of the keys belongs to vectors that are not live is built again. Below it
 *  a search that meets such keys still gets enough by asking once more; building again costs an insertion for
 *  every vector, so it must stay rare. */
export const STALE_KEYS_SHARE = 0.25;

/** `advance` reads this many vectors at a time: few enough that a time budget which ends inside a page wastes
 *  little reading. */
export const ADVANCE_PAGE_VECTORS = 64;

/** The version of a saved graph: the addon's file of a graph built under the settings above, and the row of the
 *  store that names it. A file of another version is not mapped and not resumed from. */
export const GRAPH_FILE_FORMAT = 1;
/** How many live vectors newer than its file a reader ranks exactly in one answer; what is beyond them it counts
 *  as lacking. Four times the candidates that a search of the graph weighs. */
export const TAIL_EXACT_VECTORS = 4 * GRAPH_EXPANSION_SEARCH;
/** How often a reader outside a transaction reads the store's row again when the file it names is gone: a writer
 *  that saved meanwhile has named another one. */
export const MAP_ATTEMPTS = 3;
/** A writer of a saved graph counts its keys that are not live when it has not done so for this long, by the clock
 *  it is given: the count reads every vector row up to the last one taken in, which at the size such a graph is
 *  saved for takes longer than a step of work should. A graph in memory alone counts at every `advance`. */
export const STALE_CHECK_MILLISECONDS = 60_000;
