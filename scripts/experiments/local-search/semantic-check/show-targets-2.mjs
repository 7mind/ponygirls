/**
 * Prints target chunks of the second check, for whoever writes the questions: the command of the document and the
 * text of the chunk.
 *
 *   node show-targets-2.mjs --search PI_SEARCH_PACKAGE --from u001 --count 10
 */
import { namedArguments } from './arguments.mjs';
import { corpusIn } from './corpus-index.mjs';
import { loadEngine } from './engine.mjs';
import { TARGETS_2_FILE } from './settings-2.mjs';
import { targetsIn } from './targets.mjs';

const { search, from, count } = namedArguments(process.argv.slice(2), ['search', 'from', 'count'], 'usage: node show-targets-2.mjs --search PI_SEARCH_PACKAGE --from TARGET --count NUMBER');
const engine = await loadEngine(search);
const index = engine.openSearchIndex({ directory: null });
const { documents, chunks } = corpusIn(engine, index);
index.close();
const targets = targetsIn(TARGETS_2_FILE, documents, chunks);
const commandOf = new Map(documents.map((document) => [document.key, document.command]));
const first = targets.findIndex((target) => target.id === from);
if (first < 0) throw new Error(`no target ${from}`);
for (const target of targets.slice(first, first + Number(count))) {
  console.log(`===== ${target.id} ${target.split} ${target.kind} | ${commandOf.get(target.key)} | units ${target.start}+${target.length}`);
  console.log(target.text);
}
