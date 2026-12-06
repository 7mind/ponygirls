#!/usr/bin/env node
/**
 * The tool `session_recall` on the index of this host's real sessions: how long its questions take, how many run
 * into the bound, and how many hits' texts cannot be read back. Read-only on the sessions, numbers only.
 *
 *   bundle=$(nix build --no-link --print-out-paths .#ponygirls-pi-extensions)
 *   root=$(mktemp -d "$XDG_RUNTIME_DIR/session-recall-trial-XXXXXX")
 *   nice -n 10 node recall-trial.mjs --extensions "$bundle" --root "$root" --build     # about half an hour; leaves the root
 *   nice -n 10 node recall-trial.mjs --extensions "$bundle" --root "$root"             # asks, and removes the root
 *
 * The root is a directory under $XDG_RUNTIME_DIR (never elsewhere), mode 0700. The second step removes it when it
 * ends, on a failure and on a signal too. It prints counts and times: never a query, a name, a path or a text.
 */
import { chmodSync, realpathSync, rmSync, statSync } from 'node:fs';
import { homedir, loadavg } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';

const USAGE = 'usage: node recall-trial.mjs --extensions PI_EXTENSIONS_BUNDLE --root DIRECTORY_UNDER_XDG_RUNTIME_DIR [--build] [--deadline-minutes 50]';
const SETTING = 'conversation-and-main-activity';
const POLL_MILLISECONDS = 1_000;
const sleep = (milliseconds) => new Promise((resolve) => { setTimeout(resolve, milliseconds); });
const load = () => loadavg().map((value) => value.toFixed(1)).join(' ');
const seconds = (milliseconds) => (milliseconds / 1000).toFixed(1);

function argumentsOf(argv) {
  const options = { extensions: null, root: null, build: false, deadlineMinutes: 50 };
  for (let at = 0; at < argv.length; at++) {
    if (argv[at] === '--extensions') options.extensions = argv[++at];
    else if (argv[at] === '--root') options.root = argv[++at];
    else if (argv[at] === '--build') options.build = true;
    else if (argv[at] === '--deadline-minutes') options.deadlineMinutes = Number(argv[++at]);
    else throw new Error(USAGE);
  }
  if (options.extensions === null || options.root === null) throw new Error(USAGE);
  return options;
}
const options = argumentsOf(process.argv.slice(2));
const moduleOf = (name) => import(pathToFileURL(join(options.extensions, 'ponygirls-session-index', 'src', name)).href);

const runtime = process.env.XDG_RUNTIME_DIR;
if (runtime === undefined || runtime === '') throw new Error('XDG_RUNTIME_DIR is not set: the index is built nowhere else');
const scratch = realpathSync(options.root);
if (!scratch.startsWith(`${realpathSync(runtime)}/`) || (statSync(scratch).mode & 0o077) !== 0) throw new Error('the root is not a private directory under XDG_RUNTIME_DIR');
chmodSync(scratch, 0o700);
const root = join(scratch, 'index');
const agentDirectory = join(homedir(), '.pi', 'agent');
const began = performance.now();
const deadline = began + options.deadlineMinutes * 60_000;

if (options.build) {
  // The index as the extension's worker builds it. On a failure the root goes; on success it stays for the second step.
  const { startWorker } = await moduleOf('worker-host.ts');
  const { openSessionIndex } = await moduleOf('session-index.ts');
  const { repositoryRedaction } = await moduleOf('redaction.ts');
  let worker = null;
  let built = false;
  process.on('exit', () => {
    if (worker !== null) { try { process.kill(worker.pid, 'SIGKILL'); } catch { /* ended already */ } }
    if (!built) rmSync(scratch, { recursive: true, force: true, maxRetries: 50, retryDelay: 100 });
  });
  for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(1));
  console.log(`building with the setting ${SETTING}; load ${load()}`);
  const index = openSessionIndex(root, repositoryRedaction());
  worker = startWorker({ root, agentDirectory, setting: SETTING });
  for (;;) {
    await sleep(POLL_MILLISECONDS);
    if (performance.now() > deadline) throw new Error('the deadline of the build has passed');
    const lease = index.catalogue.lease();
    // The worker says that it waits when it renews its lease after a look that left nothing to do.
    if (lease !== null && lease.pid === worker.pid && lease.doing === 'waiting') break;
  }
  await worker.stop();
  worker = null;
  const progress = index.catalogue.progress(SETTING);
  console.log(`built in ${seconds(performance.now() - began)} s: files ${index.catalogue.files().length}; unread files ${progress.unread.files}; built ${index.built()}; load ${load()}`);
  index.close();
  built = true;
  process.exit(0);
}

throw new Error('the questions of the trial are not written yet');
