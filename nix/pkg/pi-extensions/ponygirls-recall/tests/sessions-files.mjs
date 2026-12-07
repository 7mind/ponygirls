// Session files of Pi written for a test of the session index as a source: what a session's file holds, in the form
// pi writes it, with the texts a test asks for. Shared by the recording script and by the check's real session.
import { closeSync, mkdirSync, openSync, readFileSync, writeFileSync, writeSync } from 'node:fs';
import { join } from 'node:path';

const SECOND_MS = 1000;
const entryId = at => at.toString(16).padStart(8, '0');
const entry = (started, at, body) => ({ type: 'message', id: entryId(at), parentId: at === 1 ? null : entryId(at - 1), timestamp: new Date(Date.parse(started) + at * SECOND_MS).toISOString(),
  message: { ...body, timestamp: Date.parse(started) + at * SECOND_MS } });
/** The parts of a session, each a function of the session's start and the entry's place in it. */
export const user = text => (started, at) => entry(started, at, { role: 'user', content: text });
export const assistant = text => (started, at) => entry(started, at, { role: 'assistant', content: [{ type: 'text', text }], api: 'a', provider: 'p', model: 'm', usage: {}, stopReason: 'stop' });
export const toolCall = args => (started, at) => entry(started, at, { role: 'assistant', content: [{ type: 'toolCall', id: `call-${at}`, name: 'bash', arguments: args }], api: 'a', provider: 'p', model: 'm', usage: {}, stopReason: 'toolUse' });
export const toolResult = text => (started, at) => entry(started, at, { role: 'toolResult', toolCallId: `call-${at - 1}`, toolName: 'bash', content: [{ type: 'text', text }], isError: false });
const named = name => started => ({ type: 'session_info', id: 'n', parentId: null, timestamp: started, name });

/**
 * Writes one session file under the agent directory and returns its path. `governing`: the id of the session whose
 * subagent's session this is; without it a main session. `name`: the session's name, or null for a session without one.
 */
export function writeSession(agentDir, { id, cwd, started, name = null, governing = null, parts }) {
  const directory = governing === null ? join(agentDir, 'sessions', `--${id}--`) : join(agentDir, 'subagents', governing, 'sessions', 'worker');
  mkdirSync(directory, { recursive: true });
  const path = join(directory, `${started.replaceAll(/[:.]/g, '-')}_${id}.jsonl`);
  const entries = [{ type: 'session', version: 3, id, timestamp: started, cwd }, ...parts.map((part, index) => part(started, index + 1)), ...(name === null ? [] : [named(name)(started)])];
  writeFileSync(path, entries.map(each => `${JSON.stringify(each)}\n`).join(''));
  return path;
}

/** Writes `text` over the first place where the file holds `old`, a text of the same number of bytes: the file changes in place. */
export function overwrite(path, old, text) {
  const at = readFileSync(path).indexOf(old);
  if (at < 0 || Buffer.byteLength(old) !== Buffer.byteLength(text)) throw new Error(`cannot write ${JSON.stringify(text)} over ${JSON.stringify(old)} in ${path}`);
  const descriptor = openSync(path, 'r+');
  try { writeSync(descriptor, text, at); } finally { closeSync(descriptor); }
}

/** The account's switch of the session index, on, as the extension reads it when a session starts. */
export function switchOn(agentDir) {
  writeFileSync(join(agentDir, 'session-index.json'), JSON.stringify({ version: 2, enabled: true }));
}

