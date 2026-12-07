/**
 * The content of Haystack, Chronicle and Manure for the second comparison of models: the fifth recall canary's
 * (which is the second canary's and what its class D needed), unchanged, and what the classes M, P and X of this
 * comparison need. `content-hook.mjs` gives this module to the second canary's `services.mjs` in place of its own
 * `content.mjs`; `add-artifacts.mjs` uploads the artifacts that have a host of their own. Blabber's messages are in
 * `blabber-content.mjs`. Everything is synthetic.
 *
 * `half` says for which half of the questions a piece was written: `dev` first, `held` last, after the development
 * half was fixed; no pilot and no probe touches what `held` questions ask.
 */
import * as base from '../recall-canary-5/content.mjs';

export * from '../recall-canary-5/content.mjs';

const U = 'user';
const A = 'assistant';
const session = (half, name, title, startedAt, messages) => ({ half, name, title, startedAt, messages });
const record = (half, name, type, title, description, tags) => ({ half, name, type, title, description, tags });

export const FURTHER_RECORDS = [
  // M: the record names what must be read elsewhere, or is what another source points to by its key.
  record('dev', 'decision-importer-batch-size', 'decision', 'The importer writes batches of 400 records', 'Decided: the Haystack importer writes batches of 400 records. The decision rests on the measurements that are kept in Manure as the artifact named granary-sweep-11; whoever doubts the number reruns that sweep.', ['haystack', 'importer']),
  record('dev', 'note-call-1207', 'fact', 'Outcome of the call of 7 December', 'Outcome: 45 days from now on, set through cache.keepWindowDays in the module of the build host; the old value stays in the history of the module.', ['call']),
  // P: no word of the question stands here.
  record('dev', 'decision-notebooks-erased', 'decision', 'Notebooks are erased before they leave the building', 'Decided: a notebook that goes to the vendor for repair is erased first, with the tool scrub-and-seal; its serial is noted on the inventory sheet.', ['hardware']),
  // X: found by the error\'s text.
  record('dev', 'pitfall-importer-schema-drift', 'pitfall', 'A refused batch after the schema was bumped', 'Pitfall: after a bump of the schema the importer refuses every batch with ERR_BATCH_SCHEMA_DRIFT until the shadow tables are rebuilt; the command haystack-reindex-shadow rebuilds them and takes about four minutes.', ['haystack', 'importer']),
  record('held', 'handoff-doubled-invoices', 'handoff', 'Doubled invoices: not finished', 'Half done: why some invoices have two rows in the ledger is not settled. What was found so far is in the Chronicle session titled "Ledger: one bill, two rows"; continue from its last reply.', ['ledger']),
  record('held', 'note-pair-d7', 'fact', 'Pair D7', 'slate-050 on plum-800; passes at both sizes.', ['palette']),
  record('held', 'fact-guest-wireless-rotation', 'fact', 'The wireless network of visitors changes every quarter', 'The passphrase of the guest Wi-Fi is changed on the first working day of January, April, July and October by the script rotate-lobby-psk; the current one is printed on the card at reception.', ['premises']),
];
export const RECORDS = [...base.RECORDS, ...FURTHER_RECORDS];

