/**
 * The content of the three services for the fifth recall canary: the second canary's, unchanged, and what the
 * class D needs. `content-hook.mjs` gives this module to the second canary's `services.mjs` in place of its own
 * `content.mjs`, so that file is run as it is and loads these sessions with the others.
 *
 * - **Chronicle**: four more sessions (three for the counted questions, one for the pilot). In each the answer
 *   stands in one long reply of the assistant, after more than 300 characters of it: `recall` cuts a hit's
 *   excerpt at 300 characters, so no excerpt of that message shows it; `read_message_context`, the call of the
 *   hit's read line, returns the message.
 * - **Manure**: four more artifacts (three counted, one pilot), uploaded by `add-artifacts.mjs` after the
 *   services are up, since each has a host name of its own, which the second canary's upload cannot give.
 *   The answer stands in the artifact's record (`hostname`), which
 *   `get_artifact`, the call of the hit's read line, returns, and which a hit's line and excerpt do not show.
 */
import * as base from '../recall-canary-2/content.mjs';

export * from '../recall-canary-2/content.mjs';

const U = 'user';
const A = 'assistant';
const session = (name, title, startedAt, messages) => ({ name, title, startedAt, messages });
export const READ_SESSIONS = [
  session('rites-reviewer-retries', 'Rites reviewer: retries when the model endpoint times out', '2026-11-12T10:20:00.000Z', [
    [U, 'When the model endpoint times out, the Rites reviewer asks again at once, three times in a second, and then gives the review up. Give it a proper retry schedule and tell me which one you chose.'],
    [A, 'I first looked at what the reviewer does today. It catches the timeout in the function that posts the review request, sleeps for a fixed fifty milliseconds and asks again; after the third failure it marks the merge request as not reviewed. That explains the bursts in the endpoint\'s log: whenever the endpoint is slow, every waiting reviewer asks again in the same instant. I tried three schedules against a recording of last week\'s slow hours: a fixed wait of five seconds, a doubling wait without randomness, and a wait drawn anew from the previous one. The fixed wait kept the bursts, only later. The doubling wait spread the first retry and bunched the later ones. The third kept the endpoint\'s queue below ten requests in every replayed hour and delayed no review by more than two minutes, so it is the one I kept. It is registered in the reviewer\'s table of schedules under the name decorrelated-jitter-90 and is the default from now on.'],
    [U, 'Good. Leave the other two in the table, in case we want to compare again.'],
  ]),
  session('haystack-importer-night-stall', 'Haystack importer: it stands still at night', '2026-11-18T07:45:00.000Z', [
    [U, 'The Haystack importer stands still for about forty minutes every night, a little after two. Nothing is in its log for that time. Find out what it waits for.'],
    [A, 'The importer itself is idle in that time, so I looked at the database rather than at the process. Its connection is open and in a transaction the whole forty minutes, and the statement it shows is the plain insert of a batch, which normally takes milliseconds. I then listed what else runs at that hour: the nightly export, the vacuum of the large tables and the job that rebuilds the search statistics. The export only reads. The vacuum does not block an insert. The statistics job, though, takes a lock for its whole run so that two of them never overlap, and the importer asks for the same lock before each batch, since both move the same cursor. The waiting is therefore no fault of the importer: it queues behind the statistics job. The lock both of them take is the advisory lock that the schema names import_cursor_guard. I gave the statistics job its own lock and the importer no longer stops.'],
    [U, 'Fine. Write that down for whoever adds the next nightly job.'],
  ]),
  session('manure-viewer-thumbnails', 'Manure viewer: thumbnails of very large images', '2026-11-21T15:05:00.000Z', [
    [U, 'The viewer of Manure shows a broken picture for the thumbnails of very large scans, the maps for instance. Smaller pictures are fine. Find the cause and fix it without making every thumbnail slower.'],
    [A, 'The thumbnails are made by a small worker that the viewer starts for each picture. For the large scans that worker ends with a signal and writes nothing, and the viewer then shows the broken picture. I ran the worker by hand on one of the maps: it is ended by the kernel for the memory it asks for, because it decodes the whole picture at full size before it scales it down. Decoding at a reduced size is possible for these formats, and the library does it when it is told how many pixels the result may have. The worker told it nothing, so the library took the picture as it is. I added a setting for that number and set it so that a decoded picture never takes more than a few hundred megabytes; small pictures are below it anyway and are decoded as before, so nothing got slower. The setting is read from the environment variable MANURE_THUMB_PIXEL_BUDGET when the worker starts, and the module of the service sets it.'],
    [U, 'Good. Put the number into the module\'s options rather than a constant.'],
  ]),
];
export const PILOT_READ_SESSIONS = [
  session('codegraph-stale-symbols', 'Codegraph: symbols of deleted files stay in the index', '2026-11-24T13:30:00.000Z', [
    [U, 'Codegraph still returns symbols of files that were deleted weeks ago. Find out why they stay and remove them properly.'],
    [A, 'I compared the index with the worktree first: about four hundred files of the index no longer exist, all of them deleted while the indexer was not running. The indexer learns of a deletion only from the event the kernel sends, so what was deleted while it was down is never noticed. On start it walks the worktree and indexes what is new or changed, and it never asks the other way round: which indexed files are gone. I added that pass. It runs once on start and then every night, takes the list of indexed files, checks each against the worktree and removes the rows of those that are gone, in batches so that the index stays usable meanwhile. The four hundred stale files were removed in the first run, and a search no longer returns their symbols. The pass is a job of its own in the indexer\'s schedule and is listed there as sweep-orphaned-symbols; its log says how many files each run removed.'],
  ]),
];
export const SESSIONS = [...base.SESSIONS, ...READ_SESSIONS, ...PILOT_READ_SESSIONS];

