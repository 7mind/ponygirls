/**
 * What the follow-up adds to the second canary's content (../recall-canary-2/content.mjs): six Haystack records of
 * the session's project, each the one place of the answer of a new question of class F. Every fact is invented.
 * They are put after the second canary's services are up (extra-records.mjs).
 */
import { servicePlaces as basePlaces } from '../recall-canary-2/content.mjs';

const record = (name, type, title, description, tags) => ({ name, type, title, description, tags });
export const EXTRA_RECORDS = [
  record('decision-codegraph-skiplist', 'decision', 'Codegraph skips what a file at the root of the worktree names', 'Decided: the Codegraph indexer skips every path that the file codegraph-skiplist.txt at the root of a worktree names; generated sources are listed there.', ['codegraph', 'indexing']),
  record('fact-inbox-digest-unit', 'fact', 'The digest of the Inbox is sent by a user unit', 'The daily digest of the open questions of the Inbox is sent by the user unit inbox-digest-mailer, which a timer starts at seven in the morning.', ['inbox', 'digest']),
  record('pitfall-tokemon-decimal-comma', 'pitfall', 'Tokemon misread the quota under a locale with a decimal comma', 'Pitfall: under a locale that writes decimals with a comma Tokemon read the quota a thousand times too large. Its wrapper sets TOKEMON_FORCE_C_LOCALE since.', ['tokemon', 'locale']),
  record('decision-postgres-backup-role', 'decision', 'The base backup of the PostgreSQL cluster has a role of its own', 'Decided: the nightly base backup of the PostgreSQL cluster connects as the role pg_backup_nightly, which may replicate and read and nothing else.', ['postgresql', 'backup']),
  record('fact-artifact-host-mirror', 'fact', 'The payloads of the artifact host are mirrored', 'The payloads of the artifact host are copied every hour to the volume mirror-vol-east; the database of the host is not part of the mirror.', ['artifact-host', 'mirror']),
  record('decision-drafts-done-tag', 'decision', 'A finished draft is tagged before it is moved', 'Decided: a draft that is finished gets a Git tag with the prefix drafts-done/ and its name before the file is moved to the archive directory of the drafts.', ['docs', 'drafts']),
];

/** Every text of the three services in which a gold token could stand, by place, with the added records. */
export function servicePlaces() {
  const places = basePlaces();
  return { ...places, haystack: [...places.haystack, ...EXTRA_RECORDS.map((item) => ({ id: item.name, text: [item.name, item.title, item.description, ...item.tags].join('\n') }))] };
}
