/**
 * Checks the committed questions against their targets and the session's documents; exits with 1 on a fault.
 *
 *   node check-questions.mjs --search PI_SEARCH_PACKAGE
 */
import { namedArguments } from '../semantic-check/arguments.mjs';
import { loadEngine } from '../semantic-check/engine.mjs';
import { SessionTexts, loadSample } from './corpus-sample.mjs';
import { checkedQuestions } from './questions.mjs';

const { search } = namedArguments(process.argv.slice(2), ['search'], 'usage: node check-questions.mjs --search PI_SEARCH_PACKAGE');
const engine = await loadEngine(search);
const sample = loadSample(engine);
const { questions, dropped, faults } = checkedQuestions(engine, sample, new SessionTexts(sample));
for (const fault of faults) console.log(fault);
console.log(`${questions.length} questions, ${dropped.length} targets dropped, ${faults.length} faults`);
process.exitCode = faults.length === 0 ? 0 : 1;
