/**
 * The figures of a run of the second check, from its trace alone (results/second-GROUP.json): recall of the four
 * arms with intervals, the paired figures, the controls, the secondary figures and, for set P, what the first
 * check's rule yields. No service and no corpus is needed.
 *
 *   node measure-2.mjs --group set-p|set-r|first-held-out|smoke
 */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { namedArguments } from './arguments.mjs';
import { readJson } from './corpus.mjs';
import { Random, seedFor } from './random.mjs';
import { SEED_2, SET_P, SHARED_WORD_UNITS } from './settings-2.mjs';
import {
  BOOTSTRAP_RESAMPLES, INTERVAL_HIGH, INTERVAL_LOW, NEGATIVE_CONTROL_AT_MOST, PAGE_LIMIT, POSITIVE_CONTROL_AT_LEAST, PROCEED_LOWER_END_ABOVE,
  PROCEED_RECALL, QUOTAS, RECALL_DEPTHS, STOP_UPPER_END_BELOW,
} from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
export const GROUP_SMOKE = 'smoke';
export const GROUP_FIRST_HELD_OUT = 'first-held-out';
export const traceFile2 = (group) => join(HERE, 'results', `second-${group}.json`);
const LEVELS = ['document', 'chunk'];
const ARMS = ['words', 'anyWords', 'semantic', 'hybrid'];
/** The arms that rank a question without needing all its words: the chance control and the secondary figures. */
const RANKING_ARMS = ['anyWords', 'semantic', 'hybrid'];
const RULE_ARMS = ['semantic', 'hybrid'];
const PAIRS = [['hybrid', 'semantic'], ['hybrid', 'anyWords']];

const mean = (values) => values.reduce((total, value) => total + value, 0) / values.length;
const median = (values) => [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];
const percent = (share) => `${(100 * share).toFixed(1)} %`;
const signed = (share) => `${share >= 0 ? '+' : ''}${(100 * share).toFixed(1)}`;

/** Whether `target` is among the first `depth` of `hits`: any chunk of its document, or the chunk itself. */
function found(hits, target, level, depth) {
  return hits.slice(0, depth).some((hit) => hit.key === target.key && (level === 'document' || (hit.start === target.start && hit.length === target.length)));
}
/** The resamples of `count` questions: BOOTSTRAP_RESAMPLES rows of `count` indices. */
function resamples(count) {
  const random = new Random(seedFor(SEED_2, 'bootstrap'));
  return Array.from({ length: BOOTSTRAP_RESAMPLES }, () => Array.from({ length: count }, () => random.below(count)));
}
const ends = (values) => { const sorted = [...values].sort((a, b) => a - b); return { low: sorted[Math.floor(INTERVAL_LOW * sorted.length)], high: sorted[Math.ceil(INTERVAL_HIGH * sorted.length) - 1] }; };
const shareOver = (flags, row) => row.reduce((total, at) => total + (flags[at] ? 1 : 0), 0) / row.length;
/** The share of `flags` that are true, with its interval by the percentiles of the resampled shares. */
function share(flags, drawn) {
  return { count: flags.filter(Boolean).length, of: flags.length, share: mean(flags.map(Number)), ...ends(drawn.map((row) => shareOver(flags, row))) };
}
const shown = ({ count, of, share: value, low, high }) => `${percent(value)} (${count} of ${of}; ${percent(low)} to ${percent(high)})`;

/** For each question the question whose target it is measured against in the chance control: the next one in an
 *  order drawn by the seed, the last one's being the first. */
function controlPartners(count, group) {
  const order = new Random(seedFor(SEED_2, `negative control ${group}`)).shuffled(Array.from({ length: count }, (_, at) => at));
  const partners = new Array(count);
  order.forEach((at, place) => { partners[at] = order[(place + 1) % count]; });
  return partners;
}

/** What the rule of the first check yields. */
function ruling(main, negative, positive) {
  if (negative.share > NEGATIVE_CONTROL_AT_MOST || positive.share < POSITIVE_CONTROL_AT_LEAST) return 'invalid: a control is outside its bound';
  if (RULE_ARMS.some((arm) => main[arm].share >= PROCEED_RECALL && main[arm].low > PROCEED_LOWER_END_ABOVE)) return 'proceed';
  if (RULE_ARMS.every((arm) => main[arm].high < STOP_UPPER_END_BELOW)) return 'stop';
  return 'undecided';
}

