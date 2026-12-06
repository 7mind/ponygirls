/**
 * Prints targets for whoever writes the questions: the command of the document, the text of the chunk, and the
 * tokens of the chunk that may be a gold token (held by no other document of the session; for a target whose
 * passage is absent, held by no document of the session).
 *
 *   node show-targets.mjs --search PI_SEARCH_PACKAGE --ids m001,m002
 */
import { namedArguments } from '../semantic-check/arguments.mjs';
import { loadEngine } from '../semantic-check/engine.mjs';
import { SessionTexts, loadSample } from './corpus-sample.mjs';
import { MIN_GOLD_UNITS } from './settings.mjs';

const { search, ids } = namedArguments(process.argv.slice(2), ['search', 'ids'], 'usage: node show-targets.mjs --search PI_SEARCH_PACKAGE --ids m001,m002');
const engine = await loadEngine(search);
const sample = loadSample(engine);
const texts = new SessionTexts(sample);
const TOKEN = /[\p{L}\p{N}_][\p{L}\p{N}_.\/:-]*[\p{L}\p{N}_]/gu;
for (const id of ids.split(',')) {
  const target = sample.targets.find((candidate) => candidate.id === id);
  if (target === undefined) throw new Error(`no target ${id}`);
  const wanted = target.pool === 'present' ? 1 : 0;
  const candidates = [...new Set(target.text.match(TOKEN))].filter((token) => token.length >= MIN_GOLD_UNITS && texts.holding(token).length === wanted);
  console.log(`=== ${target.id} ${target.pool} class ${target.class} ${target.split} ${target.kind} ${target.key} spare ${target.spare}\n$ ${target.command}\n--- chunk at ${target.start}, ${target.length} units\n${target.text}\n--- may be gold: ${candidates.join('  ')}\n`);
}
