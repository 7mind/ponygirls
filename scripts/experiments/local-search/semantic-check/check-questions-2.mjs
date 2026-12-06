/**
 * The mechanical check of the committed questions of the second check, and the distribution of the long words a
 * set's questions share with their target chunks.
 *
 *   node check-questions-2.mjs --search PI_SEARCH_PACKAGE --set set-p|set-r
 */
import { namedArguments } from './arguments.mjs';
import { corpusIn } from './corpus-index.mjs';
import { loadEngine } from './engine.mjs';
import { checkedSet, sharedDistribution } from './questions-2.mjs';
import { SETS, SHARED_WORD_UNITS, TARGETS_2_FILE } from './settings-2.mjs';
import { targetsIn } from './targets.mjs';

const USAGE = `usage: node check-questions-2.mjs --search PI_SEARCH_PACKAGE --set ${SETS.join('|')}`;
const { search, set } = namedArguments(process.argv.slice(2), ['search', 'set'], USAGE);
if (!SETS.includes(set)) throw new Error(USAGE);
const engine = await loadEngine(search);
const index = engine.openSearchIndex({ directory: null });
const { documents, chunks } = corpusIn(engine, index);
index.close();
const { questions, dropped, faults } = checkedSet(engine, set, targetsIn(TARGETS_2_FILE, documents, chunks));
for (const fault of faults) console.log(fault);
console.log(`${set}: ${questions.length} questions, ${dropped.length} targets dropped, ${faults.length} faults`);
console.log(`words of ${SHARED_WORD_UNITS} units or more shared with the target chunk: ${sharedDistribution(questions).map(([shared, count]) => `${shared}: ${count}`).join(', ')}`);
process.exitCode = faults.length === 0 ? 0 : 1;
