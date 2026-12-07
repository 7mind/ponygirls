#!/usr/bin/env node
/**
 * Writes run-one.generated.mjs (not committed): the first session recall canary's run (../session-recall-canary/
 * run-one.mjs) with the differences listed here, each put at a text of that file that must stand in it exactly
 * once. No copy of the runner is kept.
 *
 * What differs:
 * - A run has an **arm** (A, B, C); the driver passes the arm's bundle and prepared directory.
 * - **The tool `recall`** is loaded beside `session_recall` (the recall extension of the same bundle); no other
 *   source of it is installed.
 * - **Arm B**: the run's agent directory gets the account's search settings (`search-defaults.json`), copied
 *   byte for byte from the file that `--settings` names (the real account's settings file, which names the local
 *   embedding service by an address and a key file's path). The file is never printed or parsed into the record;
 *   the run counts, and requires to be none, the places where the record holds one of its text values. The run
 *   then waits, beyond the first canary's readiness, until the catalogue records that the embedding of the
 *   conversation is complete (the run's own worker embeds the copy).
 * - **A probe** (`--probe FILE`, else `none`): after readiness the run asks no model; it puts the questions of
 *   FILE (`{id, query, mode}`) to the bundle's own question code on its own index and writes the sessions of
 *   each answer's first ten hits, or the refusal, to the record (`probe`); an entry `{id, tool, args}` is a call
 *   of the session's own tool instead, whose text is written.
 *
 *   node derive-run-one.mjs
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
let source = readFileSync(join(HERE, '..', 'session-recall-canary', 'run-one.mjs'), 'utf8');
const put = (anchor, replacement) => { if (source.split(anchor).length !== 2) throw new Error(`not exactly once in the first canary's run: ${anchor.slice(0, 80)}`); source = source.replace(anchor, () => replacement); };

put("import { OWN_PROJECT } from './fixture.mjs';", "import { OWN_PROJECT } from '../session-recall-canary/fixture.mjs';");
put("import { EXTENSION, INDEXED, INDEX_ROOT, MAX_PROVIDER_REQUESTS, RUN_DEADLINE_MS, SUBJECTS, TOOL } from './settings.mjs';",
  "import { ARMS, DECLARED, EXTENSION, INDEXED, INDEX_ROOT, MAX_PROVIDER_REQUESTS, RECALL_EXTENSION, RUN_DEADLINE_MS, SEARCH_SETTINGS_FILE, SUBJECTS, TOOL } from './settings.mjs';");
put("const NAMES = ['pi', 'extensions', 'prepared', 'record', 'run', 'subject', 'question', 'prompt', 'auth', 'provider-extension', 'dry'];",
  "const NAMES = ['pi', 'extensions', 'prepared', 'settings', 'record', 'run', 'subject', 'arm', 'question', 'prompt', 'auth', 'provider-extension', 'dry', 'probe'];");
put("cpSync(join(options.prepared, 'agent'), agentDirectory, { recursive: true, preserveTimestamps: true });", `cpSync(join(options.prepared, 'agent'), agentDirectory, { recursive: true, preserveTimestamps: true });
if (ARMS[options.arm] === undefined) throw new Error('unknown arm');
const EMBEDDING = ARMS[options.arm].embedding;
// Arm B: the account's search settings, as the real account has them. What the file says is kept out of the record.
let settingsValues = [];
if (EMBEDDING) {
  const bytes = readFileSync(options.settings);
  writeFileSync(join(agentDirectory, SEARCH_SETTINGS_FILE), bytes, { mode: 0o600 });
  const texts = (value) => typeof value === 'string' ? [value] : value !== null && typeof value === 'object' ? Object.values(value).flatMap(texts) : [];
  settingsValues = texts(JSON.parse(bytes.toString('utf8'))).filter((text) => text.length >= 6);
}`);
put("question: options.question, extensions:", "arm: options.arm, question: options.question, extensions:");
put("extensionEntry(options.extensions, EXTENSION)],", "extensionEntry(options.extensions, EXTENSION), extensionEntry(options.extensions, RECALL_EXTENSION)],");
put("state.retired === 0 && state.workerPid !== null) break;", "state.retired === 0 && state.workerPid !== null && (!EMBEDDING || index.catalogue.embedding().complete === true)) break;");
put("  record.worker = { pid: state.workerPid, aliveAfter: null };", `  record.worker = { pid: state.workerPid, aliveAfter: null };
  if (EMBEDDING) { const embedding = index.catalogue.embedding(); record.readiness.embedding = { complete: embedding.complete, changes: embedding.changes, failure: embedding.failure === null || embedding.failure === undefined ? null : 'a failure is recorded' }; }
  if (options.probe !== 'none') {
    const { ask, QUESTION_THREAD, WALL_CLOCK } = await from('asking.ts');
    record.probe = [];
    for (const each of JSON.parse(readFileSync(options.probe, 'utf8'))) {
      if (each.tool !== undefined) {
        // A call of the session's own tool, as a model's call would be made, for the text a model reads.
        try { const result = await session._toolRegistry.get(each.tool).execute(\`probe-\${record.probe.length}\`, each.args, undefined, undefined); record.probe.push({ id: each.id, tool: each.tool, isError: false, text: result.content.map((part) => part.type === 'text' ? part.text : '').join('').split(scratch).join('<SCRATCH>').split(options.prepared).join('<PREPARED>') }); }
        catch (error) { record.probe.push({ id: each.id, tool: each.tool, isError: true, text: String(error instanceof Error ? error.message : error) }); }
        continue;
      }
      const outcome = await ask({ root, question: { ...(each.mode === 'hybrid' ? { kind: 'rank', query: each.query, agentDirectory } : { kind: 'find', query: each.query, mode: each.mode }), filter: { project: null, session: null, after: null, before: null }, limit: 10, offset: 0, view: null, ownFile: null, setting: INDEXED },
        projectOf: work, bound: 4_000, thread: QUESTION_THREAD, signal: new AbortController().signal, clock: WALL_CLOCK });
      const answer = outcome.kind === 'answered' ? outcome.answer : null;
      record.probe.push({ id: each.id, mode: each.mode, kind: answer === null ? outcome.kind : answer.kind, sessions: answer !== null && Array.isArray(answer.hits) ? answer.hits.map((hit) => hit.session.session) : null, said: JSON.stringify(outcome).slice(0, 700) });
    }
    throw new Error('a probe asks no model');
  }`);
put("active.join(',') !== TOOL) throw", "active.join(',') !== DECLARED.join(',')) throw");
put("  writeFileSync(options.record, `${JSON.stringify(record, null, 1)}\\n`);", "  record.settingsMentions = settingsValues.reduce((sum, value) => sum + JSON.stringify(record).split(value).length - 1, 0);\n  if (record.settingsMentions > 0) { record.errors.push('the record held a value of the search settings and was not written whole'); record.messages = []; record.profile = null; record.probe = undefined; }\n  writeFileSync(options.record, `${JSON.stringify(record, null, 1)}\\n`);");
writeFileSync(join(HERE, 'run-one.generated.mjs'), `// GENERATED by derive-run-one.mjs from ../session-recall-canary/run-one.mjs; not committed.\n${source.replace(/^#!.*\n/u, '')}`);
console.log('run-one.generated.mjs written');
