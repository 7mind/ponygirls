/**
 * The part of `chronicle archive --help` that tells how the Archive's Lexical mode matches. The server serves the Archive
 * from one of two readers, chosen at its start (`search.index`), and the two match differently. The help names the rule of
 * the reader a targeted invocation was told serves, and both rules when it was told none.
 */
export type ArchiveReader = 'legacy' | 'shared';
/** The header of the public versions route that names the reader. */
export const ARCHIVE_READER_HEADER = 'x-chronicle-archive-reader';
/** The reader an answer's header names: exactly `legacy` or `shared`, otherwise none. */
export function archiveReaderOf(value: string | null): ArchiveReader | null { return value === 'legacy' || value === 'shared' ? value : null; }

const legacyLexical = 'Legacy Archive Lexical matches case-insensitive literal substrings in source and metadata.';
const sharedLexical = 'Shared Archive Lexical matches stemmed words in published piece text, summaries, tags and head metadata, not substrings within words; stop-only and punctuation-only operands match nothing.';
const sharedPublication = 'Unpublished titles can match, but unpublished, ahead-of-publication and context-only message text does not; Find remains literal.';

/** The rule of the legacy reader. */
export const legacyHelp = `${legacyLexical} Find remains literal.`;
/** The rule of the shared reader. */
export const sharedHelp = `${sharedLexical} ${sharedPublication}`;
/** Both rules: what an invocation that was told no reader shows. */
export const bothHelp = `${legacyLexical} ${sharedLexical} ${sharedPublication}`;

export function archiveReaderHelp(reader: ArchiveReader | null): string {
  return reader === 'legacy' ? legacyHelp : reader === 'shared' ? sharedHelp : bothHelp;
}
