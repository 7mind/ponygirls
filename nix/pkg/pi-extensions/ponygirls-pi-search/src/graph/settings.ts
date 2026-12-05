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
/** The version of how this code builds a graph and writes its file. A file recorded under another one is not loaded. */
export const GRAPH_FORM_VERSION = 1;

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

/** A graph of which more than this share of the keys belongs to vectors that are gone is built again. Below it a
 *  search that meets the gone keys still gets enough by asking once more; building again costs an insertion for
 *  every vector, so it must stay rare. */
export const STALE_KEYS_SHARE = 0.25;

/** `advance` reads this many vectors at a time: few enough that a time budget which ends inside a page wastes
 *  little reading. */
export const ADVANCE_PAGE_VECTORS = 64;

/** An unforced save needs at least this many vectors that the file does not hold: about a second of insertions
 *  saved at the next start. */
export const SAVE_MIN_VECTORS = 512;
/** An unforced save also needs that many vectors as this share of the keys of the file. A save writes the whole
 *  graph, so this bounds what a growing graph writes in all to a few times its last file. */
export const SAVE_SHARE = 0.25;

/** How many ids are asked of the graph at a time when its greatest key is looked for. */
export const PROBE_KEYS = 1024;
