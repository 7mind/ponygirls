#!/usr/bin/env node
/**
 * Puts the follow-up's added records into the fixture's Haystack server, which the second canary's up.sh started
 * with that canary's content, and waits until they are embedded. Then, for the log, asks the server's own ranked
 * retrieval (hybrid, the session's project) with each question of class F and prints the rank of the question's
 * record: a question of class F is one that a Haystack record answers when the server is up.
 *
 *   node extra-records.mjs --control CONTROL_DIRECTORY
 */
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { codec, mediaType } from '../../../ueba_fixture.mjs';
import { EXTRA_RECORDS } from './content.mjs';
import { failedQuestions } from './questions.mjs';

const options = namedArguments(process.argv.slice(2), ['control'], 'usage: node extra-records.mjs --control CONTROL_DIRECTORY');
const state = JSON.parse(readFileSync(join(options.control, 'state.json'), 'utf8'));
const server = state.mcp.mcpServers.haystack;
const base = new URL(server.url).origin;
const project = state.project.split('/').at(-1);
const headers = { Accept: mediaType, 'Content-Type': mediaType, 'X-Haystack-Version': '1.0.0', Authorization: server.headers.Authorization };
const READY_MS = 120_000;
const RANKS_SHOWN = 10;

/** A request id as Haystack wants one: a UUID of version 7 (as the recording script of the unit makes it). */
function requestId() {
  const bytes = randomBytes(16);
  let stamp = BigInt(Date.now());
  for (let index = 5; index >= 0; index--) { bytes[index] = Number(stamp & 255n); stamp >>= 8n; }
  bytes[6] = (bytes[6] & 15) | 112; bytes[8] = (bytes[8] & 63) | 128;
  const hex = bytes.toString('hex');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
const post = async (path, type, value) => {
  const request = await codec('haystack', `${type}Request`);
  const response = await fetch(`${base}${path}`, { method: 'POST', headers, body: request.encode(value) });
  if (response.headers.get('Content-Type') !== mediaType) throw new Error(`${path}: unexpected response (${response.status})`);
  const reply = await codec('haystack', response.ok ? `${type}Result` : 'Failure');
  const result = reply.decode(new Uint8Array(await response.arrayBuffer()));
  if (type === 'Put' && response.status === 409) return null;
  if (response.status !== 200) throw new Error(`${path}: ${response.status} ${result.code}`);
  return result;
};
const retrieve = (query, limit) => post('/api/v1/retrieve', 'Retrieve', { query, mode: 'Hybrid', project, includeArchived: false, offset: 0, limit });

const before = await retrieve('record', 1);
let put = 0;
for (const { name, type, title, description, tags } of EXTRA_RECORDS) {
  const key = `${project}:${name}`;
  const document = JSON.stringify({ title, description, fields: {}, type, status: 'actual', importance: 'low', 'human-attention': 'cleared', links: [], tags });
  const response = await post('/api/v1/put', 'Put', { key, document: { json: document }, expectedRevision: 0, requestId: requestId() });
  // A record that is there already (a second call of this script) is left as it is.
  if (response !== null) put += 1;
}
const deadline = Date.now() + READY_MS;
for (;;) {
  const { pending } = await retrieve('record', 1);
  if (pending === '0') break;
  if (Date.now() > deadline) throw new Error(`records are still pending after ${READY_MS} ms`);
  await new Promise((done) => setTimeout(done, 300));
}
console.log(`${put} records put (the ranking counted ${before.total} candidates before); nothing pending`);
let missing = 0;
for (const { id, question, source } of failedQuestions()) {
  const { sources, total } = await retrieve(question, RANKS_SHOWN);
  const keys = [...new Set(sources.map((hit) => hit.key))];
  const rank = keys.indexOf(`${project}:${source.haystack}`) + 1;
  if (rank === 0) missing += 1;
  console.log(`${id}: its record is ${rank === 0 ? `not among the first ${RANKS_SHOWN}` : `record ${rank}`} of ${total} candidates`);
}
process.exitCode = missing === 0 ? 0 : 1;
