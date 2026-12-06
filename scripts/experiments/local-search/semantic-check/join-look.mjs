/**
 * A look after the run of the second check, no part of the addendum: what the first page of `hybrid` is made of.
 * The join gives a chunk the sum, over the legs that returned it, of 1 / (60 + its rank in that leg), so a chunk
 * that one leg alone returned scores at most 1 / 61, and a higher score means that both legs returned the chunk.
 * From the traces alone.
 *
 *   node join-look.mjs --group set-p|set-r|first-held-out
 */
import { namedArguments } from './arguments.mjs';
import { readJson } from './corpus.mjs';
import { traceFile2 } from './measure-2.mjs';

/** The engine's constant of the join (RECIPROCAL_RANK_CONSTANT), and the best score of a chunk of one leg alone. */
const RECIPROCAL_RANK_CONSTANT = 60;
const BEST_OF_ONE_LEG = 1 / (RECIPROCAL_RANK_CONSTANT + 1);
/** Scores are sums of two quotients: a margin above rounding tells a sum from the single best quotient. */
const MARGIN = 1e-9;

const { group } = namedArguments(process.argv.slice(2), ['group'], 'usage: node join-look.mjs --group set-p|set-r|first-held-out');
const trace = readJson(traceFile2(group));
const mean = (values) => values.reduce((total, value) => total + value, 0) / values.length;
const same = (left, right) => left.key === right.key && left.start === right.start;
const onPage = (question, arm, hit) => question[arm].hits.some((other) => same(other, hit));
const sizes = trace.questions.map((question) => question.hybrid.hits.length);
const ofBoth = trace.questions.map((question) => question.hybrid.hits.filter((hit) => hit.score > BEST_OF_ONE_LEG + MARGIN).length);
const fromSemantic = trace.questions.map((question) => question.hybrid.hits.filter((hit) => onPage(question, 'semantic', hit)).length);
const fromAnyWords = trace.questions.map((question) => question.hybrid.hits.filter((hit) => onPage(question, 'anyWords', hit)).length);
const firstOfSemantic = trace.questions.filter((question) => question.semantic.hits.length > 0 && onPage(question, 'hybrid', question.semantic.hits[0])).length;
console.log(`${group}: ${trace.questions.length} questions; hits on a page of hybrid, mean ${mean(sizes).toFixed(1)}`);
console.log(`  of them, chunks that both legs returned (score above 1/${RECIPROCAL_RANK_CONSTANT + 1}): mean ${mean(ofBoth).toFixed(1)}`);
console.log(`  of them, chunks that are on the first page of semantic: mean ${mean(fromSemantic).toFixed(1)}; on the first page of anyWords: mean ${mean(fromAnyWords).toFixed(1)}`);
console.log(`  questions whose first hit of semantic is on the page of hybrid: ${firstOfSemantic}`);
