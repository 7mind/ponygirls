// What the tests of historian_recall share: generated journals, a clock a test moves, an engine a test can watch and
// break, the tool on a journal, and one extension instance bound to a session as pi binds it.
import { mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { parts, runs, words } from '@ponygirls/pi-search';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { registerHistorianWith } from '../index.ts';
import { JOURNAL_INTERPRETATION } from '../src/chronicle-model.ts';
import { digest, evidenceFromEntry } from '../src/evidence.ts';
import { INDEXING_BUDGET_MILLISECONDS, JournalSearch, SEARCH_DIRECTORY_NAME, SYSTEM_SEARCH_PORTS } from '../src/journal-search.ts';
import { MAX_BATCH_EVENTS } from '../src/model.ts';
import { NO_JOURNAL, RECALL_TOOL, recallTool } from '../src/recall.ts';
import { JournalStore } from '../src/store.ts';

/** In the body of every piece of evidence a fixture makes; no answer of the tool may hold it. */
export const EVIDENCE_BODY = 'EVIDENCE_BODY_MARKER';
const META = { provider: 'fixture', model: 'scripted', thinking: 'off', objective: 'v2', usage: null };

/** A deterministic stream of numbers (mulberry32). */
export class Random {
  #state;
  constructor(seed) { this.#state = seed >>> 0; }
  /** A whole number from 0 up to, not including, `bound`. */
  below(bound) {
    this.#state = (this.#state + 0x6d2b79f5) >>> 0;
    let mixed = this.#state;
    mixed = Math.imul(mixed ^ (mixed >>> 15), mixed | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return Math.floor((((mixed ^ (mixed >>> 14)) >>> 0) / 0x1_0000_0000) * bound);
  }
  pick(items) { return items[this.below(items.length)]; }
}

/** A directory that is removed when the test ends. */
export function scratch(t, name) {
  const directory = mkdtempSync(join(tmpdir(), `historian-${name}-`));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  return directory;
}

/** Where the extension keeps the journal of the project of `cwd` under an agent directory. */
export function journalDirectory(agentDir, cwd) {
  return join(agentDir, 'historian', 'projects', digest(resolveProject(cwd)));
}

/**
 * A journal in `directory` for the project `project`, written through a connection of the test's own, as a session
 * of the project writes it. `publish` commits one revision for each proposal given (`episodeId` null begins an
 * episode) and returns the revisions; every claim cites one new piece of evidence, whose body holds EVIDENCE_BODY.
 */
export function journalIn(t, directory, project) {
  mkdirSync(directory, { recursive: true, mode: 0o700 });
  const store = new JournalStore(join(directory, 'journal.sqlite'), project);
  t.after(() => store.close());
  let serial = 0;
  const publish = (session, proposals) => {
    const id = `entry-${serial++}`;
    const evidence = evidenceFromEntry(session, 'root', { type: 'message', id, parentId: null, timestamp: `2026-12-05T10:00:${String(serial % 60).padStart(2, '0')}Z`,
      message: { role: 'user', content: `${EVIDENCE_BODY} of ${id}`, timestamp: 1 } });
    store.capture(session, true, [], [evidence], []);
    return store.commit(store.batch(session, MAX_BATCH_EVENTS), proposals.map(proposal => ({ kind: 'experiment', status: 'ongoing', ...proposal,
      claims: proposal.claims.map(claim => ({ section: 'observation', basis: 'observed', ...claim, evidence: [evidence.ref] })) })), META);
  };
  /** Begins an episode with these claim texts. */
  const begin = (session, title, texts) => publish(session, [{ episodeId: null, expectedRevision: 0, title, claims: texts.map(text => ({ text })) }])[0];
  /** Commits the next revision of an episode with these claim texts. */
  const revise = (session, previous, title, texts) =>
    publish(session, [{ episodeId: previous.episodeId, expectedRevision: previous.revision, title, claims: texts.map(text => ({ text })) }])[0];
  return { store, directory, publish, begin, revise, searchDirectory: join(directory, SEARCH_DIRECTORY_NAME) };
}

/**
 * A clock that a test moves. Each reading advances it by `step` milliseconds, so one `find`, which reads the clock
 * once when it begins to bring the index up to date and once before each episode, looks at `episodesACall(step)`
 * episodes; a step of 0 never ends that work.
 */
export function steppingClock(step) {
  const clock = { time: 0, step, now: () => { const time = clock.time; clock.time += clock.step; return time; } };
  return clock;
}
export const episodesACall = step => Math.ceil(INDEXING_BUDGET_MILLISECONDS / step) - 1;

/**
 * The ports of the search with the real engine behind them. Every call of an index is counted in `calls`, by its
 * name; `openings` lists the directories opened. A test breaks the engine by setting `failure`: a function from a
 * call's name ("open" for an opening) to an error to throw, or to null. `before` runs before a call is passed on.
 */
export function watchedPorts(clock) {
  const watch = { calls: {}, openings: [], failure: () => null, before: () => {} };
  const breaking = name => { const error = watch.failure(name); if (error !== null) throw error; };
  const watchedIndex = index => new Proxy(index, { get(target, name) {
    const member = target[name];
    if (typeof member !== 'function') return member;
    return (...args) => {
      watch.calls[name] = (watch.calls[name] ?? 0) + 1;
      breaking(name);
      watch.before(name);
      return member.apply(target, args);
    };
  } });
  watch.ports = {
    open: directory => { watch.openings.push(directory); breaking('open'); return watchedIndex(SYSTEM_SEARCH_PORTS.open(directory)); },
    now: clock.now,
  };
  return watch;
}
/** Ports whose engine throws at its opening and at every call of an index. */
export function brokenPorts() {
  const watch = watchedPorts(steppingClock(0));
  watch.failure = name => new Error(`SYNTHETIC_INDEX_FAILURE at ${name}`);
  return watch;
}

/**
 * The tool on a journal, without a session: what the model gets from a call. `call` gives the text of an answer and
 * its details; a refusal rejects.
 */
export function toolOn(t, journal, ports) {
  const search = new JournalSearch(ports, journal.searchDirectory);
  t.after(() => search.close());
  const tool = recallTool(() => ({ journal: journal.store, search }));
  const call = async params => {
    const result = await tool.execute('call', params, undefined, undefined, undefined);
    return { text: result.content[0].text, details: result.details };
  };
  return { search, call, details: async params => (await call(params)).details };
}
/** The tool for a project without a journal. */
export function toolWithoutJournal(t, directory, ports) {
  return toolOn(t, { store: NO_JOURNAL, searchDirectory: join(directory, SEARCH_DIRECTORY_NAME) }, ports);
}

/** Every hit of a find, read page by page. */
export async function everyHit(tool, request, limit) {
  const hits = [];
  let total = null;
  for (let offset = 0; offset !== null;) {
    const page = await tool.details({ action: 'find', ...request, offset, limit });
    if (total === null) total = page.total;
    if (page.total !== total) throw new Error('The total of a find changed between its pages');
    hits.push(...page.hits);
    offset = page.nextOffset;
  }
  if (hits.length !== total) throw new Error(`A find named ${hits.length} hits and a total of ${total}`);
  return hits;
}
/** A searched text as a hit names it and as the references below name it. */
export const named = (episodeId, claim) => `${episodeId} ${claim === null ? 'title' : `claim ${claim + 1}`}`;
export const nameOf = hit => `${hit.episodeId} ${hit.matched === 'title' ? 'title' : `claim ${hit.claim}`}`;

/** The texts of the latest revisions, each with its name: what a find searches. */
function searched(latest) {
  return latest.flatMap(revision => [{ name: named(revision.episodeId, null), text: revision.title },
    ...revision.claims.map((claim, position) => ({ name: named(revision.episodeId, position), text: claim.text }))]);
}
/**
 * The texts that hold every word of a query, by the engine's word rule applied to each whole text: every run of word
 * characters of the query is required, as all of its words or, where its parts are other words, all of its parts.
 */
export function holdingEveryWord(latest, query) {
  const asked = runs(query).map(run => ({ words: words(run), parts: parts(run) }));
  return searched(latest).filter(({ text }) => {
    const held = new Set([...words(text), ...parts(text)]);
    return asked.every(run => run.words.every(word => held.has(word)) || run.parts.every(part => held.has(part)));
  }).map(({ name }) => name).sort();
}
/** The texts that contain a literal. */
export function containing(latest, literal) {
  return searched(latest).filter(({ text }) => text.indexOf(literal) >= 0).map(({ name }) => name).sort();
}

/**
 * One extension instance in a session of the project `cwd`, as pi binds it, with the agent directory `agentDir`.
 * `entries` is the session's journal; `recall` gives what the model gets from the tool.
 */
export async function instance(t, { agentDir, cwd, sessionId, ports }) {
  const previous = process.env.PI_CODING_AGENT_DIR;
  process.env.PI_CODING_AGENT_DIR = agentDir;
  const handlers = new Map(), commands = new Map(), tools = new Map(), notices = [], entries = [], header = {};
  const pi = {
    on: (name, handler) => handlers.set(name, handler), registerCommand: (name, command) => commands.set(name, command),
    registerTool: tool => tools.set(tool.name, tool), events: { emit() {}, on: () => () => {} },
    appendEntry(customType, data) { entries.push({ type: 'custom', id: `entry-${entries.length}`, parentId: null, timestamp: new Date().toISOString(), customType, data }); },
  };
  const ctx = { cwd, mode: 'rpc', hasUI: false, isProjectTrusted: () => false, signal: undefined,
    sessionManager: { getSessionId: () => sessionId, getHeader: () => header, getEntryCount: () => entries.length, getEntries: () => entries },
    modelRegistry: { find: () => undefined, getAvailable: () => [] }, ui: { notify: (message, level) => notices.push({ message, level }), setWidget() {} } };
  registerHistorianWith(pi, ports);
  let running = false;
  const start = async () => { running = true; await handlers.get('session_start')({ type: 'session_start' }, ctx); };
  const shutdown = async () => { if (running) { running = false; await handlers.get('session_shutdown')({ type: 'session_shutdown', reason: 'quit' }, ctx); } };
  t.after(async () => {
    try { await shutdown(); }
    finally { if (previous === undefined) delete process.env.PI_CODING_AGENT_DIR; else process.env.PI_CODING_AGENT_DIR = previous; }
  });
  await start();
  const command = async args => { await commands.get('historian').handler(args, ctx); };
  const tool = () => tools.get(RECALL_TOOL);
  const call = async params => {
    const result = await tool().execute('call', params, undefined, undefined, ctx);
    return { text: result.content[0].text, details: result.details };
  };
  return {
    handlers, entries, notices, ctx, command, call, start, shutdown,
    recall: async params => (await call(params)).details,
    exposure: () => tool().exposure,
    /** A handler of a session event, called as pi calls it. */
    emit: name => handlers.get(name)({ type: name }, ctx),
    /** A user message in the session's journal. */
    say: text => { entries.push({ type: 'message', id: `entry-${entries.length}`, parentId: null, timestamp: new Date().toISOString(), message: { role: 'user', content: text, timestamp: 1 } }); },
    status: async () => { await command('status'); return notices.at(-1).message; },
  };
}

export { JOURNAL_INTERPRETATION };
