/**
 * The mechanical check of the committed questions: no word of a paraphrase question occurs in its target chunk,
 * apart from the function words; a lookup query is one to three words of the chunk.
 *
 *   node check-questions.mjs --search PI_SEARCH_PACKAGE --split development|held-out
 */
import { namedArguments } from './arguments.mjs';
import { corpusIn } from './corpus-index.mjs';
import { loadEngine } from './engine.mjs';
import { SPLITS, checkedQuestions } from './questions.mjs';

const USAGE = `usage: node check-questions.mjs --search PI_SEARCH_PACKAGE --split ${SPLITS.join('|')}`;
const { search, split } = namedArguments(process.argv.slice(2), ['search', 'split'], USAGE);
if (!SPLITS.includes(split)) throw new Error(USAGE);
const engine = await loadEngine(search);
const index = engine.openSearchIndex({ directory: null });
const { targets } = corpusIn(engine, index);
index.close();
const { questions, dropped, faults } = checkedQuestions(engine, split, targets);
for (const fault of faults) console.log(fault);
console.log(`${split}: ${questions.length} questions, ${dropped.length} targets dropped, ${faults.length} faults`);
process.exitCode = faults.length === 0 ? 0 : 1;
