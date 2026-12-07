#!/usr/bin/env node
/**
 * The panes of the session index on the host's own session files: numbers only.
 *
 *   ./session-index-layout.sh "$XDG_RUNTIME_DIR/session-index-layout"     # where plain Node resolves the imports
 *   node session-index-trial.mjs build --extensions "$XDG_RUNTIME_DIR/session-index-layout"    # stays until signalled
 *   node session-index-trial.mjs measure --extensions "$XDG_RUNTIME_DIR/session-index-layout" --root ROOT [--rounds 20]
 *        [--account AGENT_DIRECTORY]      # a fixture's agent directory, for its search settings
 *
 * `build` makes a directory with mkdtemp under $XDG_RUNTIME_DIR (never elsewhere), mode 0700, starts the real
 * worker (which sets itself to the lowest priority) over the session files of ~/.pi/agent under the default
 * setting, prints the directory of the index once and a line of counts every ten seconds, and stays until it is
 * signalled: then it stops the worker and removes the directory. `measure` reads that index as the panes do and
 * prints counts, sizes and times: never a path of a session, a name, an id or a word of content.
 */
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, loadavg } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node session-index-trial.mjs build|measure --extensions PI_EXTENSIONS_BUNDLE [--root ROOT] [--rounds 20] [--account AGENT_DIRECTORY]';
const SETTING = 'conversation-and-main-activity';
const REPORT_MILLISECONDS = 10_000;
const ROUNDS = 20;
const load = () => loadavg().map((value) => value.toFixed(1)).join(' ');
const megabytes = (bytes) => (bytes / 1e6).toFixed(1);

const [mode, ...rest] = process.argv.slice(2);
const options = { extensions: null, root: null, rounds: ROUNDS, account: null };
for (let at = 0; at < rest.length; at += 1) {
  if (rest[at] === '--extensions') options.extensions = rest[++at];
  else if (rest[at] === '--root') options.root = rest[++at];
  else if (rest[at] === '--rounds') options.rounds = Number(rest[++at]);
  else if (rest[at] === '--account') options.account = rest[++at];
  else throw new Error(USAGE);
}
if (options.extensions === null || (mode !== 'build' && mode !== 'measure')) throw new Error(USAGE);
const moduleOf = (name) => import(pathToFileURL(join(options.extensions, 'ponygirls-session-index', 'src', name)).href);

if (mode === 'build') {
  const { startWorker } = await moduleOf('worker-host.ts');
  const { openCatalogue } = await moduleOf('catalogue.ts');
  const runtime = process.env.XDG_RUNTIME_DIR;
  if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set: the index is built nowhere else');
  const scratch = mkdtempSync(join(runtime, 'session-index-pane-trial-'));
  chmodSync(scratch, 0o700);
  const root = join(scratch, 'index');
  const began = performance.now();
  const worker = startWorker({ root, agentDirectory: join(homedir(), '.pi', 'agent'), setting: SETTING });
  let ending = false;
  const end = async () => {
    if (ending) return;
    ending = true;
    await worker.stop();
    // A worker that is being stopped may still write while the directory is removed: the removal is tried again.
    rmSync(scratch, { recursive: true, force: true, maxRetries: 50, retryDelay: 100 });
    process.exit(0);
  };
  for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => { void end(); });
  void worker.exited.then((exit) => { if (!ending) { console.log(`the worker ended by itself: code ${exit.code}, signal ${exit.signal}`); void end(); } });
  console.log(`root ${root}`);
  console.log(`setting ${SETTING}; load ${load()}`);
  let catalogue = null;
  setInterval(() => {
    if (ending) return;
    try {
      if (catalogue === null) catalogue = openCatalogue(root);
      const progress = catalogue.progress(SETTING);
      const lease = catalogue.lease();
      const files = catalogue.files().length;
      console.log(`${((performance.now() - began) / 1000).toFixed(0)} s: ${files} files have a row; unread ${progress.unread.files} files, ${megabytes(progress.unread.bytes)} MB; activity missing ${progress.activityMissing.files} files; the worker is ${lease === null ? 'without the lease' : lease.doing}; a pass has ended: ${progress.setting !== null}; load ${load()}`);
    } catch (error) {
      console.log(`the catalogue could not be read: ${error instanceof Error ? error.name : 'a fault'}`);
    }
  }, REPORT_MILLISECONDS);
}

