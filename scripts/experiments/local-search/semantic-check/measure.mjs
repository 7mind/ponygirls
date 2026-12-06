/**
 * The figures of a run, from its trace alone (results/SPLIT.json): recall with intervals, the three controls, the
 * secondary figures and what the rule yields. No service and no corpus is needed.
 *
 *   node measure.mjs --split development|held-out
 */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { namedArguments } from './arguments.mjs';
import { readJson } from './corpus.mjs';
import { Random, seedFor } from './random.mjs';
import {
  BOOTSTRAP_RESAMPLES, INTERVAL_HIGH, INTERVAL_LOW, NEGATIVE_CONTROL_AT_MOST, PAGE_LIMIT, POSITIVE_CONTROL_AT_LEAST, PROCEED_LOWER_END_ABOVE,
  PROCEED_RECALL, QUOTAS, RECALL_DEPTHS, SEED, STOP_UPPER_END_BELOW,
} from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
export const traceFile = (split) => join(HERE, 'results', `${split}.json`);
const HELD_OUT = 'held-out';
const LEVELS = ['document', 'chunk'];
const MODES = ['semantic', 'hybrid'];

const mean = (values) => values.reduce((total, value) => total + value, 0) / values.length;
const median = (values) => [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];
const percent = (share) => `${(100 * share).toFixed(1)} %`;

/** Whether `target` is among the first `depth` of `hits`: any chunk of its document, or the chunk itself. A
 *  ranking that the engine refused has no hits. */
function found(hits, target, level, depth) {
  return hits.slice(0, depth).some((hit) => hit.key === target.key && (level === 'document' || (hit.start === target.start && hit.length === target.length)));
}

/** The resamples of `count` questions: BOOTSTRAP_RESAMPLES rows of `count` indices, the same for every measure. */
function resamples(count) {
  const random = new Random(seedFor(SEED, 'bootstrap'));
  return Array.from({ length: BOOTSTRAP_RESAMPLES }, () => Array.from({ length: count }, () => random.below(count)));
}

/** The share of `flags` that are true, with its interval by the percentiles of the resampled shares. */
function share(flags, drawn) {
  const shares = drawn.map((row) => row.reduce((total, at) => total + (flags[at] ? 1 : 0), 0) / row.length).sort((a, b) => a - b);
  return {
    count: flags.filter(Boolean).length, of: flags.length, share: mean(flags.map(Number)),
    low: shares[Math.floor(INTERVAL_LOW * shares.length)], high: shares[Math.ceil(INTERVAL_HIGH * shares.length) - 1],
  };
}
const shown = ({ count, of, share: value, low, high }) => `${percent(value)} (${count} of ${of}; ${percent(low)} to ${percent(high)})`;

/** For each question the question whose target it is measured against in the negative control: the next one in an
 *  order drawn by the seed, the last one's being the first. */
function controlPartners(count) {
  const order = new Random(seedFor(SEED, 'negative control')).shuffled(Array.from({ length: count }, (_, at) => at));
  const partners = new Array(count);
  order.forEach((at, place) => { partners[at] = order[(place + 1) % count]; });
  return partners;
}

/** What the rule of the protocol yields for the held-out questions. */
function ruling(main, negative, positive) {
  if (negative.share > NEGATIVE_CONTROL_AT_MOST || positive.share < POSITIVE_CONTROL_AT_LEAST) return 'invalid: a control is outside its bound';
  if (MODES.some((mode) => main[mode].share >= PROCEED_RECALL && main[mode].low > PROCEED_LOWER_END_ABOVE)) return 'proceed';
  if (MODES.every((mode) => main[mode].high < STOP_UPPER_END_BELOW)) return 'stop';
  return 'undecided';
}

