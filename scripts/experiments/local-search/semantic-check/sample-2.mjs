/**
 * Draws the 200 targets of the second check by its seed and writes targets-2.json: for each kind, documents that
 * hold a chunk that may be a target and that held no target of the first check, in an order drawn by the seed; the
 * first of a kind go to set P, the next to set R. Run once, before any question of the second check is written.
 *
 *   node sample-2.mjs --search PI_SEARCH_PACKAGE
 */
import { writeFileSync } from 'node:fs';

import { namedArguments } from './arguments.mjs';
import { chunkText } from './chunks.mjs';
import { corpusIn } from './corpus-index.mjs';
import { loadEngine } from './engine.mjs';
import { Random, seedFor } from './random.mjs';
import { QUOTAS_2, SEED_2, SETS, TARGETS_2_FILE } from './settings-2.mjs';
import { mayBeTarget } from './targets.mjs';

const { search } = namedArguments(process.argv.slice(2), ['search'], 'usage: node sample-2.mjs --search PI_SEARCH_PACKAGE');
const engine = await loadEngine(search);
const index = engine.openSearchIndex({ directory: null });
const { documents, chunks, targets: first } = corpusIn(engine, index);
index.close();

const byKey = new Map(documents.map((document) => [document.key, document]));
const taken = new Set(first.map((target) => target.key));
const eligible = chunks.filter((chunk) => !taken.has(chunk.key) && mayBeTarget(engine, chunkText(byKey.get(chunk.key), chunk)));
const targets = [];
for (const { kind, each } of QUOTAS_2) {
  const ofKind = eligible.filter((chunk) => byKey.get(chunk.key).kind === kind);
  const random = new Random(seedFor(SEED_2, `targets ${kind}`));
  const keys = random.shuffled([...new Set(ofKind.map((chunk) => chunk.key))].sort());
  const wanted = SETS.length * each;
  if (keys.length < wanted) throw new Error(`${kind}: ${keys.length} documents with a chunk that may be a target and without a target of the first check, ${wanted} wanted`);
  console.log(`${kind}: ${ofKind.length} chunks may be a target, in ${keys.length} documents without a target of the first check`);
  keys.slice(0, wanted).forEach((key, number) => {
    const inDocument = ofKind.filter((chunk) => chunk.key === key);
    const { digest, start, length } = inDocument[random.below(inDocument.length)];
    targets.push({ split: SETS[Math.floor(number / each)], kind, key, digest, start, length });
  });
}
const bySet = SETS.flatMap((set) => targets.filter((target) => target.split === set));
const width = String(bySet.length).length;
writeFileSync(TARGETS_2_FILE, `${JSON.stringify(bySet.map((target, number) => ({ id: `u${String(number + 1).padStart(width, '0')}`, ...target })), null, 1)}\n`);
console.log(`${bySet.length} targets written: ${SETS.map((set) => `${bySet.filter((target) => target.split === set).length} in ${set}`).join(', ')}`);
