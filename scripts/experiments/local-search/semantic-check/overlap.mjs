/**
 * A look after the run, no part of the protocol or of the rule: how often a target that was not found has a
 * passage with the same lines on the page, in another document. The corpus holds some text twice (a file that is
 * read, and a patch or a search that prints lines of it), and the measure counts only the target's own document.
 *
 *   node overlap.mjs --search PI_SEARCH_PACKAGE --split held-out
 */
import { namedArguments } from './arguments.mjs';
import { chunkText } from './chunks.mjs';
import { corpusIn } from './corpus-index.mjs';
import { readJson } from './corpus.mjs';
import { loadEngine } from './engine.mjs';
import { traceFile } from './measure.mjs';

/** A line counts when what is left of it has at least this many UTF-16 units. */
const MIN_LINE_UNITS = 40;
/** What a patch or a search puts before a line of a file: a change mark, or a path with a line number. */
const LINE_PREFIX = /^(?:[+-]|[^\s:]+[:-]\d+[:-])?\s*/;

const { search, split } = namedArguments(process.argv.slice(2), ['search', 'split'], 'usage: node overlap.mjs --search PI_SEARCH_PACKAGE --split SPLIT');
const engine = await loadEngine(search);
const index = engine.openSearchIndex({ directory: null });
const { documents, chunks } = corpusIn(engine, index);
index.close();
const byKey = new Map(documents.map((document) => [document.key, document]));
/** The header lines of a commit as git prints them: every commit of one author has the same. */
const COMMIT_HEADER = /^(?:Author|AuthorDate|Commit|CommitDate|Date|Merge):/;
const linesOf = (text) => text.split('\n').filter((line) => !COMMIT_HEADER.test(line)).map((line) => line.replace(LINE_PREFIX, '').trimEnd()).filter((line) => line.length >= MIN_LINE_UNITS);
const sharesLine = (lines, chunk) => { const text = chunkText(byKey.get(chunk.key), chunk); return lines.some((line) => text.includes(line)); };

const trace = readJson(traceFile(split));
let missed = 0, missedWithTwinOnPage = 0, withTwinInCorpus = 0, foundWithTwinInCorpus = 0;
for (const question of trace.questions) {
  const lines = linesOf(chunkText(byKey.get(question.key), question));
  const found = question.semantic.hits.some((hit) => hit.key === question.key);
  const twinInCorpus = chunks.some((chunk) => chunk.key !== question.key && sharesLine(lines, chunk));
  if (twinInCorpus) withTwinInCorpus++;
  if (found) { if (twinInCorpus) foundWithTwinInCorpus++; continue; }
  missed++;
  if (question.semantic.hits.some((hit) => hit.key !== question.key && sharesLine(lines, hit))) missedWithTwinOnPage++;
}
console.log(`${split}: ${trace.questions.length} questions; ${withTwinInCorpus} targets share a line of ${MIN_LINE_UNITS} units or more with a chunk of another document (${foundWithTwinInCorpus} of them were found)`);
console.log(`${missed} targets were not found by semantic at the level of the document; for ${missedWithTwinOnPage} of them a chunk of another document on the page shares such a line with the target`);