/** The figures of a trace, as lines of text. */
export function report(trace) {
  const questions = trace.questions;
  const drawn = resamples(questions.length);
  const hitsOf = (question, ranking) => (question[ranking].refused === undefined ? question[ranking].hits : []);
  const recall = (ranking, level, depth, subset) => share(questions.filter(subset).map((question) => found(hitsOf(question, ranking), question, level, depth)), subset === every ? drawn : resamples(questions.filter(subset).length));
  const every = () => true;
  const lines = [];
  lines.push(`split ${trace.split}: ${questions.length} questions, ${trace.dropped} targets dropped, ${questions.filter((question) => question.rewrites > 0).length} questions written again; written by ${trace.author}`);
  lines.push(`corpus: ${trace.corpus.documents} documents, ${trace.corpus.chunks} chunks; manifest id (the space of the vectors) ${trace.space}, ${trace.dimensions} dimensions, adopted ${trace.adoptedAt}`);
  lines.push(`embedding: ${trace.embedding.chunks} chunks in ${trace.embedding.seconds.toFixed(1)} s (${trace.embedding.chunksPerSecond.toFixed(0)} chunks a second), ${trace.embedding.steps} steps, ${trace.embedding.failedRequests} failed requests; the graph held every vector ${trace.embedding.secondsUntilGraph.toFixed(1)} s after the first step`);
  lines.push(`host: ${trace.host.processors} processors, load average ${trace.host.loadAtStart.join(' / ')} at the start, ${trace.host.loadAtEnd.join(' / ')} at the end`);
  lines.push('');
  lines.push('recall (share of the questions whose target is among the first hits; 95 % interval by bootstrap)');
  for (const level of LEVELS) for (const ranking of [...MODES, 'exact']) for (const depth of RECALL_DEPTHS) lines.push(`  ${level.padEnd(8)} ${ranking.padEnd(8)} at ${String(depth).padStart(2)}: ${shown(recall(ranking, level, depth, every))}`);
  lines.push('');
  lines.push(`refused questions: ${MODES.map((mode) => `${mode} ${questions.filter((question) => question[mode].refused !== undefined).length}`).join(', ')}`);

  const partners = controlPartners(questions.length);
  const negativeOf = (mode) => share(questions.map((question, at) => found(hitsOf(question, mode), questions[partners[at]], 'document', PAGE_LIMIT)), drawn);
  const negatives = Object.fromEntries(MODES.map((mode) => [mode, negativeOf(mode)]));
  const negative = MODES.map((mode) => negatives[mode]).reduce((worst, one) => (one.share > worst.share ? one : worst));
  const positive = share(questions.map((question) => found(hitsOf(question, 'lookup'), question, 'document', PAGE_LIMIT)), drawn);
  lines.push('');
  lines.push('controls');
  for (const mode of MODES) lines.push(`  negative, ${mode}: ${shown(negatives[mode])}`);
  lines.push(`  negative (the larger): ${percent(negative.share)}; bound: at most ${percent(NEGATIVE_CONTROL_AT_MOST)}`);
  lines.push(`  positive (lookup queries through words, document, at ${PAGE_LIMIT}): ${shown(positive)}; bound: at least ${percent(POSITIVE_CONTROL_AT_LEAST)}`);
  lines.push(`  positive at the level of the chunk: ${shown(share(questions.map((question) => found(hitsOf(question, 'lookup'), question, 'chunk', PAGE_LIMIT)), drawn))}`);
  const kept = questions.map((question) => { const exact = question.exact.hits; return exact.filter((hit) => hitsOf(question, 'semantic').some((other) => other.key === hit.key && other.start === hit.start)).length / exact.length; });
  lines.push(`  graph: agreement at ${PAGE_LIMIT} of a graph built over the stored vectors ${percent(trace.graphAgreement)}; share of the ${PAGE_LIMIT} nearest by the exact ranking that the page of semantic holds ${percent(mean(kept))}`);

  lines.push('');
  lines.push(`secondary: recall at ${PAGE_LIMIT}, document, by kind of output`);
  for (const { kind } of QUOTAS) lines.push(`  ${kind.padEnd(8)} ${MODES.map((mode) => `${mode} ${shown(recall(mode, 'document', PAGE_LIMIT, (question) => question.kind === kind))}`).join('; ')}`);
  const wordFound = questions.filter((question) => found(hitsOf(question, 'wordsOfQuestion'), question, 'document', PAGE_LIMIT)).length;
  const wordMatched = questions.filter((question) => hitsOf(question, 'wordsOfQuestion').length > 0).length;
  lines.push(`secondary: the word search with the paraphrase question finds the target's document for ${wordFound} questions; it matches any chunk at all for ${wordMatched}`);
  const far = (question) => question.nearWords.length === 0;
  lines.push(`secondary: ${questions.filter((question) => !far(question)).length} questions have a word of five letters or more that shares its first five letters with a word of the target chunk`);
  for (const mode of MODES) lines.push(`  recall at ${PAGE_LIMIT}, document, ${mode}, over the ${questions.filter(far).length} questions without one: ${shown(recall(mode, 'document', PAGE_LIMIT, far))}`);
  lines.push('');
  lines.push(`time of a query, median: ${[...MODES, 'lookup'].map((ranking) => `${ranking} ${median(questions.map((question) => question[ranking].milliseconds)).toFixed(1)} ms`).join(', ')} (semantic and hybrid include the request for the query's vector)`);

  if (trace.split === HELD_OUT) {
    const main = Object.fromEntries(MODES.map((mode) => [mode, recall(mode, 'document', PAGE_LIMIT, every)]));
    lines.push('');
    lines.push(`the rule: ${ruling(main, negative, positive)}`);
  } else {
    lines.push('');
    lines.push('the rule reads the held-out questions only');
  }
  return lines;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { split } = namedArguments(process.argv.slice(2), ['split'], 'usage: node measure.mjs --split development|held-out');
  for (const line of report(readJson(traceFile(split)))) console.log(line);
}
