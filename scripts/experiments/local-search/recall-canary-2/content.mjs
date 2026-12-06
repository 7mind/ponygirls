/**
 * The content of the three services of the fixture: Haystack's records, Chronicle's sessions and Manure's
 * artifacts. Every fact is invented; the names of the components are those of this repository, as in the first
 * canary's journal, so that a record reads as earlier work on the project. Nothing here names a question or says
 * which record a question is about. `project` stands for the fixture's project where a text needs it.
 */

/** A project that is not the session's: its records must never be shown under the scope of the project. */
export const OTHER_HAYSTACK_PROJECT = 'sandbox-tools';
export const OTHER_PROJECT_PATH = '/srv/checkouts/sandbox-tools';

const record = (name, type, title, description, tags) => ({ name, type, title, description, tags });
/** Haystack's records of the session's project (the key is `<project>:<name>`), and two of another project. */
export const RECORDS = [
  record('decision-haystack-nightly-export', 'decision', 'The nightly export of Haystack is one file of NDJSON', 'Decided: the nightly export writes every record of every project as one line of NDJSON to the file haystack-export-ledger.ndjson on the archive volume and keeps the last fourteen files.', ['haystack', 'export']),
  record('fact-chronicle-index-lanes', 'fact', 'The lanes of the indexing worker of Chronicle are set by one variable', 'On the build host the number of lanes of the indexing worker of Chronicle is read from CHRONICLE_INDEX_LANES when the service starts; the module sets four.', ['chronicle', 'indexing']),
  record('decision-embedding-gpu-watchdog', 'decision', 'A watchdog restarts the embedding server when its GPU is lost', 'Decided after two nights without embeddings: the unit embedding-gpu-watchdog checks the device every minute and restarts the embedding server when the GPU has fallen off the bus.', ['embedding-server', 'gpu']),
  record('pitfall-blabber-websocket-header', 'pitfall', 'The reverse proxy drops a header of the websocket upgrade of Blabber', 'Pitfall: the default list of forwarded headers of the proxy leaves out X-Blabber-Room-Epoch, so a client that reconnects is taken for a new one. The proxy module names the header since.', ['blabber', 'proxy']),
  record('decision-rites-skip-label', 'decision', 'A label keeps the Rites reviewer away from a merge request', 'Decided: a merge request that carries the label rites-skip-review is not reviewed by Rites; the label is for generated changes, and who set it is logged.', ['rites', 'review']),
  record('decision-manure-cold-tier', 'decision', 'Old artifacts of Manure move to a cold tier', 'Decided: an artifact that nobody opened for ninety days is moved to the bucket manure-cold-tier-b2; its metadata stays in the database, and a fetch brings the payload back.', ['manure', 'storage']),

  record('fact-chronicle-backup-schedule', 'fact', 'The archive of Chronicle is backed up every night', 'The backup of the archive of Chronicle runs every night to the backup host and keeps thirty nights; a restore was rehearsed once on a copy.', ['chronicle', 'backup']),
  record('decision-manure-backup-compression', 'decision', 'The database backups of Manure are compressed', 'Decided: the nightly dump of the database of Manure is compressed with zstd at level 12; the payload store is copied as it is.', ['manure', 'backup']),
  record('fact-haystack-suggestion-panel', 'fact', 'The dashboard of Haystack has a suggestion panel', 'The dashboard of Haystack shows a panel with records related to the one that is open; it asks the retrieval of the server and shows at most five.', ['haystack', 'dashboard']),
  record('decision-blabber-presence-flag', 'decision', 'Presence in Blabber can be switched off', 'Decided: the feature flag BLABBER_NO_PRESENCE switches off the presence indicators of Blabber for a deployment; rooms and messages are not affected.', ['blabber', 'feature-flag']),
  record('fact-blabber-metrics-loopback', 'fact', 'The metrics of Blabber are served on its loopback listener', 'Blabber serves its metrics on the loopback listener of the backend; the proxy does not forward the path, so they are read on the host only.', ['blabber', 'metrics']),
  record('decision-haystack-metrics-port', 'decision', 'The metrics endpoint of Haystack has a port of its own', 'Decided: the metrics endpoint of Haystack moved from the application port to port 9187, which the firewall leaves closed.', ['haystack', 'metrics']),
  record('fact-manure-payload-migration', 'fact', 'The payload store of Manure was migrated offline', 'The payload store of Manure moved to the new volume in an offline migration: the service was stopped, the files were copied and compared by digest, and the service was started on the new volume.', ['manure', 'migration']),
  record('fact-chronicle-raw-files', 'fact', 'Chronicle keeps the raw files of a session', 'Chronicle stores the raw files of every revision of a session on the archive volume, compressed; an index is rebuilt from them.', ['chronicle', 'storage']),
  record('decision-haystack-archived-purge', 'decision', 'Archived records of Haystack are purged after a time', 'Decided: a record of Haystack that has been archived for 400 days is purged with its revisions; a purge is logged with the key.', ['haystack', 'retention']),
  record('fact-embedding-server-admission', 'fact', 'The embedding server takes two requests at a time', 'The embedding server of the build host answers two requests at once for each client and queues eight more; a longer queue is refused.', ['embedding-server']),
  record('decision-tokemon-badge-compact', 'decision', 'The badge of Tokemon has a compact form', 'Decided: on a narrow terminal the badge of Tokemon is drawn in its compact form, which shows the quota as a bar without numbers.', ['tokemon', 'badge']),
  record('fact-rites-clone-experiment', 'fact', 'The clone depth of the Rites worker was tried at three depths', 'An experiment cloned the largest repository at three depths in the sandbox of the worker; all three stayed within its memory. The measurements were kept as an artifact.', ['rites', 'experiment']),
  record('fact-codegraph-index-measured', 'fact', 'The growth of the index of Codegraph was measured', 'The size of the index of Codegraph in a long-lived worktree was measured every day for three weeks; the dataset is the artifact codegraph-index-growth-3w.', ['codegraph', 'dataset']),

  record('decision-inbox-page-size', 'decision', 'The Inbox shows twenty open questions a page', 'Decided: the dashboard of the Inbox shows twenty open questions a page and loads the next page when the list is scrolled to its end.', ['inbox', 'dashboard']),
  record('fact-postgres-maintenance-window', 'fact', 'The maintenance window of the PostgreSQL cluster', 'The PostgreSQL cluster of the services is maintained on Sunday mornings; the services are stopped for at most ten minutes.', ['postgresql', 'maintenance']),
  record('pitfall-nix-store-walk', 'pitfall', 'Walking the Nix store recursively stalls the host', 'Pitfall: a recursive listing of the Nix store reads millions of entries and stalls every other job on the host; name the store path instead.', ['nix']),
  record('decision-checkpoint-commits', 'decision', 'Long work is committed as checkpoints', 'Decided: an agent that works for more than a quarter of an hour commits a checkpoint with a message that says what is unfinished.', ['workflow']),
  record('fact-artifact-host-listener', 'fact', 'The artifact host answers over TLS only', 'The artifact host has one public listener, for TLS; plain HTTP is closed at the provider.', ['artifact-host']),
  record('handoff-blabber-room-archive', 'handoff', 'Handoff: archiving rooms in the dashboard of Blabber', 'Half done: the dashboard lists archived rooms and can archive one; restoring a room and the confirmation dialogue are missing.', ['blabber', 'dashboard']),
  record('fact-haystack-token-rotation', 'fact', 'The agent tokens of Haystack are rotated by hand', 'The tokens that agents use for Haystack are replaced by hand: a new hash file, a reload, then the old token is removed.', ['haystack', 'tokens']),
];
export const OTHER_RECORDS = [
  record('decision-export-format', 'decision', 'Exports of the sandbox tools are CSV', 'Decided for the sandbox tools: the nightly export is a CSV file with a header line.', ['export']),
  record('fact-metrics-port', 'fact', 'The sandbox tools serve metrics', 'The sandbox tools serve their metrics on port 9300.', ['metrics']),
];

