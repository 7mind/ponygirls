#!/usr/bin/env node
/**
 * Writes run-one.generated.mjs (not committed): the third recall canary's run (../recall-canary-3/run-one.mjs) with
 * the differences listed here, each put at a text of that file that must stand in it exactly once. The runner of
 * this canary is therefore that file and this list, and no second copy of it is kept.
 *
 * What differs: a run has an arm (A, B or C) whose bundle the driver passes; the session index's extension is loaded
 * in every arm; the run's agent directory also gets the session files of the session recall canary's fixture
 * (`--sessions` is that canary's prepared directory), and in arm C the account's switch and the prepared index;
 * the working directory is the fixture's own project, a Git repository; in arm C the run waits, as the session
 * canary's run does, until its own worker has brought the catalogue to the copy's files; the session is shut down
 * at the end and the worker must be gone.
 *
 *   node derive-run-one.mjs
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
let source = readFileSync(join(HERE, '..', 'recall-canary-3', 'run-one.mjs'), 'utf8');
const put = (anchor, replacement) => { if (source.split(anchor).length !== 2) throw new Error(`not exactly once in the third canary's run: ${anchor.slice(0, 80)}`); source = source.replace(anchor, () => replacement); };
const after = (anchor, addition) => put(anchor, `${anchor}\n${addition}`);

put("import { BLABBER_EXTENSION, BLABBER_TOOL, CONDITION, HIDDEN_TOOLS, RECALL_TOOL, RUN_DEADLINE_MS, SUBJECTS, declaredTools, hiddenToolNames } from './settings.mjs';",
  "import { BLABBER_EXTENSION, BLABBER_TOOL, HIDDEN_TOOLS, RECALL_TOOL, RUN_DEADLINE_MS, SUBJECTS, hiddenToolNames } from '../recall-canary-3/settings.mjs';\nimport { ARMS, INDEXED, INDEX_ROOT, SESSION_EXTENSION, SESSION_TOOL, SWITCH_FILE, SWITCH_ON, declaredTools } from './settings.mjs';");
put("const NAMES = ['pi', 'extensions', 'prepared', 'control', 'record', 'run', 'subject', 'question', 'prompt', 'auth', 'provider-extension', 'dry'];",
  "const NAMES = ['pi', 'extensions', 'prepared', 'sessions', 'control', 'record', 'run', 'subject', 'arm', 'question', 'prompt', 'auth', 'provider-extension', 'dry'];");
put('options.condition = CONDITION;', "if (ARMS[options.arm] === undefined) throw new Error('unknown arm');\noptions.condition = options.arm;\nconst INDEX_ON = ARMS[options.arm].index === 'on';");
put("options.arm = 'B';", '');
// The prepared project is a Git repository here: its identity is the repository's .git directory, its working directory the repository.
put("const work = readFileSync(join(options.prepared, 'project-path'), 'utf8');", "const projectIdentity = readFileSync(join(options.prepared, 'project-path'), 'utf8');\nconst work = projectIdentity.replace(/\\/\\.git$/u, '');");
put('if (sha256(work) !== prepared.projectSha256 || DISCLOSING.test(work))', 'if (sha256(projectIdentity) !== prepared.projectSha256 || DISCLOSING.test(work))');
after('process.env.PI_CODING_AGENT_DIR = agentDirectory;', `// The fixture's session files, in every arm; in arm C the account's switch and the prepared index too.
for (const tree of ['sessions', 'subagents']) cpSync(join(options.sessions, 'agent', tree), join(agentDirectory, tree), { recursive: true, preserveTimestamps: true });
if (INDEX_ON) {
  writeFileSync(join(agentDirectory, SWITCH_FILE), JSON.stringify(SWITCH_ON));
  cpSync(join(options.sessions, 'agent', INDEX_ROOT), join(agentDirectory, INDEX_ROOT), { recursive: true, preserveTimestamps: true });
}
const fixtureSessions = JSON.parse(readFileSync(join(options.sessions, 'prepared.json'), 'utf8')).sessions;
let sessionIndex = null;
let sessionWorker = null;`);
put('  const names = [HISTORIAN_EXTENSION, ARCHIVE_EXTENSION, RECALL_EXTENSION, BLABBER_EXTENSION];', '  const names = [HISTORIAN_EXTENSION, ARCHIVE_EXTENSION, RECALL_EXTENSION, BLABBER_EXTENSION, SESSION_EXTENSION];');
put('  const expected = declaredTools();', `  const expected = declaredTools(options.arm);
  // The session index: off, its tool registered and hidden; on, its worker has brought the copied catalogue to the copy's files.
  const sessionTool = session.getAllTools().find((candidate) => candidate.name === SESSION_TOOL);
  record.readiness.sessionTool = sessionTool === undefined ? 'not registered' : sessionTool.exposure;
  if (!INDEX_ON && record.readiness.sessionTool !== 'hidden') throw new Error(\`the tool of the session index is \${record.readiness.sessionTool}, expected hidden\`);
  if (INDEX_ON) {
    const fromIndex = (file) => import(join(options.extensions, SESSION_EXTENSION, 'src', file));
    const [{ openSessionIndex }, { repositoryRedaction }] = await Promise.all([fromIndex('session-index.ts'), fromIndex('redaction.ts')]);
    const root = join(agentDirectory, INDEX_ROOT);
    const waitStarted = performance.now();
    let state = null;
    for (;;) {
      try { if (sessionIndex === null) sessionIndex = openSessionIndex(root, repositoryRedaction()); } catch { /* not there yet */ }
      if (sessionIndex !== null) {
        const progress = sessionIndex.catalogue.progress(INDEXED);
        const lease = sessionIndex.catalogue.lease();
        const files = sessionIndex.catalogue.files();
        state = { files: files.length, ofTheCopy: files.every((file) => file.path.startsWith(agentDirectory)), built: sessionIndex.built(), unread: progress.unread.files, activityMissing: progress.activityMissing.files, retired: progress.retired, workerPid: lease === null ? null : lease.pid };
        if (state.ofTheCopy && state.files === fixtureSessions && state.built && state.unread === 0 && state.activityMissing === 0 && state.retired === 0 && state.workerPid !== null) break;
      }
      if (performance.now() - waitStarted > 180_000) throw new Error(\`the session index of the run is not whole: \${JSON.stringify(state)}\`);
      await new Promise((done) => setTimeout(done, 100));
    }
    record.readiness.sessionIndex = { milliseconds: Math.round(performance.now() - waitStarted), ...state };
    sessionWorker = state.workerPid;
  }`);
put('  if (session !== undefined) { try { await session.abort(); session.dispose(); } catch { /* the record is written either way */ } }', `  if (session !== undefined) { try { await session.extensionRunner.emit({ type: 'session_shutdown', reason: 'quit' }); await session.abort(); session.dispose(); } catch { /* the record is written either way */ } }
  if (sessionIndex !== null) { try { sessionIndex.close(); } catch { /* closed */ } }
  if (sessionWorker !== null) {
    const gone = () => { try { process.kill(sessionWorker, 0); return false; } catch { return true; } };
    const until = Date.now() + 15_000;
    while (!gone() && Date.now() < until) await new Promise((done) => setTimeout(done, 100));
    record.readiness.sessionWorkerGone = gone();
    if (!record.readiness.sessionWorkerGone) { record.errors.push('the worker of the session index outlived the session and was ended by the run'); try { process.kill(sessionWorker, 'SIGKILL'); } catch { /* gone */ } }
  }`);
writeFileSync(join(HERE, 'run-one.generated.mjs'), `// GENERATED by derive-run-one.mjs from ../recall-canary-3/run-one.mjs; not committed.\n${source.replace(/^#!.*\n/u, '')}`);
console.log('run-one.generated.mjs written');
