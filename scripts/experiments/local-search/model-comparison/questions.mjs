/** The questions as committed, and the mechanical check of each against its target and against the session's documents. */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readJson } from '../semantic-check/corpus.mjs';
import { sharedWords } from '../semantic-check/questions.mjs';
import { MAX_REWRITES } from '../semantic-check/settings.mjs';
import { CLASSES, FORBIDDEN_RUN_WORDS, HALF_QUOTAS, MAX_QUESTION_UNITS, MIN_GOLD_UNITS, PRESENT_CLASSES, SPLITS } from './settings.mjs';
import { holdsToken } from './tokens.mjs';

export const QUESTIONS_FILE = join(dirname(fileURLToPath(import.meta.url)), 'questions.json');
const QUESTION_MARK = '?';

/** The first run of FORBIDDEN_RUN_WORDS words that a question has in common with a passage, by the engine's words, or null. */
export function sharedRun(engine, question, passage) {
  const asked = engine.words(question);
  const held = new Set();
  const words = engine.words(passage);
  for (let at = 0; at + FORBIDDEN_RUN_WORDS <= words.length; at++) held.add(words.slice(at, at + FORBIDDEN_RUN_WORDS).join(' '));
  for (let at = 0; at + FORBIDDEN_RUN_WORDS <= asked.length; at++) {
    const run = asked.slice(at, at + FORBIDDEN_RUN_WORDS).join(' ');
    if (held.has(run)) return run;
  }
  return null;
}

/** Why a question's wording breaks the rule of its class against the chunk of its target, or null. */
function wordingFault(engine, klass, { question, literal }, chunk) {
  if (klass === 'L') {
    if (typeof literal !== 'string' || literal.length === 0) return 'names no literal';
    if (!chunk.includes(literal)) return 'names a literal that the chunk does not hold';
    return question.includes(literal) ? null : 'does not hold its literal';
  }
  if (klass === 'Rp') {
    const shared = sharedWords(engine, question, chunk);
    return shared.length === 0 ? null : `shares with its chunk: ${shared.join(', ')}`;
  }
  const run = sharedRun(engine, question, chunk);
  return run === null ? null : `shares the run "${run}" with its chunk`;
}

/**
 * The committed questions with their targets, checked. The file holds `author`, `questions` (`target`, `class`,
 * `split`, `replaces`, `question`, `gold`, for class L `literal`, and `failed`: earlier wordings of class Rp that
 * failed the word rule) and `dropped` (`target`, `reason`). Returns the faults; an empty list means:
 *
 * - every drawn target is asked or dropped, a dropped one is replaced by the next spare of its pool and kind in the
 *   drawn order, which takes its class and split, and every half of a class has its quota of each kind;
 * - a question is one sentence within its bound and keeps the rule of its class;
 * - a gold token is long enough, is not held by the question, is held by the target chunk, and is held by no other
 *   document of the session (class N: by no document of the session at all).
 */
