/**
 * The paragraph of the "Search syntax" help that tells how the Archive's Lexical mode matches. The server serves the
 * Archive from one of two readers, chosen at its start (`search.index`), and the two match differently: the help shows
 * the rule of the reader that serves, and both rules while it is not known which does.
 */
export type ArchiveReader = 'legacy' | 'shared';
/** A run of the paragraph: text, or a code span. */
export type HelpRun = string | { readonly code: string };
export type HelpParagraph = readonly HelpRun[];

/** The reader a server names, or null for a word this dashboard does not know (a later server may name another). */
export function archiveReaderOf(word: string): ArchiveReader | null {
  return word === 'legacy' || word === 'shared' ? word : null;
}

const legacyLexical = 'Legacy Archive Lexical matches case-insensitive literal substrings in source and metadata.';
const sharedLexical = 'Shared Archive Lexical matches stemmed words in published piece text, summaries, tags and head metadata, not substrings within words; stop-only and punctuation-only operands match nothing.';
const sharedPublication = 'Unpublished titles can match, but unpublished, ahead-of-publication and context-only message text does not; Find remains literal.';
const findLiteral = 'Find remains literal.';
const semantic = 'Semantic uses bounded candidates from published pieces.';
const hybrid = 'Hybrid also matches whole words in published pieces and head metadata such as title, project and branch: the words of a term or clause must match within one piece or one metadata value.';
const stemmingBoth = 'The shared reader and legacy PostgreSQL stem words, recognize words within camel-case names and ignore very common words such as "the", "on" or "which".';
const stemmingLegacy = 'Legacy PostgreSQL stems words, recognizes words within camel-case names and ignores very common words such as "the", "on" or "which".';
const stemmingShared = 'The shared reader stems words, recognizes words within camel-case names and ignores very common words such as "the", "on" or "which".';
const memory = 'Legacy memory matches case-insensitive whole words without stemming, splitting camel-case names or dropping common words.';
const notTerm = ' means outside retrieved candidates, not proof of unrelatedness.';
const rewrites = 'Boolean rewrites can change semantic results.';
const embedding = 'Semantic and Hybrid searches embed once per distinct term text, or once per distinct clause text when Cards answers by clauses; suggestions do not.';

/** The sentences before `NOT term` and after its own, joined by one space around the code span. */
const paragraph = (before: readonly string[], after: readonly string[]): HelpParagraph => [`${before.join(' ')} `, { code: 'NOT term' }, [notTerm, ...after].join(' ')];

/** Paragraph five of the dashboard's help when the Archive is served by the legacy reader. */
export const legacyHelp: HelpParagraph = paragraph([legacyLexical, findLiteral, semantic, hybrid, stemmingLegacy, memory], [rewrites, embedding]);
/** … by the shared reader. */
export const sharedHelp: HelpParagraph = paragraph([sharedLexical, sharedPublication, semantic, hybrid, stemmingShared], [rewrites, embedding]);
/** … when it is not known which reader serves: both rules. */
export const bothHelp: HelpParagraph = paragraph([legacyLexical, sharedLexical, sharedPublication, semantic, hybrid, stemmingBoth, memory], [rewrites, embedding]);

/** The paragraph for what the live channel was told: a reader, or null for none. */
export function archiveReaderHelp(reader: ArchiveReader | null): HelpParagraph {
  return reader === 'legacy' ? legacyHelp : reader === 'shared' ? sharedHelp : bothHelp;
}