/** The figures of a trace, as lines of text. */
export function report(trace) {
  const questions = trace.questions;
  const drawn = resamples(questions.length);
  const hitsOf = (question, ranking) => (question[ranking].refused === undefined ? question[ranking].hits : []);
  const flags = (ranking, level, depth) => questions.map((question) => found(hitsOf(question, ranking), question, level, depth));
  const every = () => true;
  const recallOf = (ranking, level, depth, subset) => {
    const kept = questions.filter(subset);
    return share(kept.map((question) => found(hitsOf(question, ranking), question, level, depth)), subset === every ? drawn : resamples(kept.length));
  };
  const lines = [];
  lines.push(`group ${trace.group}: ${questions.length} questions, ${trace.dropped} targets dropped, ${questions.filter((question) => question.rewrites > 0).length} questions written again; written by ${trace.author}`);
  lines.push(`corpus: ${trace.corpus.documents} documents, ${trace.corpus.chunks} chunks; engine ${trace.engine.package}, worktree at ${trace.engine.worktreeCommit}`);
  lines.push(`manifest id (the space of the vectors) ${trace.space}, ${trace.dimensions} dimensions, adopted ${trace.adoptedAt}; ran ${trace.ranAt}`);
  lines.push(`embedding: ${trace.embedding.chunks} chunks in ${trace.embedding.seconds.toFixed(1)} s (${trace.embedding.chunksPerSecond.toFixed(0)} chunks a second), ${trace.embedding.steps} steps; the graph held every vector ${trace.embedding.secondsUntilGraph.toFixed(1)} s after the first step`);
  lines.push(`host: ${trace.host.processors} processors, load average ${trace.host.loadAtStart.join(' / ')} at the start, ${trace.host.loadAtEnd.join(' / ')} at the end`);
  lines.push('');
  lines.push('recall (share of the questions whose target is among the first hits; 95 % interval by bootstrap)');
  for (const level of LEVELS) for (const arm of [...ARMS, 'exact']) lines.push(`  ${level.padEnd(8)} ${arm.padEnd(8)} ${RECALL_DEPTHS.map((depth) => `at ${depth}: ${shown(recallOf(arm, level, depth, every))}`).join(' | ')}`);
  lines.push(`refused questions: ${ARMS.map((arm) => `${arm} ${questions.filter((question) => question[arm].refused !== undefined).length}`).join(', ')}`);
  lines.push(`questions for which the arm matched any chunk at all: ${['words', 'anyWords'].map((arm) => `${arm} ${questions.filter((question) => hitsOf(question, arm).length > 0).length}`).join(', ')}`);

  lines.push('');
  lines.push(`paired figures at ${PAGE_LIMIT}`);
  for (const level of LEVELS) for (const [left, right] of PAIRS) {
    const a = flags(left, level, PAGE_LIMIT), b = flags(right, level, PAGE_LIMIT);
    const only = (one, other) => one.filter((flag, at) => flag && !other[at]).length;
    const difference = ends(drawn.map((row) => shareOver(a, row) - shareOver(b, row)));
    lines.push(`  ${level.padEnd(8)} ${left} and not ${right}: ${only(a, b)}; ${right} and not ${left}: ${only(b, a)}; both ${a.filter((flag, at) => flag && b[at]).length}; neither ${a.filter((flag, at) => !flag && !b[at]).length}; difference ${signed(mean(a.map(Number)) - mean(b.map(Number)))} points (${signed(difference.low)} to ${signed(difference.high)})`);
  }

  const partners = controlPartners(questions.length, trace.group);
  const chances = Object.fromEntries(RANKING_ARMS.map((arm) => [arm, share(questions.map((question, at) => found(hitsOf(question, arm), questions[partners[at]], 'document', PAGE_LIMIT)), drawn)]));
  const chance = RANKING_ARMS.map((arm) => chances[arm]).reduce((worst, one) => (one.share > worst.share ? one : worst));
  const quoting = share(flags('lookupWords', 'document', PAGE_LIMIT), drawn);
  lines.push('');
  lines.push('controls');
  for (const arm of RANKING_ARMS) lines.push(`  chance, ${arm}: ${shown(chances[arm])}`);
  lines.push(`  chance (the largest): ${percent(chance.share)}; bound: at most ${percent(NEGATIVE_CONTROL_AT_MOST)}`);
  lines.push(`  quoting questions (lookup queries through words, document, at ${PAGE_LIMIT}): ${shown(quoting)}; bound: at least ${percent(POSITIVE_CONTROL_AT_LEAST)}`);
  const kept = questions.map((question) => question.exact.hits.filter((hit) => hitsOf(question, 'semantic').some((other) => other.key === hit.key && other.start === hit.start)).length / question.exact.hits.length);
  lines.push(`  graph: agreement at ${PAGE_LIMIT} of a graph built over the stored vectors ${percent(trace.graphAgreement)}; share of the ${PAGE_LIMIT} nearest by the exact ranking that the page of semantic holds ${percent(mean(kept))}`);

  lines.push('');
  lines.push(`secondary: recall at ${PAGE_LIMIT}, document, by kind of output`);
  for (const { kind } of QUOTAS) lines.push(`  ${kind.padEnd(8)} ${RANKING_ARMS.map((arm) => `${arm} ${shown(recallOf(arm, 'document', PAGE_LIMIT, (question) => question.kind === kind))}`).join('; ')}`);
  const counts = new Map();
  for (const question of questions) counts.set(question.sharedLong.length, (counts.get(question.sharedLong.length) ?? 0) + 1);
  const middle = median(questions.map((question) => question.sharedLong.length));
  lines.push(`secondary: words of ${SHARED_WORD_UNITS} units or more that a question shares with its target chunk (shared words: questions): ${[...counts].sort(([a], [b]) => a - b).map(([sharedWords, count]) => `${sharedWords}: ${count}`).join(', ')}; median ${middle}`);
  for (const [name, subset] of [[`at most ${middle}`, (question) => question.sharedLong.length <= middle], [`more than ${middle}`, (question) => question.sharedLong.length > middle]]) {
    if (questions.filter(subset).length > 0) lines.push(`  questions that share ${name}: ${RANKING_ARMS.map((arm) => `${arm} ${shown(recallOf(arm, 'document', PAGE_LIMIT, subset))}`).join('; ')}`);
  }
  const far = (question) => question.nearWords.length === 0;
  lines.push(`secondary: ${questions.filter((question) => !far(question)).length} questions have a word of five letters or more that shares its first five letters with a word of the target chunk`);
  if (questions.filter(far).length > 0) lines.push(`  over the ${questions.filter(far).length} questions without one: ${RANKING_ARMS.map((arm) => `${arm} ${shown(recallOf(arm, 'document', PAGE_LIMIT, far))}`).join('; ')}`);
  lines.push('secondary: the lookup queries, document');
  for (const ranking of ['lookupWords', 'lookupAnyWords', 'lookupHybrid']) lines.push(`  ${ranking.padEnd(14)} at 1: ${shown(share(flags(ranking, 'document', 1), drawn))} | at ${PAGE_LIMIT}: ${shown(share(flags(ranking, 'document', PAGE_LIMIT), drawn))}`);
  lines.push('');
  lines.push(`time of a query, median: ${[...ARMS, 'lookupWords', 'lookupHybrid'].map((ranking) => `${ranking} ${median(questions.map((question) => question[ranking].milliseconds)).toFixed(1)} ms`).join(', ')} (semantic and hybrid include the request for the query's vector)`);

  lines.push('');
  if (trace.group === SET_P) {
    const main = Object.fromEntries(RULE_ARMS.map((arm) => [arm, recallOf(arm, 'document', PAGE_LIMIT, every)]));
    lines.push(`the first check's rule, applied for comparison (it decides nothing now): ${ruling(main, chance, quoting)}`);
  } else {
    lines.push('no rule is applied to this group');
  }
  return lines;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { group } = namedArguments(process.argv.slice(2), ['group'], 'usage: node measure-2.mjs --group set-p|set-r|first-held-out|smoke');
  for (const line of report(readJson(traceFile2(group)))) console.log(line);
}
