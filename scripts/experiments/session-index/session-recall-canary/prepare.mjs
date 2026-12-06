#!/usr/bin/env node
/**
 * Prepares what every subject run starts from, once: three projects (Git repositories), an agent directory with
 * the fixture's session files and the extension's switch on, and the index that the extension's real worker builds
 * of them. Then checks the index: from the catalogue, that it is built and holds every file; and by the tool's own
 * question code (no model), that each gold token is found where its question's class says and nowhere else, and
 * that each count of class G is the tool's count. Asks no model and reads no session file of this host.
 *
 *   node prepare.mjs --extensions EXTENSIONS_BUNDLE --out NEW_DIRECTORY
 *
 * `--out` is a new directory under $XDG_RUNTIME_DIR whose name says nothing: the projects are OUT/<name>, which a
 * subject sees as the project of a session, and the agent directory is OUT/agent, of which every run takes a copy.
 */
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { namedArguments } from '../../local-search/semantic-check/arguments.mjs';
import { OWN_PROJECT, PROJECTS, SESSIONS, entriesOf, filePath, sessionId } from './fixture.mjs';
import { committedQuestions, questionFaults } from './questions.mjs';
import { EXTENSION, INDEXED, INDEX_ROOT, SWITCH_FILE, SWITCH_ON } from './settings.mjs';

const options = namedArguments(process.argv.slice(2), ['extensions', 'out'], 'usage: node prepare.mjs --extensions EXTENSIONS_BUNDLE --out NEW_DIRECTORY');
const faults = questionFaults();
if (faults.length > 0) throw new Error(`the questions do not fit the fixture: ${faults.join('; ')}`);
const from = (file) => import(join(options.extensions, EXTENSION, 'src', file));
const [{ openSessionIndex }, { repositoryRedaction }, { startWorker }, { ask, QUESTION_THREAD, WALL_CLOCK }] = await Promise.all([from('session-index.ts'), from('redaction.ts'), from('worker-host.ts'), from('asking.ts')]);
const READY_MS = 120_000;
const QUESTION_MS = 4_000;

mkdirSync(options.out, { mode: 0o700 });
const agent = join(options.out, 'agent');
mkdirSync(agent, { mode: 0o700 });
const projects = Object.fromEntries(PROJECTS.map((name) => { const directory = join(options.out, name); mkdirSync(directory); execFileSync('git', ['init', '-q', directory], { timeout: 30_000 }); return [name, directory]; }));
const content = createHash('sha256');
for (const session of SESSIONS) {
  const path = join(agent, ...filePath(session, projects[session.project]));
  mkdirSync(dirname(path), { recursive: true });
  const text = entriesOf(session, projects[session.project]).map((entry) => `${JSON.stringify(entry)}\n`).join('');
  writeFileSync(path, text);
  // The digest of the content leaves the projects' own directory out, which differs from one preparation to the next.
  content.update(text.split(options.out).join('<OUT>'));
}
writeFileSync(join(agent, SWITCH_FILE), JSON.stringify(SWITCH_ON));

// The extension's real worker builds the index.
const root = join(agent, INDEX_ROOT);
const worker = startWorker({ root, agentDirectory: agent, setting: INDEXED });
let index = null;
const started = Date.now();
let state = null;
try {
  for (;;) {
    try { if (index === null) index = openSessionIndex(root, repositoryRedaction()); } catch { /* the worker has not made the root yet */ }
    if (index !== null) {
      const progress = index.catalogue.progress(INDEXED);
      state = { files: index.catalogue.files().length, built: index.built(), ...progress };
      if (state.files === SESSIONS.length && state.built && progress.unread.files === 0 && progress.activityMissing.files === 0 && progress.retired === 0) break;
    }
    if (Date.now() - started > READY_MS) throw new Error(`the index is not whole after ${READY_MS} ms: ${JSON.stringify(state)}`);
    await new Promise((done) => setTimeout(done, 100));
  }
} finally {
  await worker.stop();
}
const files = index.catalogue.files();
const byProject = Object.fromEntries(PROJECTS.map((name) => [name, files.filter((file) => file.project !== null && file.project.startsWith(projects[name])).length]));
const subagents = files.filter((file) => file.origin === 'subagent').length;
if (index.catalogue.lease() !== null) throw new Error('the worker did not give its lease back');
index.close();

// The tool's own question code, without a model: what each question's token is found by.
const first = { limit: 20, offset: 0, view: null, ownFile: null, setting: INDEXED };
const filter = { project: null, session: null, after: null, before: null };
const found = async (query, mode, scope) => {
  const outcome = await ask({ root, question: { kind: 'find', query, mode, filter, ...first }, projectOf: scope === 'project' ? projects[OWN_PROJECT] : null, bound: QUESTION_MS, thread: QUESTION_THREAD, signal: new AbortController().signal, clock: WALL_CLOCK });
  if (outcome.kind !== 'answered' || outcome.answer.kind !== 'found' || !outcome.answer.exact) throw new Error(`find ${query}: ${JSON.stringify(outcome).slice(0, 300)}`);
  return outcome.answer;
};
const checks = [];
const checkFaults = [];
const idOf = (short) => sessionId(SESSIONS.find((session) => session.id === short));
for (const question of committedQuestions()) {
  if (question.class === 'G') {
    const inProject = await found(question.word, 'words', 'project');
    const everywhere = await found(question.word, 'words', 'all');
    checks.push({ id: question.id, project: inProject.sessions, all: everywhere.sessions });
    if (String(inProject.sessions) !== question.gold || everywhere.sessions <= inProject.sessions) checkFaults.push(`${question.id}: the tool counts ${inProject.sessions} sessions of the project and ${everywhere.sessions} of all; the gold is ${question.gold}`);
    continue;
  }
  const inProject = await found(question.gold, 'literal', 'project');
  const everywhere = await found(question.gold, 'literal', 'all');
  const kinds = everywhere.hits.map((hit) => `${hit.session.session === (question.session === undefined ? null : idOf(question.session)) ? 'its session' : 'another session'}, ${hit.body}, ${hit.kind}`);
  checks.push({ id: question.id, project: inProject.sessions, all: everywhere.sessions, hits: kinds });
  const expected = question.class === 'N' ? [0, 0] : question.class === 'O' ? [0, 1] : [1, 1];
  if (inProject.sessions !== expected[0] || everywhere.sessions !== expected[1] || kinds.some((kind) => !kind.startsWith('its session'))) checkFaults.push(`${question.id}: found in ${inProject.sessions} sessions of the project and ${everywhere.sessions} of all (${kinds}); expected ${expected}`);
  const body = { C: 'conversation', S: 'conversation', T: 'activity' }[question.class];
  if (body !== undefined && everywhere.hits[0].body !== body) checkFaults.push(`${question.id}: found in the ${everywhere.hits[0].body}, expected the ${body}`);
}
const prepared = { preparedAt: new Date().toISOString(), sessions: SESSIONS.length, contentSha256: content.digest('hex'), catalogue: { files: files.length, byProject, subagents, built: state.built, unreadFiles: state.unread.files, activityMissingFiles: state.activityMissing.files, setting: state.setting }, buildMs: Date.now() - started, checks, checkFaults };
writeFileSync(join(options.out, 'prepared.json'), `${JSON.stringify(prepared, null, 1)}\n`);
writeFileSync(join(dirname(fileURLToPath(import.meta.url)), 'prepared.json'), `${JSON.stringify(prepared, null, 1)}\n`);
console.log(JSON.stringify({ ...prepared, checks: `${checks.length} questions checked by the tool's own code` }, null, 1));
process.exit(checkFaults.length === 0 ? 0 : 1);
