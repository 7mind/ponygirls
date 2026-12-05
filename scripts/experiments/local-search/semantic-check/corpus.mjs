/**
 * The corpus: the output of each command of commands.json, run in a clean checkout of this repository at the base
 * commit. One output is one document. Nothing else is read: the checkout is a clone that this script makes in a
 * scratch directory and removes.
 *
 *   node corpus.mjs            # two generations; fails where their digests differ or the committed digests differ
 */
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdirSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { BASE_COMMIT, COMMAND_DEADLINE_MS, MAX_DOCUMENT_BYTES, MIN_DOCUMENT_BYTES } from './settings.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
export const COMMANDS_FILE = join(HERE, 'commands.json');
export const DIGESTS_FILE = join(HERE, 'corpus-digests.json');
const SCRATCH_PREFIX = 'semantic-check-corpus-';
const GENERATIONS = 2;
/** More than a command may print; a command that prints more fails. */
const OUTPUT_BUFFER_BYTES = 4 * MAX_DOCUMENT_BYTES;

export const readJson = (path) => JSON.parse(readFileSync(path, 'utf8'));
export const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');

/** The repository these scripts are in. */
export function ownRepository() {
  return execFileSync('git', ['-C', HERE, 'rev-parse', '--show-toplevel'], { encoding: 'utf8' }).trimEnd();
}

/** The environment of every command: the host's tools by its PATH, and nothing of the user's configuration. */
function commandEnvironment(home) {
  return {
    PATH: process.env.PATH, HOME: home, LC_ALL: 'C', TZ: 'UTC',
    GIT_CONFIG_GLOBAL: '/dev/null', GIT_CONFIG_NOSYSTEM: '1', GIT_PAGER: 'cat', PAGER: 'cat', GIT_TERMINAL_PROMPT: '0',
  };
}

/** A clean checkout of the base commit: a clone that shares the repository's objects and writes nothing to it. */
export function cleanCheckout(repository, scratch, name) {
  const checkout = join(scratch, name);
  const home = join(scratch, `${name}-home`);
  mkdirSync(home);
  const options = { env: commandEnvironment(home), stdio: ['ignore', 'ignore', 'inherit'], timeout: COMMAND_DEADLINE_MS };
  execFileSync('git', ['clone', '--quiet', '--shared', '--no-checkout', repository, checkout], options);
  execFileSync('git', ['-C', checkout, 'checkout', '--quiet', '--detach', BASE_COMMIT], options);
  return { checkout, home };
}

/** What a command printed, or why it is no document. A document is well-formed text within the bounds. */
export function outputOf({ checkout, home }, command) {
  const run = spawnSync('bash', ['--noprofile', '--norc', '-c', command], {
    cwd: checkout, env: commandEnvironment(home), stdio: ['ignore', 'pipe', 'pipe'], timeout: COMMAND_DEADLINE_MS, maxBuffer: OUTPUT_BUFFER_BYTES,
  });
  if (run.error !== undefined) return { refused: `did not run: ${run.error.code}` };
  if (run.status !== 0) return { refused: `status ${run.status}` };
  if (run.stderr.length > 0) return { refused: 'wrote to the error stream' };
  if (run.stdout.length < MIN_DOCUMENT_BYTES || run.stdout.length > MAX_DOCUMENT_BYTES) return { refused: `${run.stdout.length} bytes` };
  let text;
  try { text = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(run.stdout); } catch { return { refused: 'no UTF-8' }; }
  if (text.includes('\u0000')) return { refused: 'holds U+0000' };
  return { text, digest: sha256(run.stdout), bytes: run.stdout.length };
}

/** One generation of the corpus: every command of the list, in a checkout of its own. */
function generation(repository, scratch, name, commands) {
  const place = cleanCheckout(repository, scratch, name);
  return commands.map(({ id, kind, command }) => {
    const output = outputOf(place, command);
    if (output.refused !== undefined) throw new Error(`command ${id} gives no document: ${output.refused}`);
    return { key: id, kind, command, digest: output.digest, bytes: output.bytes, text: output.text };
  });
}

/** The corpus, made twice and compared: the documents of the first generation. */
export function buildCorpus() {
  const repository = ownRepository();
  const commands = readJson(COMMANDS_FILE);
  const scratch = mkdtempSync(join(tmpdir(), SCRATCH_PREFIX));
  try {
    const generations = Array.from({ length: GENERATIONS }, (_, number) => generation(repository, scratch, `generation-${number}`, commands));
    const [first, ...others] = generations;
    for (const other of others) {
      const differing = first.filter((document, at) => document.digest !== other[at].digest).map((document) => document.key);
      if (differing.length > 0) throw new Error(`two generations differ in ${differing.length} documents: ${differing.slice(0, 10).join(', ')}`);
    }
    return first;
  } finally {
    rmSync(scratch, { recursive: true, force: true });
  }
}

/** Fails where the corpus is not the one the targets and the questions were made for. */
export function checkAgainstCommitted(documents) {
  const committed = readJson(DIGESTS_FILE);
  const differing = documents.filter((document) => committed[document.key] !== document.digest).map((document) => document.key);
  if (differing.length > 0 || Object.keys(committed).length !== documents.length) {
    throw new Error(`the corpus is not the committed one (another version of git, ripgrep or the core utilities prints other bytes): ${differing.length} documents differ, first ${differing.slice(0, 10).join(', ')}`);
  }
}

export const digestsOf = (documents) => Object.fromEntries(documents.map((document) => [document.key, document.digest]));

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const documents = buildCorpus();
  checkAgainstCommitted(documents);
  const bytes = documents.reduce((total, document) => total + document.bytes, 0);
  console.log(`${documents.length} documents, ${bytes} bytes; two generations have the same digests, and they are the committed ones`);
}
