/**
 * Draws the targets and their split by the protocol's seed and writes targets.json. Run once, before any question
 * is written; the file is committed and the other scripts read it.
 *
 *   node sample.mjs --search PI_SEARCH_PACKAGE
 */
import { writeFileSync } from 'node:fs';

import { namedArguments } from './arguments.mjs';
import { chunkText, chunksOf, putDocuments } from './chunks.mjs';
import { buildCorpus, checkAgainstCommitted } from './corpus.mjs';
import { loadEngine } from './engine.mjs';
import { Random, seedFor } from './random.mjs';
import { MIN_CHUNKS, MIN_DOCUMENTS, QUOTAS, SEED } from './settings.mjs';
import { TARGETS_FILE, mayBeTarget } from './targets.mjs';

const { search } = namedArguments(process.argv.slice(2), ['search'], 'usage: node sample.mjs --search PI_SEARCH_PACKAGE');
const engine = await loadEngine(search);
const documents = buildCorpus();
checkAgainstCommitted(documents);
const index = engine.openSearchIndex({ directory: null });
putDocuments(index, documents);
const chunks = chunksOf(engine, index);
index.close();
if (documents.length < MIN_DOCUMENTS || chunks.length < MIN_CHUNKS) throw new Error(`the corpus is too small: ${documents.length} documents, ${chunks.length} chunks`);

const byKey = new Map(documents.map((document) => [document.key, document]));
const eligible = chunks.filter((chunk) => mayBeTarget(engine, chunkText(byKey.get(chunk.key), chunk)));
const targets = [];
for (const { kind, development, heldOut } of QUOTAS) {
  const ofKind = eligible.filter((chunk) => byKey.get(chunk.key).kind === kind);
  const random = new Random(seedFor(SEED, `targets ${kind}`));
  // One target a document at most: a document is drawn, then one of its eligible chunks.
  const keys = random.shuffled([...new Set(ofKind.map((chunk) => chunk.key))].sort());
  if (keys.length < development + heldOut) throw new Error(`${kind}: ${keys.length} documents with a chunk that may be a target, ${development + heldOut} wanted`);
  const all = chunks.filter((chunk) => byKey.get(chunk.key).kind === kind).length;
  console.log(`${kind}: ${all} chunks, ${ofKind.length} may be a target, in ${keys.length} documents`);
  keys.slice(0, development + heldOut).forEach((key, number) => {
    const inDocument = ofKind.filter((chunk) => chunk.key === key);
    const { digest, start, length } = inDocument[random.below(inDocument.length)];
    targets.push({ split: number < development ? 'development' : 'held-out', kind, key, digest, start, length });
  });
}
const width = String(targets.length).length;
writeFileSync(TARGETS_FILE, `${JSON.stringify(targets.map((target, number) => ({ id: `t${String(number + 1).padStart(width, '0')}`, ...target })), null, 1)}\n`);
console.log(`${documents.length} documents, ${chunks.length} chunks, ${eligible.length} may be a target; ${targets.length} targets written`);