if (mode === 'measure') {
  if (options.root === null) throw new Error(USAGE);
  const { readInProcess, PANE_READ_BOUND_MILLISECONDS, PANE_THREAD } = await moduleOf('pane-command.ts');
  const { WALL_CLOCK } = await moduleOf('asking.ts');
  const { readPane } = await moduleOf('pane-reading.ts');
  const { readMeaning } = await moduleOf('meaning-state.ts');
  const { SYSTEM_CLOCK } = await moduleOf('indexer.ts');
  const { measured, statusFacts, statusText, valueLines, countedIn } = await moduleOf('panes.ts');
  const { indexedPlace, sessionIndexSwitch, SWITCH_FILE } = await moduleOf('settings.ts');
  const runtime = process.env.XDG_RUNTIME_DIR;
  if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set');
  // A fixture account for the settings files: the owner's own are not read. With --account it is an agent
  // directory that exists. The search by meaning is read as far as that account's search settings name an
  // embedding service (`search-defaults.json`): without one the reading opens no vector and no graph, and the
  // figures are not those of an account that has one.
  const made = options.account === null;
  const account = made ? mkdtempSync(join(runtime, 'session-index-pane-trial-account-')) : options.account;
  if (made) {
    process.on('exit', () => rmSync(account, { recursive: true, force: true }));
    writeFileSync(join(account, SWITCH_FILE), JSON.stringify({ version: 2, enabled: true }));
  }
  const configuration = sessionIndexSwitch({ appendEntry() {} }, account);
  const header = { type: 'session', id: 'trial' };
  const context = { cwd: account, isProjectTrusted: () => false, sessionManager: { getSessionId: () => 'trial', getHeader: () => header, getEntries: () => [], getEntryCount: () => 0 } };
  const asked = { root: options.root, setting: SETTING, agentDirectory: account, meaning: true };
  const half = { offered: true, setting: SETTING, worker: null, ended: null };
  const milliseconds = (values) => { const sorted = [...values].sort((a, b) => a - b); return `median ${sorted[Math.floor(sorted.length / 2)].toFixed(1)} ms, longest ${sorted[sorted.length - 1].toFixed(1)} ms`; };
  const own = [], whole = [], inside = [];
  let last = null;
  console.log(`load at the start ${load()}; ${options.rounds} rounds; the bound of a reading is ${PANE_READ_BOUND_MILLISECONDS} ms`);
  for (let round = 0; round < options.rounds; round += 1) {
    // What the session's own process does when a pane opens: the two settings files, the start of the reading's
    // process, and, when the reading has come, the facts and the rows of the value list.
    const began = performance.now();
    const switchOn = configuration.read(context).values.enabled;
    const place = indexedPlace(account);
    const reading = readInProcess({ asked, thread: PANE_THREAD, bound: PANE_READ_BOUND_MILLISECONDS, clock: WALL_CLOCK, signal: new AbortController().signal });
    const started = performance.now();
    const outcome = await reading;
    const answered = performance.now();
    if (outcome.kind !== 'answered' || outcome.answer.kind !== 'read') throw new Error(`round ${round}: the index was not read: ${outcome.kind}`);
    const state = { enabled: true, source: 'global', place, setting: SETTING, half, index: { kind: 'read', reading: outcome.answer.reading }, root: options.root, home: runtime };
    statusFacts(state); statusText(state); valueLines(measured(state.index));
    const shown = performance.now();
    own.push((started - began) + (shown - answered));
    whole.push(shown - began);
    last = { state, switchOn };
    // For comparison, the same reading in this process: what a pane would hold a session by if it read itself.
    const before = performance.now();
    await readPane(asked, SYSTEM_CLOCK, readMeaning);
    inside.push(performance.now() - before);
  }
  const { reading } = last.state.index;
  const figures = measured(last.state.index);
  console.log(`the session's own process, a pane's opening: ${milliseconds(own)}`);
  console.log(`until a pane has its facts (the reading's process included): ${milliseconds(whole)}`);
  console.log(`the same reading inside one process, which the panes do not do: ${milliseconds(inside)}`);
  console.log(`session files with a row ${reading.files}; never read once to the last whole line ${reading.neverRead}; with nothing left to read ${reading.files - reading.progress.unread.files}; with text in the figures ${reading.withText}`);
  console.log(`waiting: ${reading.progress.unread.files} files, ${megabytes(reading.progress.unread.bytes)} MB; activity to add ${reading.progress.activityMissing.files} files, ${megabytes(reading.progress.activityMissing.bytes)} MB to read again; activity to remove ${reading.progress.activityToRemove} files; gone or changed ${reading.progress.retired}`);
  console.log(`the lease: ${reading.lease === null ? 'none' : `${reading.lease.doing}, renewed ${reading.at - reading.lease.renewed} ms before the reading, expired ${reading.leaseExpired}`}; a failure recorded: ${reading.failure !== null}; on disk ${megabytes(reading.diskBytes)} MB`);
  const { meaning } = reading;
  console.log(`the search by meaning: ${meaning.kind === 'state' ? `a service configured: ${meaning.state.service}; passages ${meaning.state.chunks}; a model adopted: ${meaning.state.model !== null}; vectors in the saved graph ${meaning.state.graph === null || meaning.state.graph.saved === null ? 'none' : meaning.state.graph.saved.vectors}; the worker's record: complete ${meaning.state.recorded.complete}, without a vector ${meaning.state.recorded.unembedded}` : meaning.kind}`);
  if (figures.kind !== 'counted') throw new Error('nothing is counted yet');
  for (const setting of ['conversation-only', 'conversation-and-main-activity', 'everything']) console.log(`text counted for ${setting}: ${(figures.bytes[setting] / 1e9).toFixed(2)} GB (${figures.bytes[setting]} bytes)`);
  console.log(`the value list: ${valueLines(figures).map(({ line }) => line).join(' | ')}${countedIn(figures) === '' ? '' : ` | ${countedIn(figures)}`}`);
  console.log(`the status pane's lines: ${statusText(last.state).split('\n').length}; the switch of the fixture account read as on: ${last.switchOn}`);
  console.log(`load at the end ${load()}`);
  process.exit(0);
}