const session = (name, title, startedAt, messages) => ({ name, title, startedAt, messages });
const U = 'user';
const A = 'assistant';
/** Chronicle's sessions of the session's project, each as an earlier agent session of it was uploaded, and one of another project. */
export const SESSIONS = [
  session('collector-flaky-test', 'Chronicle collector: a suite that fails now and then', '2026-11-03T09:10:00.000Z', [
    [U, 'The suite of the Chronicle collector fails about once in thirty runs on the build host. Find out which test it is and why.'],
    [A, 'I ran the suite two hundred times with the limit of open files lowered to 256. Every failure is in CollectorRotationLeakTest: it opens the rotated file and never closes the handle, so a later test runs out of descriptors.'],
    [U, 'Fix the test, not the limit.'],
    [A, 'The handle is closed in a finally block now. Two hundred further runs passed with the lowered limit.'],
  ]),
  session('codegraph-watches', 'Codegraph indexer: no more watches', '2026-11-05T14:00:00.000Z', [
    [U, 'The Codegraph indexer logs that it cannot add more watches in the large worktree.'],
    [A, 'The worktree has more directories than the watch limit of the user allows. I wrote count-inotify-watches.sh, which counts the watches that each process holds: the indexer holds nearly all of them.'],
    [U, 'Do not raise the limit of the host for this.'],
    [A, 'The indexer watches only the directories that hold indexed files now; in the large worktree that is about a tenth of what it watched before.'],
  ]),
  session('tokemon-badge-colours', 'Tokemon: the colours of the badge', '2026-11-07T11:30:00.000Z', [
    [U, 'The badge of Tokemon should show at a glance when the quota is used up. Propose colours that work on dark and on light terminals.'],
    [A, 'For an exhausted quota the badge takes the palette entry ember-red, for a quota of more than half moss-green, and the default foreground in between. I checked both on the two terminal themes of the repository.'],
    [U, 'Good. Keep the bar itself uncoloured.'],
    [A, 'Done: only the label is coloured; the bar keeps the default foreground.'],
  ]),
  session('inbox-preview', 'Inbox dashboard: a preview on the home network', '2026-11-09T16:20:00.000Z', [
    [U, 'I want to look at the dashboard of the Inbox from my tablet before it is deployed.'],
    [A, 'The preview server runs on the workstation and is reached on the home network under the alias inbox-preview-lan; it serves the built dashboard and passes API calls on to the test instance.'],
    [U, 'Does it survive a reboot?'],
    [A, 'No: it is a process of this session and ends with it. A user unit would be the next step if the preview is to stay.'],
  ]),
  session('chronicle-database-bloat', 'PostgreSQL: the database of Chronicle grows', '2026-11-12T08:45:00.000Z', [
    [U, 'The database of Chronicle is twice the size it had a month ago, with about the same number of sessions. Why?'],
    [A, 'Nearly all of the growth is dead rows in the table chunk_annotation_staging: its rows are deleted in bulk after every publication, and autovacuum never caught up with it. A manual vacuum of that table gave back eleven gigabytes.'],
    [U, 'Make autovacuum keep up with that table.'],
    [A, 'The table has a lower autovacuum scale factor of its own now; after two days of publications its size is stable.'],
  ]),
  session('haystack-browser-pin', 'Haystack browser suite: screenshots change after an update', '2026-11-14T13:05:00.000Z', [
    [U, 'The screenshots of the browser suite of Haystack changed after the last update of the system, without any change of the dashboard.'],
    [A, 'The update brought a new browser, which renders the fonts a little differently. The suite takes its browser from the overlay attribute haystackPinnedChromium now, so an update of the system no longer changes the screenshots.'],
    [U, 'And when we do want a newer browser?'],
    [A, 'Then the pin is moved in one commit together with the new reference screenshots.'],
  ]),

  session('chronicle-restore-rehearsal', 'Chronicle backups: a restore rehearsal', '2026-11-16T10:00:00.000Z', [
    [U, 'Rehearse a restore of the backup of Chronicle on a copy, and tell me how long it takes.'],
    [A, 'The restore of last night\'s backup into an empty cluster took 41 minutes, most of it for the indexes. The restored archive answered a search and returned the raw files of three sessions that I compared by digest.'],
    [U, 'Was anything missing?'],
    [A, 'No. The sessions that were uploaded after the backup had started are not in it, as expected.'],
  ]),
  session('blabber-metrics-dashboard', 'Blabber: a dashboard for its metrics', '2026-11-18T15:40:00.000Z', [
    [U, 'I would like a dashboard with the metrics of Blabber: rooms, messages a minute, open websockets.'],
    [A, 'The metrics are served on the host only, so the dashboard reads them through a tunnel to the host. I drew three panels: rooms with activity, messages a minute, open websockets; the mock-up is uploaded as an artifact.'],
    [U, 'Leave the endpoint where it is for now.'],
    [A, 'Nothing of the endpoint was changed.'],
  ]),
  session('manure-migration-plan', 'Manure: planning the migration of the payload store', '2026-11-19T09:30:00.000Z', [
    [U, 'Plan the move of the payload store of Manure to the new volume. It may be offline.'],
    [A, 'The runbook has five steps: stop the service, copy the files, compare every file by digest, switch the data directory, start the service. I uploaded it as an artifact. Somebody should read it before the weekend.'],
    [U, 'I will find somebody.'],
    [A, 'Noted. I have not started anything.'],
  ]),
  session('embedding-batch-benchmark', 'Embedding server: which batch size', '2026-11-21T12:15:00.000Z', [
    [U, 'Which batch size should the clients of the embedding server use?'],
    [A, 'On the GPU of the build host batches of eight gave the best throughput; larger batches were not faster and made the slowest request three times as slow. The measurements are uploaded as a dataset.'],
    [U, 'Set eight in the modules.'],
    [A, 'Done for the three services that embed.'],
  ]),
  session('tokemon-badge-flicker', 'Tokemon: the badge flickers', '2026-11-23T17:00:00.000Z', [
    [U, 'The badge of Tokemon flickers in my narrow split. Have a look.'],
    [A, 'Near the width where the long form no longer fits, the badge changes its form at every repaint. I took screenshots of both states and uploaded them.'],
    [U, 'Then fix it here.'],
    [A, 'The form is chosen once for a width now and kept until the terminal is resized.'],
  ]),
  session('rites-clone-writeup', 'Rites: writing up the clone depth experiment', '2026-11-25T10:50:00.000Z', [
    [U, 'Write up the experiment with the clone depths of the Rites worker.'],
    [A, 'The report says what was tried, the three depths and the memory at each. The memory profile of the worker is uploaded as evidence and linked from the report.'],
    [U, 'Is the table of measurements in the report itself?'],
    [A, 'Yes, the report holds the table.'],
  ]),
  session('flake-evaluation', 'Nix: the evaluation of the flake is slow', '2026-11-27T09:00:00.000Z', [
    [U, 'The evaluation of the flake takes more than a minute. Where does the time go?'],
    [A, 'Most of it goes to the checks that import the whole package set once each. With one shared import the evaluation takes eighteen seconds.'],
  ]),
  session('drafts-wording', 'Docs: the wording of the rules for drafts', '2026-11-29T14:30:00.000Z', [
    [U, 'The rules for drafts are hard to read. Make them plainer without changing what they say.'],
    [A, 'I rewrote the six rules as six sentences, each with one verb, and kept the example. Nothing was added or left out.'],
  ]),
];
export const OTHER_SESSIONS = [
  session('sandbox-export', 'Sandbox tools: the export', '2026-11-20T10:00:00.000Z', [
    [U, 'Which format does the export of the sandbox tools have?'],
    [A, 'A CSV file with a header line; the metrics of the tools are served on another port.'],
  ]),
];

