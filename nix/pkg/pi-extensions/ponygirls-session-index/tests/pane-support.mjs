// What the tests of the two panes share: the panes on a scripted pi in the terminal interface, session files whose
// text is counted by other code than the index's, and a real worker held where a test wants to look.
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { mkdirSync, readdirSync, lstatSync, readlinkSync, readFileSync, statSync, utimesSync } from 'node:fs';
import { join } from 'node:path';
import { SessionManager } from '@earendil-works/pi-coding-agent';
import { Key, matchesKey } from '@earendil-works/pi-tui';
import { PLAIN_THEME, formatBytes } from '@ponygirls/pi-ui';
import { ROOT_NAME } from '../index.ts';
import { COMMAND, registerSessionIndexPanes } from '../src/pane-command.ts';
import { readMeaning } from '../src/meaning-state.ts';
import { readPane } from '../src/pane-reading.ts';
import { ACTIVITY_KINDS, CONVERSATION_KINDS } from '../src/parts.ts';
import { DEFAULT_SETTING, SETTINGS, activityWanted } from '../src/setting.ts';
import { sessionIndexSwitch } from '../src/settings.ts';
import { Corpus, NO_REDACTION, Random, WHOLE_FILE, countedParts, entries, header, lineOf, write } from './support.ts';

export const DOWN = '\x1b[B', TAB = '\t', SPACE = ' ', ENTER = '\r', SAVE = '\x13', INHERIT = 'r', ESCAPE = '\x1b', DETAILS = 'd';
export const KEYS = { matches: (data, action) => matchesKey(data, action === 'tui.select.cancel' ? Key.escape : action === 'tui.select.confirm' ? Key.enter : action === 'tui.select.up' ? Key.up : Key.down) };
export const WIDE = 100, NARROW = 60;
/** How long a test waits for what must happen at once, before it fails instead of waiting. */
const PROMPT_MILLISECONDS = 10_000;
/** The clock of the fixture's workers and readings: a day that no test's own clock is near. */
export const DAY = 1_800_000_000_000;
const NO_HOME = '/home/of-nobody';

/** Waits for `promise`, and fails where it does not settle: a pane that was closed and whose command has not ended. */
export async function ended(promise, what) {
  let timer;
  const late = new Promise(resolve => { timer = setTimeout(resolve, PROMPT_MILLISECONDS, 'late'); });
  try { assert.notEqual(await Promise.race([promise, late]), 'late', what); } finally { clearTimeout(timer); }
}

/** Every entry under `directory` with what it is: a file with its bytes, a link with its target, a directory. */
export function listing(directory) {
  const found = {};
  const walk = (at, name) => {
    const status = lstatSync(at);
    if (status.isSymbolicLink()) found[name] = `link to ${readlinkSync(at)}`;
    else if (status.isDirectory()) { found[`${name}/`] = 'directory'; for (const entry of readdirSync(at).sort()) walk(join(at, entry), `${name}/${entry}`); }
    else found[name] = readFileSync(at, 'latin1');
  };
  for (const entry of readdirSync(directory).sort()) walk(join(directory, entry), entry);
  return found;
}

// ------------------------------------------------------------------------------------------------ session files

/** Session files of both origins, each with entries of every kind of part: `main` and `subagent` are how many.
 *  Their times of modification descend in the order given, so that a worker reads the first of them first. */
export function corpusOf(scratch, main, subagent, entriesEach) {
  const corpus = new Corpus(scratch);
  const random = new Random(97);
  const files = [];
  const add = (path, origin, session) => {
    const head = header(session, scratch);
    write(path, [head, ...entries(random, 1, entriesEach)]);
    files.push({ path, origin, headerBytes: Buffer.byteLength(lineOf(head)) });
  };
  for (let at = 0; at < main; at++) add(corpus.mainPath('--project--', `main-${String(at).padStart(3, '0')}`), 'main', `main-${String(at).padStart(3, '0')}`);
  for (let at = 0; at < subagent; at++) add(corpus.subagentPath('main-000', 'agent', `sub-${String(at).padStart(3, '0')}`), 'subagent', `sub-${String(at).padStart(3, '0')}`);
  files.forEach((file, at) => { const time = (DAY / 1000) - at * 60; utimesSync(file.path, time, time); });
  return { corpus, files };
}

