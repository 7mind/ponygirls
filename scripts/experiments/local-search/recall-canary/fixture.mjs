/**
 * The content of the fixture project: the Historian's journal (synthetic: twelve episodes that no real session
 * wrote), which documents of the first check's public corpus a session's archive holds, and the fixture's own
 * texts of the history. Nothing here names a question or says which episode a question is about.
 */

/** The keys of the eight documents that the questions of class A are about; they are archived with the others. */
export const ANSWERING_DOCUMENTS = ['d063', 'd500', 'd018', 'd293', 'd127', 'd053', 'd044', 'd256'];

export const SURVEY_REQUEST = 'Survey this repository for me before I ask questions about it: read its documents and sources, look at its Git history, search it and list its files as you see fit. Do not summarise; I will ask afterwards.';
/** The summary that the history holds in place of everything before it, in the form of Pi's own compaction summaries. It names no tool. */
export const COMPACTION_SUMMARY = [
  '## Goal',
  'The user asked for a survey of this repository (documents, sources, Git history, searches, listings) and will ask questions about earlier work on it.',
  '',
  '## Progress',
  '- The survey is done: some dozens of shell commands ran (`cat` and `sed -n` of documents and source files, `git log`, `git show`, `git diff`, `rg` searches, file listings).',
  '- Their output is no longer in context: it was moved to the context archive of this session.',
  '',
  '## Next',
  'Answer the user\'s questions.',
].join('\n');

const claim = (section, basis, text) => ({ section, basis, text });
/**
 * The journal: each episode as one earlier session of the project committed it, the oldest first. Every fact in
 * them is invented; the names of the components are those of this repository, so that an episode reads as work on
 * the project whose tool output the archive holds.
 */
