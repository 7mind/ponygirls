/**
 * The fixture of the third session recall canary: the first canary's 45 sessions, unchanged, and seventeen more
 * of the own project, written for the classes P and Q before the protocol was committed. `fixture-hook.mjs` gives
 * this module to the first canary's `prepare.mjs` in place of its own `fixture.mjs`, so that file writes and
 * indexes these sessions with the others. Synthetic; a session is made as the first canary makes one: the
 * generic turns of its subject, and what it holds beside them (`extra`).
 *
 * - **P** (`P_SESSIONS`, six): each holds, in what the user wrote, one thing a sentence can describe (a decision,
 *   a cause, a place) with a name of its own. The question of the class says the same in other words.
 * - **Beside P** (`P_NEIGHBOURS`, five): sessions on neighbouring things that answer nothing, so that a ranking
 *   by meaning has something to tell apart.
 * - **Q** (`Q_SESSIONS`, six): each holds one sentence of the assistant made of words that many sessions of its
 *   subject share (rollout, staging, migration, cache, ingest, export …), with a name of its own.
 */
import * as base from '../session-recall-canary/fixture.mjs';

export * from '../session-recall-canary/fixture.mjs';

const s = (id, subject, variant, day, extra) => ({ id, project: base.OWN_PROJECT, subject, variant, day, extra, counted: [], sub: null });
const noted = (text) => [['u', `Unrelated to this, but write it down so that it is not lost: ${text}`], ['a', 'Noted.']];

export const P_SESSIONS = [
  s('t26', 'oncall', 0, 12, noted('we agreed that the scoreboard stops refreshing while a referee enters a correction, and the pause is the flag `hold_board_refresh`.')),
  s('t27', 'audit', 1, 13, noted('the club secretaries got their mail twice because the mailer retried after a timeout that had in fact gone through; the guard `sent_digest_key` prevents it since Tuesday.')),
  s('t28', 'metrics', 2, 14, noted('the spare projector of the committee room is in the cupboard labelled `locker-n4`, behind the kit bags.')),
  s('t29', 'deps', 0, 15, noted('from spring the juniors under twelve play on a shortened pitch; its layout is the template `pitch-u12-compact`.')),
  s('t30', 'profiling', 1, 16, noted('the floodlights tripped the breaker because both masts were switched on in the same moment; they start one after the other now, through the relay sequence `stagger-masts-20s`.')),
  s('t31', 'export', 2, 17, noted('lost property from the changing rooms goes to the caretaker every Monday and is entered in the sheet `found-items-2026`.')),
];
export const P_NEIGHBOURS = [
  s('t32', 'oncall', 1, 12, noted('the committee room is booked through the caretaker, and its heating has to be asked for a day ahead.')),
  s('t33', 'audit', 2, 13, noted('the mail to the parents goes out on Fridays, after the fixtures of the weekend are confirmed.')),
  s('t34', 'metrics', 0, 14, noted('the projector in the bar has a broken remote; a new one is ordered.')),
  s('t35', 'deps', 1, 15, noted('the under-fourteens train on Wednesdays on the full pitch, the seniors after them.')),
  s('t36', 'profiling', 2, 16, noted('the bulbs of the floodlights were replaced with LEDs in October, and the masts were painted.')),
];
export const Q_SESSIONS = [
  s('t37', 'deploy', 0, 18, [['a', 'The rollout step timed out on staging because the migrate step still held a lock on the results table; the pipeline now sets `lock_timeout_rollout` before it migrates.']]),
  s('t38', 'cache', 1, 19, [['a', 'Stale data stayed in the standings namespace for minutes after an update because the cache dropped entries only when they expired; the hook `evict_on_result_write` drops them at once.']]),
  s('t39', 'migration', 1, 20, [['a', 'The slow statement of the migration on staging was the index on the venues table, built without the concurrent option; it runs under the wrapper `concurrent_index_guard` now.']]),
  s('t40', 'ingest', 1, 21, [['a', 'Files piled up in the inbox because the ingest worker doubled its retry delay after each failure and never reset it; the delay is capped by `retry_ceiling_s` now.']]),
  s('t41', 'export', 1, 22, [['a', 'The nightly export wrote zero rows because its date filter selected rows changed since yesterday in local time; the job reads its window from `export_window_utc` now.']]),
  s('t42', 'ci', 0, 23, [['a', 'The test suite failed about one run in ten because the integration tests shared one database and ran in a random order; each run gets its own through the fixture `isolated_db_per_run` now.']]),
];
export const NEW_SESSIONS = [...P_SESSIONS, ...P_NEIGHBOURS, ...Q_SESSIONS];
export const SESSIONS = [...base.SESSIONS, ...NEW_SESSIONS];
