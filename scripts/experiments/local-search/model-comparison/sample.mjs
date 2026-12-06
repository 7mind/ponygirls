/**
 * Draws the archived sample, the recent results and the targets by the protocol's seed, and writes sample.json and
 * targets.json. Run once, before any question is written; both files are committed and the other scripts read them.
 *
 *   node sample.mjs --search PI_SEARCH_PACKAGE
 */
import { writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { chunkText, chunksOf, putDocuments } from '../semantic-check/chunks.mjs';
import { buildCorpus, checkAgainstCommitted } from '../semantic-check/corpus.mjs';
import { loadEngine } from '../semantic-check/engine.mjs';
import { Random, seedFor } from '../semantic-check/random.mjs';
import { mayBeTarget } from '../semantic-check/targets.mjs';
import {
  CLASSES, HALF_QUOTAS, MIN_ARCHIVABLE_CONTENT_UNITS, PRESENT_CLASSES, RECENT_DOCUMENTS, RECENT_DOCUMENT_BYTES_FROM, RECENT_DOCUMENT_BYTES_TO,
  SAMPLE_DOCUMENTS, SEED, SPARES_A_KIND, SPLITS,
} from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const { search } = namedArguments(process.argv.slice(2), ['search'], 'usage: node sample.mjs --search PI_SEARCH_PACKAGE');
const engine = await loadEngine(search);
const documents = buildCorpus();
checkAgainstCommitted(documents);
const byKey = new Map(documents.map((document) => [document.key, document]));

/** A document that the archive's planner archives as a tool result: its serialised content is large enough. */
const archivable = (document) => JSON.stringify([{ type: 'text', text: document.text }]).length >= MIN_ARCHIVABLE_CONTENT_UNITS;
const drawn = new Random(seedFor(SEED, 'sample')).shuffled(documents.filter(archivable).map((document) => document.key).sort());
const sample = drawn.slice(0, SAMPLE_DOCUMENTS);
const outside = drawn.slice(SAMPLE_DOCUMENTS);
// The recent results are never archived and never a target: the first documents of a middle size outside the sample.
const recent = outside.filter((key) => byKey.get(key).bytes >= RECENT_DOCUMENT_BYTES_FROM && byKey.get(key).bytes <= RECENT_DOCUMENT_BYTES_TO).slice(0, RECENT_DOCUMENTS);
if (sample.length !== SAMPLE_DOCUMENTS || recent.length !== RECENT_DOCUMENTS) throw new Error('the corpus is too small for the sample');
const absent = outside.filter((key) => !recent.includes(key));

const index = engine.openSearchIndex({ directory: null });
putDocuments(index, documents);
const chunks = chunksOf(engine, index);
index.close();
const eligible = chunks.filter((chunk) => mayBeTarget(engine, chunkText(byKey.get(chunk.key), chunk)));

/** The cells of the targets whose passage is in the session, and of those whose passage is not: class by split. */
const cellsOf = (classes) => classes.flatMap((klass) => SPLITS.map((split) => ({ class: klass, split })));
const targets = [];
/** One target a document: the documents of a kind in a drawn order, one eligible chunk drawn in each; the first fill the cells in turn, the next are spares. */
function draw(pool, classes, name) {
  const cells = cellsOf(classes);
  for (const { kind, count } of HALF_QUOTAS) {
    const ofKind = eligible.filter((chunk) => pool.includes(chunk.key) && byKey.get(chunk.key).kind === kind);
    const random = new Random(seedFor(SEED, `targets ${name} ${kind}`));
    const keys = random.shuffled([...new Set(ofKind.map((chunk) => chunk.key))].sort());
    const wanted = count * cells.length;
    if (keys.length < wanted) throw new Error(`${name} ${kind}: ${keys.length} documents with a chunk that may be a target, ${wanted} wanted`);
    keys.slice(0, wanted + SPARES_A_KIND).forEach((key, number) => {
      const inDocument = ofKind.filter((chunk) => chunk.key === key);
      const { digest, start, length } = inDocument[random.below(inDocument.length)];
      const cell = number < wanted ? cells[number % cells.length] : { class: null, split: null };
      targets.push({ pool: name, ...cell, spare: number >= wanted ? number - wanted + 1 : null, kind, key, digest, start, length });
    });
    console.log(`${name} ${kind}: ${keys.length} documents may hold a target; ${wanted} drawn and ${Math.min(SPARES_A_KIND, keys.length - wanted)} spares`);
  }
}
draw(sample, PRESENT_CLASSES, 'present');
draw(absent, CLASSES.filter((klass) => !PRESENT_CLASSES.includes(klass)), 'absent');

const width = String(targets.length).length;
const named = targets.map((target, number) => ({ id: `m${String(number + 1).padStart(width, '0')}`, ...target }));
const kinds = (keys) => Object.fromEntries(HALF_QUOTAS.map(({ kind }) => kind).concat('listing').map((kind) => [kind, keys.filter((key) => byKey.get(key).kind === kind).length]));
const bytes = (keys) => keys.reduce((total, key) => total + byKey.get(key).bytes, 0);
writeFileSync(join(HERE, 'sample.json'), `${JSON.stringify({ seed: SEED, archived: sample, recent }, null, 1)}\n`);
writeFileSync(join(HERE, 'targets.json'), `${JSON.stringify(named, null, 1)}\n`);
console.log(`archived: ${sample.length} documents, ${bytes(sample)} bytes, ${chunks.filter((chunk) => sample.includes(chunk.key)).length} chunks, by kind ${JSON.stringify(kinds(sample))}`);
console.log(`recent: ${recent.length} documents, ${bytes(recent)} bytes; outside both: ${absent.length} documents; ${named.length} targets written`);