// The sessions of the fixture, nine. Five hold the words kestrel and gateway side by side: three of the asking session's
// project in what was said (one of them a subagent's), one of that project in a tool call and its result only, one
// of another project. Two more are for an exact text: one holds "the harbour light", and one long one held it in a
// line that a test changes after the index has read it.
export const ROLLOUT = 'kestrel-rollout', DRAIN = 'gateway-drain', LOGS = 'kestrel-logs', LEDGER = 'harbour-ledger', PALETTE = 'kestrel-palette', LIGHTHOUSE = 'lighthouse', LONG = 'long-watch';
/** A session with two passages of one exact text, of which a test changes the second in place; and one whose id has 129 characters, which the tool takes like any other. */
export const TWIN = 'twin-lamps', LONG_ID = `lantern-${'i'.repeat(121)}`;
export const ROLLOUT_NAME = 'Kestrel gateway rollout';
/** The text of the long session that is changed in place, and what it becomes. */
export const TOLD = 'the harbour light was told of', SAID = 'the harbour light was said of';
/** The same of the session with two passages. */
export const TWIN_TOLD = 'the beacon lamp was told of', TWIN_SAID = 'the beacon lamp was said of';
const filler = from => Array.from({ length: 40 }, (_unused, index) => toolResult(`filler ${'lorem ipsum dolor '.repeat(12)}${from + index}`));
/** Writes the fixture's sessions for a session that asks from `cwd`; `elsewhere` is the directory of another project. Returns the path of each by its id. */
export function writeFixtureSessions(agentDir, cwd, elsewhere) {
  mkdirSync(elsewhere, { recursive: true });
  const sessions = [
    { id: ROLLOUT, cwd, started: '2026-11-20T10:00:00.000Z', name: ROLLOUT_NAME, parts: [user('Roll out build 1003 to the kestrel gateway.'), assistant('The kestrel gateway was restarted node by node; the queue kept its pending jobs.')] },
    { id: LOGS, cwd, started: '2026-11-20T11:00:00.000Z', governing: ROLLOUT, parts: [user('Check the logs of the kestrel gateway after the rollout.'), assistant('The logs show no error.')] },
    { id: LEDGER, cwd, started: '2026-11-25T12:00:00.000Z', name: 'Harbour ledger rebuild', parts: [user('Rebuild the harbour ledger from the manifests of the day.'),
      toolCall({ command: 'systemctl status kestrel-gateway' }), toolResult('kestrel gateway: active (running) since noon'), assistant('The service is up; the ledger rebuild can start.')] },
    { id: PALETTE, cwd: elsewhere, started: '2026-11-28T09:00:00.000Z', parts: [user('The dashboards take the palette of the kestrel gateway.')] },
    { id: DRAIN, cwd, started: '2026-12-02T09:00:00.000Z', parts: [user('Drain the pool behind the kestrel gateway before midnight.'), assistant('Drained.')] },
    { id: LIGHTHOUSE, cwd, started: '2026-12-03T09:00:00.000Z', parts: [user('The keeper lit the harbour light at dusk.')] },
    { id: LONG, cwd, started: '2026-12-04T09:00:00.000Z', parts: [...filler(0), user(`In the log ${TOLD}.`), ...filler(40)] },
    { id: TWIN, cwd, started: '2026-12-05T09:00:00.000Z', parts: [user('The beacon lamp was lit at dusk.'), ...filler(80), user(`In the log ${TWIN_TOLD}.`), ...filler(120)] },
    { id: LONG_ID, cwd, started: '2026-12-06T09:00:00.000Z', parts: [user('The lantern room was swept before dusk.')] },
  ];
  return Object.fromEntries(sessions.map(session => [session.id, writeSession(agentDir, session)]));
}

// Two more sessions, for a ranking by meaning: under the scripted embedding service of the session index's tests the
// words golf and hotel mean what fairway and lodging mean, so a question of the latter two finds these without
// sharing a word with them. One is of the asking session's project, one of another.
export const MEANT = 'weekend-plan', MEANT_ELSEWHERE = 'links-booking';
export function writeMeaningSessions(agentDir, cwd, elsewhere) {
  mkdirSync(elsewhere, { recursive: true });
  return { [MEANT]: writeSession(agentDir, { id: MEANT, cwd, started: '2026-12-06T12:00:00.000Z', name: 'Weekend plan', parts: [user('The golf course by the hotel was the plan for the weekend.'), assistant('Booked: golf on Saturday, the hotel for two nights.')] }),
    [MEANT_ELSEWHERE]: writeSession(agentDir, { id: MEANT_ELSEWHERE, cwd: elsewhere, started: '2026-12-06T13:00:00.000Z', parts: [user('Another project booked a hotel near the golf links.')] }) };
}
