// The "Search syntax" popover of Search and Archive (ExpressionEditor, SyntaxHelp) as the owner confirmed it (decision
// Q114; the sentence on quotes by his later decision Q119), paragraph by paragraph: each paragraph's text, with a line feed where the popover breaks a line, and its code
// spans in their order. A view's own note follows these paragraphs (Archive: the note of a bounded result).
import { archiveReaderHelp } from '../src/archive-reader-help.ts';
// Paragraph five is the production definition of the reader that serves (src/archive-reader-help.ts: legacyHelp, sharedHelp,
// bothHelp), as a case names the reader it runs against; `undefined` is a server that told the dashboard none.
export const readerParagraph = reader => {
  const runs = archiveReaderHelp(reader ?? null);
  return { text: runs.map(run => typeof run === 'string' ? run : run.code).join(''), code: runs.filter(run => typeof run !== 'string').map(run => run.code) };
};
export const syntaxHelp = reader => SYNTAX_HELP.map((paragraph, index) => index === READER_PARAGRAPH ? readerParagraph(reader) : paragraph);
const READER_PARAGRAPH = 4;
export const SYNTAX_HELP = [
  { text: 'Type what you are looking for as plain text. Words typed together are one term: it is searched by meaning once, as a whole. Put a phrase in quotes to look for its words next to each other, in that order.', code: [] },
  { text: 'Combine terms with AND, OR, NOT in capitals and (…) or {…}; and, or, not in small letters are ordinary words. Quote field values containing spaces.', code: ['AND', 'OR', 'NOT', '(…)', '{…}', 'and', 'or', 'not'] },
  { text: 'how the read budget of a search is charged project:"chronicle"\nproject:"chronicle" AND (tag:"architecture" OR tag:"migration")\n"read budget" AND NOT deadline',
    code: ['how the read budget of a search is charged project:"chronicle"', 'project:"chronicle" AND (tag:"architecture" OR tag:"migration")', '"read budget" AND NOT deadline'] },
  { text: 'Modes: mode:lexical, mode:semantic, mode:hybrid (default). Place the mode outside groups: (A OR B) mode:lexical. Unavailable modes return an error, not a fallback.', code: ['mode:lexical', 'mode:semantic', 'mode:hybrid', '(A OR B) mode:lexical'] },
  readerParagraph(undefined),
  { text: 'producer:, format: and model: match recorded source metadata. agent:main has no recorded subagent ID; agent:subagent has one. yolo-profile: is a case-sensitive recorded source-root claim, not launch attestation.', code: ['producer:', 'format:', 'model:', 'agent:main', 'agent:subagent', 'yolo-profile:'] },
];
// The paragraphs of the open popover, read from the document: the text of each (a line break as a line feed) and its code spans.
export const helpParagraphs = page => page.locator('.expression-help-content:visible p').evaluateAll(items => items.map(item => {
  const copy = item.cloneNode(true); for (const br of copy.querySelectorAll('br')) br.replaceWith('\n');
  return { text: copy.textContent, code: [...item.querySelectorAll('code')].map(code => code.textContent) };
}));