export function checkedQuestions(engine, sample, texts) {
  const file = readJson(QUESTIONS_FILE);
  const byId = new Map(sample.targets.map((target) => [target.id, target]));
  const faults = [];
  const dropped = new Map(file.dropped.map(({ target, reason }) => [target, reason]));
  const used = new Set();
  const questions = [];
  // The spare that stands for a dropped target: of each pool and kind, the spares are taken in their order.
  const nextSpare = new Map();
  const replacements = new Map();
  for (const id of dropped.keys()) {
    const target = byId.get(id);
    if (target === undefined || target.spare !== null && !replacements.has(id) && ![...replacements.values()].includes(id)) { if (target === undefined) faults.push(`${id}: dropped, and no target`); }
  }
  // Dropped targets are replaced in the order of their ids; a spare that is itself dropped is passed over.
  for (const id of [...dropped.keys()].sort()) {
    const target = byId.get(id);
    if (target === undefined || target.spare !== null) continue;
    const pool = `${target.pool} ${target.kind}`;
    const spares = sample.targets.filter((candidate) => candidate.pool === target.pool && candidate.kind === target.kind && candidate.spare !== null).sort((left, right) => left.spare - right.spare);
    let at = nextSpare.has(pool) ? nextSpare.get(pool) : 0;
    while (at < spares.length && dropped.has(spares[at].id)) at++;
    if (at >= spares.length) { faults.push(`${id}: no spare left for ${pool}`); continue; }
    replacements.set(id, spares[at].id);
    nextSpare.set(pool, at + 1);
  }
  const standsFor = new Map([...replacements].map(([droppedId, spareId]) => [spareId, droppedId]));
  for (const entry of file.questions) {
    const { target: id, question, gold, failed } = entry;
    const target = byId.get(id);
    if (target === undefined) { faults.push(`${id}: no target`); continue; }
    if (used.has(id)) faults.push(`${id}: asked twice`);
    used.add(id);
    if (dropped.has(id)) faults.push(`${id}: asked and dropped`);
    const origin = target.spare === null ? target : byId.get(standsFor.get(id));
    if (origin === undefined) { faults.push(`${id}: a spare that stands for no dropped target`); continue; }
    if ((target.spare === null ? null : origin.id) !== entry.replaces) faults.push(`${id}: replaces ${entry.replaces}, by the order of the spares ${target.spare === null ? null : origin.id}`);
    if (entry.class !== origin.class || entry.split !== origin.split) faults.push(`${id}: is of ${entry.class} ${entry.split}, its target of ${origin.class} ${origin.split}`);
    if (question.trim() !== question || question.length === 0 || question.length > MAX_QUESTION_UNITS) faults.push(`${id}: the question is empty, padded or too long`);
    if (question.indexOf(QUESTION_MARK) !== question.length - 1) faults.push(`${id}: the question does not end with its one question mark`);
    const fault = wordingFault(engine, origin.class, entry, target.text);
    if (fault !== null) faults.push(`${id}: the question ${fault}`);
    if (origin.class !== 'Rp' && failed.length > 0) faults.push(`${id}: a question of class ${origin.class} has failed wordings`);
    if (failed.length > MAX_REWRITES) faults.push(`${id}: written again ${failed.length} times`);
    for (const wording of failed) if (sharedWords(engine, wording, target.text).length === 0) faults.push(`${id}: a wording recorded as failed passes the word rule`);
    if (gold.length < MIN_GOLD_UNITS) faults.push(`${id}: the gold token is shorter than ${MIN_GOLD_UNITS} units`);
    if (holdsToken(question, gold)) faults.push(`${id}: the question holds its gold token`);
    if (!holdsToken(target.text, gold)) faults.push(`${id}: the target chunk does not hold the gold token`);
    const holding = texts.holding(gold);
    const expected = PRESENT_CLASSES.includes(origin.class) ? [target.key] : [];
    if (JSON.stringify(holding) !== JSON.stringify(expected)) faults.push(`${id}: the gold token is held by ${holding.length === 0 ? 'no document of the session' : holding.join(', ')}; expected ${expected.length === 0 ? 'none' : expected.join(', ')}`);
    questions.push({ id, class: origin.class, split: origin.split, kind: target.kind, key: target.key, question, gold, target });
  }
  for (const target of sample.targets) if (target.spare === null && !used.has(target.id) && !dropped.has(target.id)) faults.push(`${target.id}: neither asked nor dropped`);
  for (const klass of CLASSES) for (const split of SPLITS) for (const { kind, count } of HALF_QUOTAS) {
    const have = questions.filter((question) => question.class === klass && question.split === split && question.kind === kind).length;
    if (have !== count) faults.push(`${klass} ${split} ${kind}: ${have} questions, ${count} wanted`);
  }
  return { author: file.author, questions, dropped: file.dropped, faults };
}

/** The committed questions without any check: for the runner's plan and the scorer, which need ids, classes, splits and gold tokens. */
export function committedQuestions() {
  return readJson(QUESTIONS_FILE).questions.map(({ target, class: klass, split, question, gold }) => ({ id: target, class: klass, split, question, gold }));
}