export const EPISODES = [
  { session: 'earlier-session-01', title: 'Embedding server: slow start after a reboot', kind: 'investigation', status: 'succeeded', claims: [
    claim('objective', 'reported', 'Find out why the embedding server needs several minutes to become active after the build host was restarted.'),
    claim('observation', 'observed', 'Nearly all of the start was spent fetching the model weights again: the cache directory lay under /run and was empty after every reboot.'),
    claim('decision', 'decision', 'The weight cache moves to /var/cache/embedding-weights, which survives a reboot; the unit keeps its long start timeout until the first start from the new place was measured.'),
    claim('outcome', 'observed', 'The first start from the persistent cache took 38 seconds.'),
  ] },
  { session: 'earlier-session-02', title: 'Manure: large uploads stall behind the reverse proxy', kind: 'investigation', status: 'succeeded', claims: [
    claim('observation', 'observed', 'Uploads of more than about 64 MiB stopped making progress for minutes at a time while the client kept sending.'),
    claim('observation', 'observed', 'The reverse proxy wrote each request body to a temporary file before it passed anything on, and the disk of the proxy host was slow.'),
    claim('learning', 'observed', 'With proxy_request_buffering switched off for the upload location the stall was gone; chunk acknowledgements then arrive while the upload runs.'),
    claim('decision', 'decision', 'The setting is made in the module of the proxy, for the upload location alone; every other location keeps the default.'),
  ] },
  { session: 'earlier-session-03', title: 'Chronicle: a window for the nightly reindex', kind: 'deployment', status: 'succeeded', claims: [
    claim('objective', 'reported', 'Give the nightly reindex of Chronicle a fixed place in the night, so that it no longer overlaps the backup.'),
    claim('observation', 'observed', 'The backup of the archive ended between 03:05 and 03:15 UTC on the seven nights that were looked at.'),
    claim('decision', 'decision', 'The reindex timer fires at 03:40 UTC every night, after the backup; it is skipped when the backup is still running.'),
    claim('outcome', 'observed', 'On the first night the reindex of the largest owner took 23 minutes and ended before the morning load.'),
  ] },
  { session: 'earlier-session-04', title: 'Haystack: the importer rejects titles with a tab', kind: 'blocker', status: 'succeeded', claims: [
    claim('observation', 'observed', 'The bulk importer refused a batch because some titles held a tab character, which the wire format uses as its separator.'),
    claim('decision', 'decision', 'At import a tab in a title is replaced by one space, and the record is imported.'),
    claim('procedure', 'observed', 'The ids of the records that had been refused before the change were written to import-rejects-tabs.tsv beside the batch, and the batch was imported again from that list.'),
  ] },
  { session: 'earlier-session-05', title: 'Browser suite: the check drawer-focus fails now and then', kind: 'investigation', status: 'inconclusive', claims: [
    claim('observation', 'observed', 'The browser check drawer-focus failed in a few of two hundred runs; every failure fell in a run in which the browser\'s GPU process had restarted.'),
    claim('learning', 'hypothesis', 'A focus event may be lost while the GPU process restarts; this was not reproduced on purpose.'),
    claim('decision', 'decision', 'Until it is reproduced the check runs under the label quarantine-gpu-restart: it is reported and does not fail the suite.'),
  ] },
  { session: 'earlier-session-06', title: 'Blabber: how long the messages of idle rooms are kept', kind: 'discovery', status: 'succeeded', claims: [
    claim('observation', 'observed', 'Rooms that nobody had written to for months held most of the stored messages.'),
    claim('decision', 'decision', 'Messages of a room without activity are removed after half a year; a room with any activity keeps everything.'),
    claim('procedure', 'decision', 'The removal is the job RoomRetentionSweep, which runs once a day and removes at most ten thousand messages a run.'),
  ] },
  { session: 'earlier-session-07', title: 'Rites: the worker runs out of memory on a large clone', kind: 'experiment', status: 'succeeded', claims: [
    claim('observation', 'observed', 'The worker was ended by the kernel for lack of memory while it cloned the largest repository in full.'),
    claim('procedure', 'observed', 'Clones with a bounded history were tried at three depths; all three finished within the sandbox\'s memory.'),
    claim('decision', 'decision', 'The worker reads the depth of its clones from the environment variable RITES_CLONE_DEPTH, and the module sets a shallow default.'),
  ] },
  { session: 'earlier-session-08', title: 'Artifact host: certificate renewal fails', kind: 'deployment', status: 'blocked', claims: [
    claim('observation', 'observed', 'The renewal of the artifact host\'s certificate failed: the challenge over HTTP cannot reach the host, whose port 80 is closed at the provider.'),
    claim('decision', 'decision', 'The renewal changes to the DNS challenge. Its token is kept as the secret acme-dns-token-artifacts and is readable by the renewal unit alone.'),
    claim('outcome', 'reported', 'Blocked: the DNS provider\'s account that can create the token is the owner\'s, who has not created it yet.'),
  ] },
  { session: 'earlier-session-09', title: 'Codegraph: the index of a long-lived worktree keeps growing', kind: 'investigation', status: 'ongoing', claims: [
    claim('observation', 'observed', 'The index directory of a worktree that had been in use for three weeks was several times the size of a fresh one.'),
    claim('learning', 'hypothesis', 'Entries of files that were deleted or renamed may never be removed; the size by kind of entry has not been measured yet.'),
  ] },
  { session: 'earlier-session-10', title: 'Tokemon: the badge flickers on narrow terminals', kind: 'discovery', status: 'succeeded', claims: [
    claim('observation', 'observed', 'Below about sixty columns the badge alternated between its long and its compact form at every repaint.'),
    claim('decision', 'decision', 'The compact form is chosen once for a width and kept until the terminal is resized.'),
  ] },
  { session: 'earlier-session-11', title: 'Inbox: the order of open questions', kind: 'discovery', status: 'succeeded', claims: [
    claim('observation', 'reported', 'The owner found that an old urgent question was listed below newer ones of no urgency.'),
    claim('decision', 'decision', 'Open questions are ordered by urgency first and by age within one urgency, the oldest first.'),
  ] },
  { session: 'earlier-session-12', title: 'PostgreSQL: rehearsal of the minor upgrade', kind: 'deployment', status: 'succeeded', claims: [
    claim('procedure', 'observed', 'The minor upgrade was rehearsed on a copy of the cluster: stop, replace the binaries, start, run the suites of the three services.'),
    claim('outcome', 'observed', 'All suites passed on the upgraded copy, and the restart took less than a minute.'),
    claim('decision', 'decision', 'The upgrade of the real cluster is done in the next maintenance window, by the same steps.'),
  ] },
];
