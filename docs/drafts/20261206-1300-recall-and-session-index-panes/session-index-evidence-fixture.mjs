#!/usr/bin/env node
/**
 * Session files for the evidence of the panes of the session index: invented text, in the form Pi writes.
 *
 *   node session-index-evidence-fixture.mjs AGENT_DIRECTORY WORKING_DIRECTORY [ROUNDS_OF_A_LONG_SESSION]
 *
 * Two long main sessions, which a worker reads first (they are the newest) and for some seconds each, six short
 * ones, and four sessions of subagents of the first. The same arguments give the same files.
 */
import { mkdirSync, utimesSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const [agentDirectory, cwd, rounds] = process.argv.slice(2);
if (agentDirectory === undefined || cwd === undefined) throw new Error('usage: node session-index-evidence-fixture.mjs AGENT_DIRECTORY WORKING_DIRECTORY');
const STARTED = Date.parse('2026-12-01T10:00:00.000Z');
const WORDS = ['harbour', 'lantern', 'ledger', 'gantry', 'kestrel', 'mooring', 'signal', 'tide', 'winch', 'beacon', 'quay', 'ballast', 'derrick', 'fathom', 'gunwale', 'halyard'];
const LONG_ROUNDS = rounds === undefined ? 9_000 : Number(rounds), SHORT_ROUNDS = 40;
let seed = 20261206;
const next = (bound) => { seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0; return (seed >>> 12) % bound; };
const sentence = (words) => Array.from({ length: words }, () => WORDS[next(WORDS.length)]).join(' ');
const line = (entry) => `${JSON.stringify(entry)}\n`;
const base = (at) => ({ type: 'message', id: at.toString(16).padStart(8, '0'), parentId: at === 0 ? null : (at - 1).toString(16).padStart(8, '0'), timestamp: new Date(STARTED + at * 1000).toISOString() });

/** One round of a session: a prompt, an answer that thinks and calls a tool, the tool's result, an answer. */
function round(at) {
  const stamp = (offset) => STARTED + (at + offset) * 1000;
  return [
    { ...base(at), message: { role: 'user', content: `Where is the ${sentence(6)}?`, timestamp: stamp(0) } },
    { ...base(at + 1), message: { role: 'assistant', api: 'a', provider: 'p', model: 'm', usage: {}, stopReason: 'toolUse', timestamp: stamp(1), content: [
      { type: 'thinking', thinking: `The ${sentence(30)} may tell.`, thinkingSignature: 'fixture' },
      { type: 'toolCall', id: `call-${at}`, name: 'bash', arguments: { command: `grep -r "${sentence(2)}" docs` } }] } },
    { ...base(at + 2), message: { role: 'toolResult', toolCallId: `call-${at}`, toolName: 'bash', isError: false, timestamp: stamp(2), content: [{ type: 'text', text: Array.from({ length: 24 }, () => sentence(12)).join('\n') }] } },
    { ...base(at + 3), message: { role: 'assistant', api: 'a', provider: 'p', model: 'm', usage: {}, stopReason: 'stop', timestamp: stamp(3), content: [{ type: 'text', text: `It is by the ${sentence(18)}.`, textSignature: 'fixture' }] } },
  ].map(line).join('');
}

function session(path, id, rounds, modified) {
  const parts = [line({ type: 'session', version: 3, id, timestamp: new Date(STARTED).toISOString(), cwd })];
  for (let at = 0; at < rounds; at += 1) parts.push(round(1 + at * 4));
  writeFileSync(path, parts.join(''));
  utimesSync(path, modified, modified);
}

const main = join(agentDirectory, 'sessions', '--fixture--');
const subagents = join(agentDirectory, 'subagents', 'long-one', 'sessions', 'reader');
mkdirSync(main, { recursive: true });
mkdirSync(subagents, { recursive: true });
const day = STARTED / 1000;
session(join(main, '2026-12-01T10-00-00-000Z_long-one.jsonl'), 'long-one', LONG_ROUNDS, day + 9_000);
session(join(main, '2026-12-01T10-00-00-000Z_long-two.jsonl'), 'long-two', LONG_ROUNDS, day + 8_000);
for (let at = 0; at < 6; at += 1) session(join(main, `2026-12-01T10-00-00-000Z_short-${at}.jsonl`), `short-${at}`, SHORT_ROUNDS, day + 100 * at);
for (let at = 0; at < 4; at += 1) session(join(subagents, `2026-12-01T10-00-00-000Z_reader-${at}.jsonl`), `reader-${at}`, SHORT_ROUNDS, day + 50 * at);
