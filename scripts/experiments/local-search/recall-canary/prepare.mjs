#!/usr/bin/env node
/**
 * Prepares what every subject run starts from, once: the project directory, the seeded session after its
 * compaction, and the Historian's journal of that project. It asks no model and no service.
 *
 *   node prepare.mjs --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --out NEW_DIRECTORY --project NEW_DIRECTORY
 *
 * `--out` is a private directory (under $XDG_RUNTIME_DIR); `--project` is the working directory of every subject
 * session, whose path the subjects see and the journal is bound to: a new directory with a name that says nothing.
 *
 * The session is written through Pi's own session manager and its results are archived by the context archive's
 * own planner, as in the comparison of models. The journal is written through the Historian's own store, each
 * episode as one earlier session commits it: captured evidence, then a commit of one proposal.
 */
import { copyFileSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { namedArguments } from '../semantic-check/arguments.mjs';
import { appendSurvey, closingReply } from '../model-comparison/history.mjs';
import { sessionDocuments } from './documents.mjs';
import { COMPACTION_SUMMARY, EPISODES } from './fixture.mjs';
import { loadFixtureModules, loadSdk, sha256 } from './harness.mjs';

const options = namedArguments(process.argv.slice(2), ['pi', 'extensions', 'out', 'project'], 'usage: node prepare.mjs --pi PI_PACKAGE --extensions EXTENSIONS_BUNDLE --out NEW_DIRECTORY --project NEW_DIRECTORY');
const PLANNING_CONTEXT_WINDOW = 1000;
const MAX_PLANNING_ROUNDS = 20;
export const SESSION_FILE = 'session.jsonl';
/** What a run copies into its agent directory where its session has the journal. */
export const AGENT_SEED = 'agent-seed';
const META = { provider: 'fixture', model: 'fixture', thinking: 'off', objective: 'v2', usage: null };
/** The synthetic sessions that wrote the journal did so a day apart, each at noon. */
const FIRST_EPISODE_DAY = Date.UTC(2026, 10, 20, 12, 0, 0);
const DAY_MS = 86_400_000;

const sdk = await loadSdk(options.pi);
const { archive, store: storeModule, evidence: evidenceModule, model, project: projectModule } = await loadFixtureModules(options.pi, options.extensions);
const documents = sessionDocuments();

mkdirSync(options.out, { mode: 0o700 });
mkdirSync(options.project, { recursive: true, mode: 0o700 });
const sessionDirectory = join(options.out, 'sessions');
mkdirSync(sessionDirectory, { mode: 0o700 });

// 1. The survey, archived by the extension's planner, then compacted with nothing kept.
const manager = sdk.SessionManager.create(options.project, sessionDirectory);
const { results, closingTimestamp } = appendSurvey(manager, [...documents.archived, ...documents.recent]);
const ledger = new archive.ArchiveLedger();
let rounds = 0;
for (; rounds < MAX_PLANNING_ROUNDS; rounds++) {
  const plan = archive.planArchiveWith(ledger, manager.getBranch(), manager.buildSessionProjection().entries, PLANNING_CONTEXT_WINDOW, archive.DEFAULT_POLICY, { tokens: null, protectedTargets: new Set() });
  if (plan.entries.length === 0) break;
  for (const draft of plan.entries) {
    if (draft.type === 'custom') manager.appendCustomEntry(draft.customType, draft.data);
    else if (draft.type === 'context_edit') manager.appendContextEdit(draft.targetId, draft.replacement);
    else throw new Error(`the planner drafted a ${draft.type}`);
  }
}
if (rounds === MAX_PLANNING_ROUNDS) throw new Error('the planner did not come to its end');
const archives = archive.archivesOnBranch(manager.getBranch(), ledger);
const archivedIds = new Set(archives.map(({ record }) => record.entryId));
const wanted = new Set(documents.archived.map((document) => results.get(document.key)));
if (archivedIds.size !== wanted.size || [...wanted].some((id) => !archivedIds.has(id)) || archives.some(({ record, active }) => record.selection.kind !== 'result' || !active)) {
  throw new Error(`the planner archived ${archivedIds.size} entries; the ${wanted.size} results of the fixture were wanted, each as a result`);
}
manager.appendMessage(closingReply(closingTimestamp));
const tokensBefore = manager.buildSessionProjection().messages.reduce((total, message) => total + sdk.estimateTokens(message), 0);
manager.appendCompaction(COMPACTION_SUMMARY, null, tokensBefore);
copyFileSync(manager.getSessionFile(), join(options.out, SESSION_FILE));

// 2. The journal of the project, through the Historian's store.
const project = projectModule.resolveProject(options.project);
const journalDirectory = join(options.out, AGENT_SEED, 'historian', 'projects', evidenceModule.digest(project));
mkdirSync(journalDirectory, { recursive: true, mode: 0o700 });
const journal = new storeModule.JournalStore(join(journalDirectory, 'journal.sqlite'), project);
EPISODES.forEach((episode, number) => {
  const at = new Date(FIRST_EPISODE_DAY + number * DAY_MS);
  const evidence = evidenceModule.evidenceFromEntry(episode.session, 'root', { type: 'message', id: `entry-${number + 1}`, parentId: null, timestamp: at.toISOString(),
    message: { role: 'user', content: `Synthetic evidence of the fixture episode ${number + 1}.`, timestamp: at.getTime() } });
  journal.capture(episode.session, true, [], [evidence], []);
  const [revision] = journal.commit(journal.batch(episode.session, model.MAX_BATCH_EVENTS), [{ episodeId: null, expectedRevision: 0, title: episode.title, kind: episode.kind, status: episode.status,
    claims: episode.claims.map((claim) => ({ ...claim, evidence: [evidence.ref] })) }], META);
  if (revision === undefined) throw new Error(`episode ${number + 1} was not committed`);
});
journal.close();

const prepared = {
  preparedAt: new Date().toISOString(),
  archived: archives.length, recent: documents.recent.length, episodes: EPISODES.length,
  session: { file: SESSION_FILE, sha256: sha256(readFileSync(join(options.out, SESSION_FILE))), entries: manager.getEntries().length },
  journal: { seed: AGENT_SEED, sha256: sha256(readFileSync(join(journalDirectory, 'journal.sqlite'))) },
  // The project's path is kept beside the prepared files only; what is committed names it by this digest.
  projectSha256: sha256(project),
};
writeFileSync(join(options.out, 'prepared.json'), `${JSON.stringify(prepared, null, 1)}\n`);
writeFileSync(join(options.out, 'project-path'), project);
console.log(JSON.stringify(prepared, null, 1));