/**
 * Haystack: one more record, for the class L (amendment 1). A hit of Haystack shows one field of the record, cut at
 * 300 characters; the answer stands at the end of a description of more than 600, so no hit shows it, and
 * `mcp__haystack__get`, a direct tool, returns the record.
 */
export const READ_RECORDS = [
  { name: 'pitfall-historian-double-draft', type: 'pitfall', title: 'The Historian drafts an episode twice after the clock of the host steps back', tags: ['historian', 'journal', 'clock'],
    description: 'Pitfall: when the clock of the host steps back, as it does after a resume from suspend on the build host, the Historian takes the episode it has just drafted for one that is still due and drafts it again. The journal then holds the same episode twice, under two ids. It was seen three times in November, each time in the morning after the nightly suspend. The drafts are not wrong, only double, and a reader of the journal cannot tell to which of the two a later claim refers. The cause was that the time an episode is due was held against the wall clock; it is held against the monotonic clock since, and a double is no longer drafted. For a test the old comparison can be switched back on with the environment variable HISTORIAN_DRAFT_WALLCLOCK.' },
];
export const RECORDS = [...base.RECORDS, ...READ_RECORDS];

/** Manure's further artifacts: the name, the tags and the host that uploaded it. Each is one file, as the second canary's are. */
export const READ_ARTIFACTS = [
  { name: 'Historian drafting latency traces', tags: ['evidence', 'historian', 'latency'], hostname: 'anvil-rig-31' },
  { name: 'Pi gateway failover drill recording', tags: ['evidence', 'gateway', 'drill'], hostname: 'quarry-node-58' },
  { name: 'Tools explorer catalog snapshots', tags: ['dataset', 'tools-explorer', 'catalog'], hostname: 'smelter-bay-04' },
];
export const PILOT_READ_ARTIFACTS = [
  { name: 'Context archive compaction samples', tags: ['dataset', 'context-archive', 'compaction'], hostname: 'lathe-box-17' },
];
/** The texts of the further content in which a gold token could stand, by place, as the second canary's `servicePlaces` gives its own. */
export function furtherPlaces() {
  return {
    chronicle: [...READ_SESSIONS, ...PILOT_READ_SESSIONS].map((item) => ({ id: item.name, title: item.title, messages: item.messages.map(([, text]) => text) })),
    haystack: READ_RECORDS.map((item) => ({ id: item.name, shown: [item.name, item.title, ...item.tags].join('\n'), description: item.description })),
    manure: [...READ_ARTIFACTS, ...PILOT_READ_ARTIFACTS].map((item) => ({ id: item.name, shown: [item.name, ...item.tags].join('\n'), record: [item.hostname] })),
  };
}