/** The bytes of text of these files by other code than the index's: what each value of the setting indexes of
 *  them. A file with `upTo` is counted up to that many bytes, the others whole. */
export function textOf(files) {
  const bytes = Object.fromEntries(SETTINGS.map(setting => [setting, 0]));
  for (const file of files) {
    for (const part of countedParts(file.path, NO_REDACTION, file.upTo === undefined ? WHOLE_FILE : file.upTo)) {
      const size = Buffer.byteLength(part.text, 'utf8');
      for (const setting of SETTINGS) {
        if (CONVERSATION_KINDS.includes(part.kind) || (ACTIVITY_KINDS.includes(part.kind) && activityWanted(setting, file.origin))) bytes[setting] += size;
      }
    }
  }
  return bytes;
}
export const sizeOf = file => statSync(file.path).size;
/** The lengths of the regular files under `directory`, added up by a walk of its own: what an index takes on disk. */
export function diskOf(directory) {
  let bytes = 0, nested = 0;
  for (const entry of readdirSync(directory, { recursive: true, withFileTypes: true })) {
    if (!entry.isFile()) continue;
    bytes += lstatSync(join(entry.parentPath, entry.name)).size;
    if (entry.parentPath !== directory) nested += 1;
  }
  assert.ok(nested > 0, 'the index has files in directories of its own');
  return bytes;
}
export const sum = values => values.reduce((total, value) => total + value, 0);
export const size = formatBytes;

// --------------------------------------------------------------------------------------------- the panes in a pi

/**
 * The two panes on a scripted pi in the terminal interface, over an agent directory and a project of a test.
 * `half` is this session's half and may be changed by a test at any time; `index` is how the index is read: by
 * default in this process, by the function the reading's process runs, with the clock of the fixture, and with
 * `meaning` for the state of the search by meaning (by default the reading's own, over the agent directory's
 * search settings). `asked`
 * lists what every reading asked, `readings` every reading as the panes asked for it, `reconciled` counts the calls of the one function that carries a saved
 * change out; any member of pi that is not scripted here throws. `home` is the user's home as the panes are given
 * it: by default one that holds nothing of a test, so that a pane shows the paths of the test whole.
 */