const artifact = (name, tags) => ({ name, tags });
/** Manure's artifacts of the session's project: name and tags; and one of another project. The payload of each is one line that says nothing. */
export const ARTIFACTS = [
  artifact('blabber-soak-w47-report', ['report', 'blabber', 'load-test']),
  artifact('Haystack importer throughput dataset', ['dataset', 'haystack', 'importer', 'series=importer-bench-3']),
  artifact('chronicle-drawer-mockup-v4', ['mockup', 'chronicle', 'drawer']),
  artifact('Rites worker memory profile', ['evidence', 'rites', 'rig=forge-07']),

  artifact('codegraph-index-growth-3w', ['dataset', 'codegraph']),
  artifact('Embedding server batch size benchmark', ['dataset', 'embedding-server']),
  artifact('Chronicle restore rehearsal log', ['evidence', 'chronicle', 'backup']),
  artifact('Blabber metrics dashboard mock-up', ['mockup', 'blabber', 'metrics']),
  artifact('Manure payload migration runbook', ['plan', 'manure', 'migration']),
  artifact('Tokemon badge screenshots', ['evidence', 'tokemon']),
  artifact('Inbox dashboard preview build', ['build', 'inbox']),
  artifact('Rites clone depth report', ['report', 'rites']),
];
export const OTHER_ARTIFACTS = [artifact('Sandbox tools export sample', ['dataset', 'export'])];
export const ARTIFACT_PAYLOAD = 'A placeholder payload of a fixture artifact.\n';
export const ARTIFACT_HOST = 'workstation';

/** Every text of the three services in which a gold token could stand, by place. */
export function servicePlaces() {
  return {
    haystack: [...RECORDS, ...OTHER_RECORDS].map((item) => ({ id: item.name, text: [item.name, item.title, item.description, ...item.tags].join('\n') })),
    chronicle: [...SESSIONS, ...OTHER_SESSIONS].map((item) => ({ id: item.name, text: [item.title, ...item.messages.map(([, text]) => text)].join('\n') })),
    manure: [...ARTIFACTS, ...OTHER_ARTIFACTS].map((item) => ({ id: item.name, text: [item.name, ...item.tags, ARTIFACT_PAYLOAD].join('\n') })),
  };
}
