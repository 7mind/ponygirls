#!/usr/bin/env node
/**
 * The panes of the session index on the host's own session files: numbers only.
 *
 *   bundle=$(nix build --no-link --print-out-paths .#ponygirls-pi-extensions)
 *   node session-index-trial.mjs build --extensions "$bundle"      # keeps the index until it is signalled
 *   node session-index-trial.mjs measure --extensions "$bundle" --root ROOT [--rounds 20]
 *
 * `build` makes a directory with mkdtemp under $XDG_RUNTIME_DIR (never elsewhere), mode 0700, starts the real
 * worker (which sets itself to the lowest priority) over the session files of ~/.pi/agent under the default
 * setting, prints the directory of the index once and a line of counts every ten seconds, and stays until it is
 * signalled: then it stops the worker and removes the directory. `measure` reads that index as the panes do and
 * prints counts, sizes and times: never a path of a session, a name, an id or a word of content.
 */
import { chmodSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, loadavg } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node session-index-trial.mjs build|measure --extensions PI_EXTENSIONS_BUNDLE [--root ROOT] [--rounds 20]';
const SETTING = 'conversation-and-main-activity';
const REPORT_MILLISECONDS = 10_000;
const ROUNDS = 20;
const load = () => loadavg().map((value) => value.toFixed(1)).join(' ');
const megabytes = (bytes) => (bytes / 1e6).toFixed(1);

const [mode, ...rest] = process.argv.slice(2);
const options = { extensions: null, root: null, rounds: ROUNDS };
for (let at = 0; at < rest.length; at += 1) {
  if (rest[at] === '--extensions') options.extensions = rest[++at];
  else if (rest[at] === '--root') options.root = rest[++at];
  else if (rest[at] === '--rounds') options.rounds = Number(rest[++at]);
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