export function harness({ agentDir, cwd, trusted = true, clock = { now: () => DAY }, index = null, home = NO_HOME, meaning = readMeaning }) {
  const manager = SessionManager.inMemory();
  const commands = new Map(), handlers = new Map(), notices = [], panes = [], written = [], asked = [], readings = [], entriesAppended = [], selections = [];
  const bus = new EventEmitter();
  const state = { half: { offered: false, setting: DEFAULT_SETTING, worker: null, ended: null }, found: { on: false, source: 'default' }, reconciled: 0, choose: null, trusted };
  const scripted = {
    registerCommand: (name, command) => { commands.set(name, command); },
    on: (event, handler) => {
      const set = handlers.get(event) ?? new Set();
      set.add(handler); handlers.set(event, set);
      return () => { set.delete(handler); if (set.size === 0) handlers.delete(event); };
    },
    events: { on: (channel, handler) => { bus.on(channel, handler); return () => bus.off(channel, handler); }, emit: (channel, data) => bus.emit(channel, data) },
    appendEntry: (type, data) => { entriesAppended.push({ type, data }); manager.appendCustomEntry(type, data); },
  };
  const used = [];
  const pi = new Proxy(scripted, { get(target, name) {
    if (!(name in target)) throw new Error(`the panes reached for pi.${String(name)}`);
    used.push(name);
    return target[name];
  } });
  const root = join(agentDir, ROOT_NAME);
  registerSessionIndexPanes(pi, {
    configuration: sessionIndexSwitch(pi, agentDir), agentDirectory: agentDir, root, home,
    half: () => state.half, found: () => state.found,
    reconcile: () => { state.reconciled += 1; },
    readIndex: (reading) => { asked.push(reading.asked); readings.push(reading); return index === null ? readPane(reading.asked, clock, meaning).then(answer => ({ kind: 'answered', answer })) : index(reading.asked, reading.signal); },
    write: text => { written.push(text); },
  });
  let opened = () => {};
  const ui = {
    notify: (message, level) => notices.push({ message, level }),
    select: async (title, options) => { selections.push({ title, options }); return state.choose === null ? undefined : options[state.choose]; },
    // As pi shows a custom component: the factory is called at once, a pane closed before it has its component gets
    // none, and a closed one is disposed.
    custom: factory => new Promise((resolve, reject) => {
      const record = { closed: false, component: null, mounted: null };
      panes.push(record);
      const done = () => {
        if (record.closed) return;
        record.closed = true; resolve();
        if (record.component !== null && record.component.dispose !== undefined) record.component.dispose();
      };
      record.mounted = Promise.resolve().then(() => factory({ terminal: { rows: 60 }, requestRender() {} }, PLAIN_THEME, KEYS, done))
        .then(component => { if (record.closed) { if (component.dispose !== undefined) component.dispose(); } else record.component = component; }, error => { if (!record.closed) reject(error); });
      opened(record);
    }),
  };
  const ctx = { mode: 'tui', hasUI: true, ui, cwd, isProjectTrusted: () => state.trusted, sessionManager: manager, signal: undefined };
  const command = (args = '', context = ctx) => commands.get(COMMAND).handler(args, context);
  /** Gives the command and answers the pane it opened, once the pane has its component; null where it opened none. */
  const open = async (args = '') => {
    const next = new Promise(resolve => { opened = resolve; });
    const showing = command(args);
    const record = await Promise.race([next, showing.then(() => null)]);
    if (record === null) return { showing, record: null, pane: null };
    await record.mounted;
    return { showing, record, pane: record.component };
  };
  const h = {
    agentDir, cwd, root, manager, scripted, commands, handlers, notices, panes, written, asked, readings, entriesAppended, selections, state, ctx, bus, used, command, open,
    /** The status pane's lines at a width, then the pane is closed and its command awaited. */
    status: async (widths = [WIDE]) => {
      const { showing, pane } = await open('');
      assert.notEqual(pane, null, `/session-index opens a pane: ${JSON.stringify(notices)}`);
      const drawn = widths.map(width => lines(pane, width));
      pane.handleInput(DETAILS);
      const details = lines(pane, 400);
      pane.handleInput(ESCAPE);
      await ended(showing, 'the command of the status pane ends when the pane is closed');
      return { drawn, details };
    },
    /** The settings pane as it stands: the view opens it anew after each action. */
    settingsPane: () => { const record = panes.at(-1); assert.equal(record.closed, false, 'the settings pane is open'); return record.component; },
    settings: async () => {
      const { showing, pane } = await open('settings');
      assert.notEqual(pane, null, `/session-index settings opens a pane: ${JSON.stringify(notices)}`);
      // In an object: an async function that returned the promise itself would wait for the pane to close.
      return { showing };
    },
    /** Sends a key that closes the pane for an action (a save, the value list) and answers once the pane is open again. */
    act: async (key) => {
      const next = new Promise(resolve => { opened = resolve; });
      h.settingsPane().handleInput(key);
      const record = await next;
      await record.mounted;
    },
    keys: (...keys) => { for (const key of keys) h.settingsPane().handleInput(key); },
    close: async (showing) => { h.settingsPane().handleInput(ESCAPE); await ended(showing, 'the command of the settings pane ends when the pane is closed'); },
    emit: (event) => { for (const handler of [...(handlers.get(event) ?? [])]) handler({ type: event }, ctx); },
    subscriptions: () => [...handlers].map(([event, set]) => [event, set.size]),
  };
  return h;
}
export const lines = (pane, width) => pane.render(width).map(line => line.trimEnd());
/** The facts of drawn lines by label, each value on one line (a wrapped value joined by blanks). */
export function factsOf(drawn) {
  const facts = {};
  let label = null;
  for (const line of drawn) {
    const fact = /^ {2}(\S+) {2,}(.*)$/.exec(line);
    if (fact !== null) { label = fact[1] in facts ? `${fact[1]}#2` : fact[1]; facts[label] = fact[2]; }
    else if (label !== null && /^ {6,}\S/.test(line)) facts[label] += ` ${line.trim()}`;
    else label = null;
  }
  return facts;
}
export { mkdirSync };