export const FURTHER_SESSIONS = [
  session('dev', 'inbox-slow-start-profile', 'Inbox dashboard: the first page takes eight seconds', '2026-11-26T09:40:00.000Z', [
    [U, 'The first page of the Inbox dashboard takes eight seconds after a deploy. Profile the start and keep the evidence.'],
    [A, 'Most of the time goes into compiling the templates on the first request; later requests take forty milliseconds. I recorded flame graphs of five cold starts and uploaded them to Manure as the artifact ember-trace-204, so that the next change can be held against them.'],
  ]),
  session('dev', 'hallway-screen-letters', 'The letters on the hallway screen are jagged', '2026-11-27T12:10:00.000Z', [
    [U, 'The big screen in the hallway shows jagged letters since yesterday. It was fine last week.'],
    [A, 'The browser of the screen had fallen back to a bitmap face, because the last cleanup removed the package with the outline faces. I put dejavu-outline-core back and pinned it, and the letters are fine.'],
  ]),
  session('dev', 'static-link-zstd', 'The static build stops in the linker', '2026-11-28T16:25:00.000Z', [
    [U, 'The static build of the exporter stops at the very end. Here is the last line of the log: ld: cannot find -lzstd_static'],
    [A, 'The linker asks for the static archive of the compression library, and the shell only has the shared one. The archive is in a separate output, zstd.static-dev; with it among the build inputs the line ld: cannot find -lzstd_static is gone and the exporter links.'],
  ]),
  session('held', 'ledger-one-bill-two-rows', 'Ledger: one bill, two rows', '2026-11-29T10:05:00.000Z', [
    [U, 'Some bills show up twice in the ledger since the middle of the month. Find out where the second row comes from.'],
    [A, 'I compared the doubled rows with the single ones. The doubles all belong to bills that were corrected after they were booked, and the second row is written a few milliseconds after the correction. Nothing in the application writes it: the application updates the row in place. The second row comes from the database itself, from the trigger trg_bill_mirror, which was meant to copy corrected bills into the audit table and has pointed at the ledger since the tables were renamed.'],
  ]),
  session('held', 'badge-dark-theme-contrast', 'Tokemon: the badge fails the contrast check on the dark theme', '2026-11-30T14:15:00.000Z', [
    [U, 'The badge fails the contrast check on the dark theme. Fix it and write down what you decide.'],
    [A, 'The foreground was too close to the background on the dark theme at the small size. I chose another pair that passes at both sizes and wrote it down in shared memory as the record note-pair-d7, since the palette file has no place for a comment.'],
  ]),
  session('held', 'tills-totals-early', 'The figures in the morning mail are a day old', '2026-12-01T08:20:00.000Z', [
    [U, 'The figures in the morning mail are from the day before yesterday again.'],
    [A, 'Since the clocks changed, the job that copies the totals of the tills ran before the tills had closed their day. It runs two hours later now, as the timer till-rollup-late, and this morning\'s mail had yesterday\'s figures.'],
  ]),
  session('held', 'spool-stale-lock', 'tallyd does not start after a crash', '2026-12-02T11:50:00.000Z', [
    [U, 'tallyd refuses to start after the crash of last night and names a file: /var/lib/tallyd/spool/.lock-0x3f'],
    [A, 'The file /var/lib/tallyd/spool/.lock-0x3f is a lock that is left behind when its owner is killed, and tallyd waits for it for ever. It is taken by tallyd-compactor.service, not by tallyd itself; that unit now removes it when it stops, and tallyd starts.'],
  ]),
];
export const SESSIONS = [...base.SESSIONS, ...FURTHER_SESSIONS];

/** Manure's further artifacts, each one file, with the host that uploaded it. */
export const FURTHER_ARTIFACTS = [
  { half: 'dev', name: 'granary-sweep-11', tags: ['dataset'], hostname: 'cinder-host-27' },
  { half: 'dev', name: 'ember-trace-204', tags: ['evidence'], hostname: 'tarn-builder-06' },
  { half: 'held', name: 'slate-review-0612', tags: ['evidence'], hostname: 'heron-desk-02' },
  { half: 'held', name: 'Pane renderer frame dumps', tags: ['evidence', 'ticket=OPS-4471'], hostname: 'kiln-yard-12' },
];
/** Every artifact that `add-artifacts.mjs` uploads: the fifth canary's and these. */
export const UPLOADED_ARTIFACTS = [...base.READ_ARTIFACTS, ...base.PILOT_READ_ARTIFACTS, ...FURTHER_ARTIFACTS];

/** Every text of the three services in which a gold token could stand, by place: the second canary's, the fifth canary's and this comparison's. */
export function allServicePlaces() {
  const earlier = base.servicePlaces();
  const fifth = base.furtherPlaces();
  return [
    ...Object.values(earlier).flat(),
    ...fifth.haystack.map((item) => ({ id: item.id, text: [item.shown, item.description].join('\n') })),
    ...fifth.chronicle.map((item) => ({ id: item.id, text: [item.title, ...item.messages].join('\n') })),
    ...fifth.manure.map((item) => ({ id: item.id, text: [item.shown, ...item.record].join('\n') })),
    ...FURTHER_RECORDS.map((item) => ({ id: item.name, text: [item.name, item.title, item.description, ...item.tags].join('\n') })),
    ...FURTHER_SESSIONS.map((item) => ({ id: item.name, text: [item.title, ...item.messages.map(([, text]) => text)].join('\n') })),
    ...FURTHER_ARTIFACTS.map((item) => ({ id: item.name, text: [item.name, ...item.tags, item.hostname].join('\n') })),
  ];
}
