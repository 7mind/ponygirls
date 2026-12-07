// The pane of the Historian on its Journal tab: what it draws of a real journal, what its keys and the mouse do, what
// it reads and when, and what it does with a journal that is missing, empty, unreadable or holds text unsafe to draw.
import assert from 'node:assert/strict';
import test, { afterEach } from 'node:test';
import { DatabaseSync } from 'node:sqlite';
import { join } from 'node:path';
import { visibleWidth } from '@earendil-works/pi-tui';
import { renderLayoutFrame } from '@earendil-works/pi-tui/dist/layout.js';
import { PLAIN_THEME } from '@ponygirls/pi-ui';
import { HistorianPane, MIN_SPLIT_ROWS, PI_ROWS, REFRESH_MS } from '../src/pane.ts';
import { Random, journalIn, scratch } from './recall-fixtures.mjs';

const T0 = Date.parse('2026-12-07T12:00:00.000Z');
const MINUTE = 60_000, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
const ESCAPE = '\x1b', ENTER = '\r', TAB = '\t', SHIFT_TAB = '\x1b[Z', UP = '\x1b[A', DOWN = '\x1b[B', RIGHT = '\x1b[C', LEFT = '\x1b[D';
const PAGE_UP = '\x1b[5~', PAGE_DOWN = '\x1b[6~', HOME = '\x1b[H', END = '\x1b[F';
const KEYS = { matches: (data, action) => data === ESCAPE && action === 'tui.select.cancel' };
/** The session of the pane, another session of the project, and one that has recorded nothing. */
const A = '01a25087-be75-763e-a8b2-4c567fcc7ed0', B = '0193a2f4-5d0c-7c1e-9a44-2f1b6c0d9e11', C = '019f77c2-0b3e-7d55-8e21-7a90c4d1e3b2';
const OF_B = 'session 0193a2f4…';
const SGR = /\x1b\[[0-9;]*m/g;
const RULE = /^─+$/;
const READY = Object.freeze({
  kind: 'ready', enabled: true, enabledSource: 'session', model: { provider: 'fixture', id: 'scripted', thinking: 'off' },
  project: '/fixture/project', journal: '/fixture/journal.md', projectDigest: 'd'.repeat(64),
  capturing: true, coverageNotices: 0, activity: 'idle', pendingEvents: 0, lastCommit: null, failures: 0, nextAttemptInMs: null,
  chronicle: { kind: 'ready', enabled: false, source: 'default', endpoint: '', uploading: false, queue: { pending: 0, stopped: 0, acknowledged: 0, otherDestinations: 0 }, error: null },
  attempts: { total: 0, running: 0, validated: 0, failed: 0, cancelled: 0, interrupted: 0, recovered: 0 }, error: null, projectionError: null,
});
const OFF = Object.freeze({ ...READY, enabled: false, enabledSource: 'global', capturing: false });
const content = status => ({ status, text: 'Historian ON (session)\nProject: /fixture/project', home: '/home/u', nowMs: T0 });

/**
 * A journal whose revisions are recorded at the times that the test sets; the clock is the test's from then on.
 * `apis` are what the test's clock replaces: the dates, and for a test of the pane's timer the intervals too.
 */
function journalAt(t, apis = ['Date']) {
  t.mock.timers.enable({ apis, now: T0 });
  const at = time => t.mock.timers.setTime(time);
  const journal = journalIn(t, scratch(t, 'pane'), '/fixture/project');
  const claim = (section, basis, text) => ({ section, basis, text });
  /** One revision, at `time`: of a new episode for a `previous` of null. */
  const write = (time, session, previous, title, kind, status, claims) => {
    at(time);
    return journal.publish(session, [{ episodeId: previous === null ? null : previous.episodeId, expectedRevision: previous === null ? 0 : previous.revision, title, kind, status, claims }])[0];
  };
  return { journal, at, claim, write };
}
/**
 * Three invented episodes in five revisions by two sessions. By the latest revision, the newest first: the export
 * (session A, two revisions, retitled), the chunk size (session A), the rollout (session B, two revisions).
 */
function lark(t, apis = ['Date']) {
  const made = journalAt(t, apis);
  const { write, claim } = made;
  const ROLLOUT = 'Rollout of the KESTREL gateway waits for a registry token';
  const rolloutBegun = write(T0 - 3 * HOUR, B, null, ROLLOUT, 'deployment', 'ongoing', [claim('procedure', 'reported', 'Started the rollout of gateway build 418.')]);
  const exportBegun = write(T0 - 72 * MINUTE, A, null, 'Nightly export of the Lark index fails', 'investigation', 'ongoing', [claim('objective', 'reported', 'Find out why the nightly export has timed out.')]);
  const rollout = write(T0 - 65 * MINUTE, B, rolloutBegun, ROLLOUT, 'deployment', 'blocked',
    [claim('observation', 'observed', 'kestrel rollout status reports "waiting: registry token expired".'), claim('decision', 'decision', 'The rollout stays paused until the owner renews the token.')]);
  const chunk = write(T0 - 14 * MINUTE, A, null, 'Chunk size 16 passes the F-22 fixture', 'experiment', 'succeeded', [claim('outcome', 'observed', './check --fixture F-22 returned 57 rows, the expected count.')]);
  const exported = write(T0 - 2 * MINUTE, A, exportBegun, 'Export of the Lark index times out', 'investigation', 'ongoing',
    [claim('observation', 'observed', './lark-export --chunk 62 ended with "deadline exceeded" after 600 s.'), claim('learning', 'hypothesis', 'The chunk size may be the cause; not verified.')]);
  made.at(T0);
  return { ...made, rollout, chunk, exported };
}
/** A journal of `count` generated episodes of one revision each, a minute apart, the last one the newest. */
function generated(t, count) {
  const made = journalAt(t);
  const kinds = ['experiment', 'investigation', 'deployment', 'blocker', 'discovery'], statuses = ['ongoing', 'succeeded', 'failed', 'inconclusive', 'blocked', 'interrupted'];
  const episodes = Array.from({ length: count }, (_unused, index) => made.write(T0 - (count - index) * MINUTE, index % 3 === 0 ? A : B, null, `Generated episode ${index + 1}`,
    kinds[index % kinds.length], statuses[index % statuses.length], [made.claim('observation', 'observed', `The claim of generated episode ${index + 1}.`)]));
  made.at(T0);
  return { ...made, episodes };
}
/** Counts the reads of a journal by their names. */
function counting(store) {
  const calls = {};
  const journal = new Proxy(store, { get(target, name) {
    const member = target[name];
    if (typeof member !== 'function') return member;
    return (...args) => { calls[name] = (calls[name] ?? 0) + 1; return member.apply(target, args); };
  } });
  return { journal, calls };
}

const opened = [];
afterEach(() => { for (const pane of opened.splice(0)) pane.dispose(); });
function paneOn(journal, options = {}) {
  const seen = { renders: 0, closed: 0 };
  const pane = new HistorianPane({ tab: 'journal', status: content(READY), journal: () => journal, session: A, now: () => Date.now(), theme: PLAIN_THEME, keys: KEYS,
    rows: () => 40, refreshEveryMs: REFRESH_MS, requestRender() { seen.renders++; }, close() { seen.closed++; }, ...options });
  opened.push(pane);
  /** The pane as its lines without styles and without blanks at their ends. */
  const frame = width => pane.render(width).map(line => line.replace(SGR, '').trimEnd());
  const press = (...keys) => { for (const key of keys) pane.handleInput(key); };
  return { pane, seen, frame, press };
}
/** What the footer says over its rule: where the selection is, where no episode stands under the list, and the columns that are hidden. */
const NOTE = /^ {2}(?:episode [\d,]+ of [\d,]+(?: of this session)?(?: · hidden at this width: [A-Z, ]+)?|hidden at this width: [A-Z, ]+)$/;
/** The rows of a frame of the Journal tab by what they are: the title, the column header, the list, what is under it, and the footer's note and hints. */
function parts(lines) {
  const rules = lines.flatMap((line, index) => RULE.test(line) ? [index] : []);
  const footerRule = rules.at(-1);
  const noted = NOTE.test(lines[footerRule - 1]);
  const bodyEnd = noted ? footerRule - 1 : footerRule;
  const listEnd = rules.length > 1 ? rules[0] : bodyEnd;
  return { title: lines[0], columns: lines[1], list: lines.slice(2, listEnd), under: rules.length > 1 ? lines.slice(rules[0] + 1, bodyEnd) : [],
    note: noted ? lines[footerRule - 1] : null, hints: lines.slice(footerRule + 1).join(' ') };
}
const selectedRow = lines => parts(lines).list.findIndex(line => line.startsWith('▌'));
/** The titles of the rows of the list, as the list shows them. */
const titlesOf = lines => parts(lines).list.map(line => line.slice(2).split(/ {2,}/)[0]);
const click = (x, y, more = {}) => ({ type: 'click', button: 'left', x, y, screenX: x, screenY: y, width: 100, height: 40, shift: false, alt: false, ctrl: false, ...more });
const wheel = delta => ({ ...click(5, 5), type: 'wheel', wheelDelta: delta });
/** The press that Pi makes a click of when a component takes it. */
const pressAt = (x, y) => ({ ...click(x, y), type: 'press' });

test('the Journal tab lists the episodes by their latest revision, the newest first, and shows the selected one under the list', t => {
  const { journal } = lark(t);
  const { frame } = paneOn(journal.store);
  const lines = frame(100);
  assert.deepEqual(lines.slice(0, 17), [
    `── Historian   Status   Journal  ${'─'.repeat(51)} on · session ──`,
    '  EPISODE                                                   STATUS     KIND           REV  WHEN',
    '▌ Export of the Lark index times out                        ongoing    investigation    2  2m ago',
    '  Chunk size 16 passes the F-22 fixture                     succeeded  experiment       1  14m ago',
    '  Rollout of the KESTREL gateway waits for a registry tok…  blocked    deployment       2  1h 5m ago',
    '─'.repeat(100),
    '  Export of the Lark index times out',
    '  episode 1 of 3 · investigation · 2 revisions',
    '',
    '  Revision 2 · ongoing · 2m ago · this session',
    '',
    '  observation (observed)',
    '  ./lark-export --chunk 62 ended with "deadline exceeded" after 600 s.',
    '',
    '  learning (hypothesis)',
    '  The chunk size may be the cause; not verified.',
    '',
  ]);
  assert.equal(lines[17], '  1 earlier revision (⏎ read)');
  // The rows under the list are as many whatever the episode needs: 40 rows of terminal leave 31, of which the list has 3 and the rule 1.
  assert.deepEqual(lines.slice(18, -2), Array.from({ length: 31 - 3 - 1 - 12 }, () => ''));
  assert.deepEqual(lines.slice(-2), ['─'.repeat(100), '↑↓ select  ⏎ read  s this session  tab status  esc close']);
  assert.ok(lines.every(line => visibleWidth(line) <= 100));
});

test('an episode of another session, and one longer than the rows under the list, say so; the last row counts what is not shown', t => {
  const { journal, write, claim, rollout, at } = lark(t);
  const { frame, press } = paneOn(journal.store);
  press(DOWN, DOWN);
  const third = parts(frame(100));
  assert.deepEqual(third.under.slice(0, 4), ['  Rollout of the KESTREL gateway waits for a registry token', '  episode 3 of 3 · deployment · 2 revisions', '', `  Revision 2 · blocked · 1h 5m ago · ${OF_B}`]);
  assert.equal(third.under.find(line => line.includes('earlier')), '  1 earlier revision (⏎ read)');

  // Twelve claims of three lines each at 60 columns: more than a terminal of 40 rows leaves under the list.
  const long = write(T0 - MINUTE, B, rollout, rollout.title, 'deployment', 'blocked',
    Array.from({ length: 12 }, (_unused, index) => claim('observation', 'observed', `Observation ${index + 1} of the long revision, written out at such a length that it takes two lines of sixty columns.`)));
  at(T0);
  press(HOME);
  const under = parts(frame(60)).under;
  // The rollout is the newest episode now. Of the 35 rows of the pane the title, the column header, the footer's note of
  // the hidden columns, its rule and its hints leave 30, of which the list has 3 and the rule under it 1.
  assert.equal(under.length, 26);
  assert.equal(under[0], '  Rollout of the KESTREL gateway waits for a registry token');
  assert.equal(under[3], `  Revision 3 · blocked · 1m ago · ${OF_B}`);
  const whole = [under[0], under[1], '', under[3], ...long.claims.flatMap(() => ['', 'label', 'first line', 'second line'])];
  const hidden = /^ {2}… (\d+) more lines · 2 earlier revisions \(⏎ read\)$/.exec(under.at(-1));
  assert.notEqual(hidden, null, under.at(-1));
  assert.equal(Number(hidden[1]), whole.length - (under.length - 1), 'the lines that are not shown are counted');
  assert.deepEqual(under.slice(-4, -1), ['  Observation 5 of the long revision, written out at such a', '  length that it takes two lines of sixty columns.', ''], 'the text is cut at a row, wherever that falls');
});

test('a column is shown whole or dropped and named, the title gives way last, and no row is wider than the pane', t => {
  const { journal } = lark(t);
  const { frame } = paneOn(journal.store);
  const columnsAt = width => parts(frame(width)).columns.trim().split(/ {2,}/);
  assert.deepEqual(columnsAt(120), ['EPISODE', 'STATUS', 'KIND', 'REV', 'WHEN']);
  assert.deepEqual(columnsAt(100), ['EPISODE', 'STATUS', 'KIND', 'REV', 'WHEN']);
  // The fixed columns take 44 columns with the gutter: below a title of 44, KIND goes.
  assert.deepEqual(columnsAt(87), ['EPISODE', 'STATUS', 'REV', 'WHEN']);
  assert.deepEqual(columnsAt(88), ['EPISODE', 'STATUS', 'KIND', 'REV', 'WHEN']);
  assert.deepEqual(columnsAt(60), ['EPISODE', 'STATUS', 'WHEN']);
  assert.deepEqual(columnsAt(40), ['EPISODE', 'STATUS']);
  const named = width => parts(frame(width)).note;
  assert.equal(named(100), null);
  assert.equal(named(87), '  hidden at this width: KIND');
  assert.equal(named(60), '  hidden at this width: KIND, REV');
  assert.equal(named(40), '  hidden at this width: KIND, REV, WHEN');
  // The status is never dropped, and a title longer than its column is cut with a mark.
  assert.equal(parts(frame(40)).list[2], '  Rollout of the KESTREL gat…  blocked');
  for (let width = 12; width <= 170; width++) for (const rows of [10, 24, 40, 60]) {
    const sized = paneOn(journal.store, { rows: () => rows });
    for (const key of [null, ENTER, 'e']) {
      if (key !== null) sized.press(key);
      assert.ok(sized.pane.render(width).every(line => visibleWidth(line) <= width), `${width} columns, ${rows} rows, after ${JSON.stringify(key)}`);
    }
  }
});

test('the statuses have the colours of their states', t => {
  const { journal } = generated(t, 6);
  // Codes without a width, one a colour, so that the widths of the cells stay what they are.
  const CODES = { text: 1, muted: 2, dim: 3, accent: 4, border: 5, success: 6, warning: 7, error: 8 };
  const NAMES = Object.fromEntries(Object.entries(CODES).map(([name, code]) => [code, name]));
  const coloured = { fg: (color, text) => `\x1b[38;5;${CODES[color]}m${text}\x1b[39m`, bg: (_color, text) => text, bold: text => text };
  const { pane } = paneOn(journal.store, { theme: coloured });
  const rows = pane.render(140).slice(2, 8);
  const colours = Object.fromEntries(rows.map(line => { const cell = /\x1b\[38;5;(\d)m(ongoing|succeeded|failed|inconclusive|blocked|interrupted)\x1b\[39m/.exec(line); return [cell[2], NAMES[cell[1]]]; }));
  assert.deepEqual(colours, { ongoing: 'accent', succeeded: 'success', failed: 'error', blocked: 'warning', inconclusive: 'muted', interrupted: 'muted' });
  // The other cells of a row are secondary text, and the title is the text itself.
  assert.match(rows[1], /^ {2}\x1b\[38;5;1mGenerated episode 5\x1b\[39m +\x1b\[38;5;\dm\w+\x1b\[39m +\x1b\[38;5;2m\w+\x1b\[39m +\x1b\[38;5;2m1\x1b\[39m +\x1b\[38;5;2m\d+m ago\x1b\[39m$/);
});

test('the selection moves by rows and pages, the list is a window that follows it, and no episode is skipped', t => {
  const { journal, episodes } = generated(t, 40);
  const { frame, press } = paneOn(journal.store);
  const newestFirst = [...episodes].reverse().map(episode => episode.title);
  /** The titles of the rows of the list, and which of the journal's episodes is selected. */
  const window = () => { const { list, under } = parts(frame(100)); return { titles: list.map(line => /^[▌ ] (Generated episode \d+)/.exec(line)[1]), selected: under[0].trim(), place: under[1] }; };
  const consecutive = titles => { const first = newestFirst.indexOf(titles[0]); assert.deepEqual(titles, newestFirst.slice(first, first + titles.length), 'the rows are consecutive episodes'); return first; };
  const opened = window();
  // 40 rows of terminal leave 31 between header and footer: two fifths of them are the list.
  assert.equal(opened.titles.length, 12);
  assert.equal(consecutive(opened.titles), 0);
  assert.deepEqual([opened.selected, opened.place], ['Generated episode 40', '  episode 1 of 40 · discovery · 1 revision']);
  press(UP);
  assert.equal(window().selected, 'Generated episode 40', 'nothing is before the first');
  for (let step = 1; step <= 11; step++) press(DOWN);
  assert.deepEqual([consecutive(window().titles), window().selected], [0, 'Generated episode 29'], 'the last row of the window is reached without moving it');
  press(DOWN);
  assert.deepEqual([consecutive(window().titles), window().selected, selectedRow(frame(100))], [1, 'Generated episode 28', 11], 'one row further the window follows by one');
  press(PAGE_DOWN);
  assert.deepEqual([window().selected, window().place], ['Generated episode 17', '  episode 24 of 40 · investigation · 1 revision'], 'a page is the rows of the list less one');
  press(END);
  assert.deepEqual([consecutive(window().titles), window().selected, selectedRow(frame(100))], [28, 'Generated episode 1', 11]);
  press(DOWN, PAGE_DOWN);
  assert.equal(window().selected, 'Generated episode 1', 'nothing is after the last');
  press(PAGE_UP);
  assert.deepEqual([consecutive(window().titles), window().selected, selectedRow(frame(100))], [28, 'Generated episode 12', 0]);
  press(HOME);
  assert.deepEqual([consecutive(window().titles), window().selected], [0, 'Generated episode 40']);
  press('j', 'j', 'k');
  assert.equal(window().selected, 'Generated episode 39', 'j and k move as the arrows do');
  // Whatever the keys, the selected episode is a row of the window, and the window is a run of consecutive episodes.
  const random = new Random(7);
  for (let step = 0; step < 300; step++) {
    press(random.pick([UP, DOWN, DOWN, PAGE_UP, PAGE_DOWN, HOME, END]));
    const { titles, selected } = window();
    consecutive(titles);
    assert.equal(titles[selectedRow(frame(100))], selected);
  }
});

test('s narrows the list to the episodes that this session wrote a revision of, and back', t => {
  const { journal, write, claim, exported } = lark(t);
  const { frame, press } = paneOn(journal.store);
  const titles = () => titlesOf(frame(100));
  assert.equal(titles().length, 3);
  press(DOWN, 's');
  const mine = parts(frame(100));
  assert.deepEqual(titles(), ['Export of the Lark index times out', 'Chunk size 16 passes the F-22 fixture']);
  assert.equal(selectedRow(frame(100)), 0, 'another list begins at its first episode');
  assert.equal(mine.under[1], '  episode 1 of 2 of this session · investigation · 2 revisions');
  assert.equal(mine.hints, '↑↓ select  ⏎ read  s all sessions  tab status  esc close');
  // An episode of this session that another session revised later is still one of this session's.
  write(T0 + MINUTE, B, exported, exported.title, 'investigation', 'succeeded', [claim('outcome', 'reported', 'The export passes with chunk size 16.')]);
  assert.deepEqual(titles(), ['Export of the Lark index times out', 'Chunk size 16 passes the F-22 fixture']);
  assert.equal(parts(frame(100)).under[3], `  Revision 3 · succeeded · just now · ${OF_B}`);
  press('s');
  assert.equal(titles().length, 3);
  assert.equal(parts(frame(100)).hints, '↑↓ select  ⏎ read  s this session  tab status  esc close');

  // A session that has recorded nothing says so, and keeps the key that widens the list again.
  const other = paneOn(journal.store, { session: C });
  other.press('s');
  assert.deepEqual(other.frame(100).slice(1), ['  This session has recorded no episode yet. s shows the episodes of all sessions.', '─'.repeat(100), 's all sessions  tab status  esc close']);
  other.press('s');
  assert.equal(parts(other.frame(100)).list.length, 3);
});

test('⏎ reads one episode: every revision, the newest first, and e shows where each claim\'s evidence came from', t => {
  const { journal } = lark(t);
  const { frame, press, seen } = paneOn(journal.store);
  press(ENTER);
  assert.deepEqual(frame(100), [
    `── Historian · Journal · episode ${'─'.repeat(56)} ongoing ──`,
    '  Export of the Lark index times out',
    '  investigation · 2 revisions, the newest first · begun 1h 12m ago',
    '',
    '  Revision 2 · ongoing · 2m ago · this session',
    '',
    '  observation (observed)',
    '  ./lark-export --chunk 62 ended with "deadline exceeded" after 600 s.',
    '',
    '  learning (hypothesis)',
    '  The chunk size may be the cause; not verified.',
    '',
    '  Revision 1 · ongoing · 1h 12m ago · this session',
    '  titled then: Nightly export of the Lark index fails',
    '',
    '  objective (reported)',
    '  Find out why the nightly export has timed out.',
    '─'.repeat(100),
    '↑↓ scroll  PgUp/PgDn page  ←→ previous/next episode  e evidence  esc back',
  ]);
  press('e');
  const evidence = frame(100);
  // The time of the recording in full, and under each claim the time, the actor and the session of what it cites.
  assert.equal(evidence[4], '  Revision 2 · ongoing · 2m ago · 2026-12-07 11:58:00Z · this session');
  assert.deepEqual(evidence.slice(6, 9), ['  observation (observed)', '  ./lark-export --chunk 62 ended with "deadline exceeded" after 600 s.', '  ← 2026-12-05 10:00:05Z · root · this session']);
  assert.equal(evidence.filter(line => line.startsWith('  ← ')).length, 3, 'one line for each cited event');
  assert.equal(evidence.at(-1), '↑↓ scroll  PgUp/PgDn page  ←→ previous/next episode  e hide evidence  esc back');
  // The neighbouring episodes are read in the order of the list, with the evidence as it was switched.
  press(RIGHT);
  assert.deepEqual(frame(100).slice(0, 5), [`── Historian · Journal · episode ${'─'.repeat(54)} succeeded ──`, '  Chunk size 16 passes the F-22 fixture', '  experiment · 1 revision · begun 14m ago', '',
    '  Revision 1 · succeeded · 14m ago · 2026-12-07 11:46:00Z · this session']);
  press(RIGHT);
  assert.deepEqual(frame(100).slice(1, 5), ['  Rollout of the KESTREL gateway waits for a registry token', '  deployment · 2 revisions, the newest first · begun 3h ago', '',
    `  Revision 2 · blocked · 1h 5m ago · 2026-12-07 10:55:00Z · ${OF_B}`]);
  assert.ok(frame(100).includes(`  ← 2026-12-05 10:00:03Z · root · ${OF_B}`));
  press(RIGHT);
  assert.equal(frame(100)[1], '  Rollout of the KESTREL gateway waits for a registry token', 'nothing is after the last');
  press(LEFT, 'e');
  assert.equal(frame(100)[1], '  Chunk size 16 passes the F-22 fixture');
  assert.equal(frame(100).some(line => line.startsWith('  ← ')), false);
  // esc goes back to the list, on the episode that was read last; only there does esc close.
  press(ESCAPE);
  assert.equal(seen.closed, 0);
  assert.equal(selectedRow(frame(100)), 1);
  press(ESCAPE);
  assert.equal(seen.closed, 1);
});

test('an episode longer than the pane is read in rows, and the footer says which lines are shown', t => {
  const { journal, write, claim, at } = journalAt(t);
  let episode = null;
  for (let revision = 1; revision <= 30; revision++) episode = write(T0 - (31 - revision) * MINUTE, A, episode, 'A long experiment', 'experiment', 'ongoing', [claim('observation', 'observed', `Step ${revision} was observed.`)]);
  at(T0);
  const { frame, press } = paneOn(journal.store);
  press(ENTER);
  // A revision is a heading, a blank, a label and a line, and a blank separates two: 30 of them are 149 lines.
  const body = () => { const lines = frame(100); return { rows: lines.slice(4, -3), position: lines.at(-3) }; };
  const top = body();
  // Of the 35 rows of the pane the header has 4 and the rule and the hints 2: the line of the position takes one of the other 29.
  assert.equal(top.rows.length, 28);
  assert.deepEqual([top.rows[0], top.position], ['  Revision 30 · ongoing · 1m ago · this session', '  lines 1–28 of 149']);
  press(DOWN);
  assert.deepEqual([body().rows[0], body().position], ['', '  lines 2–29 of 149']);
  press(PAGE_DOWN);
  assert.equal(body().position, '  lines 29–56 of 149', 'a page keeps one row of the page before');
  press(END);
  assert.deepEqual([body().rows.at(-1), body().position], ['  Step 1 was observed.', '  lines 122–149 of 149']);
  press(DOWN, PAGE_DOWN);
  assert.equal(body().position, '  lines 122–149 of 149', 'nothing is after the end');
  press(PAGE_UP, UP, 'k');
  assert.equal(body().position, '  lines 93–120 of 149');
  press(HOME, UP);
  assert.equal(body().position, '  lines 1–28 of 149');
  // Every line is reached: the windows from the top to the end, a row at a time, join to the whole.
  const reached = [...body().rows];
  for (let step = 0; step < 149 - 28; step++) { press(DOWN); reached.push(body().rows.at(-1)); }
  assert.equal(reached.length, 149);
  assert.deepEqual(reached.filter(line => /Step \d+ was observed/.test(line)).map(line => Number(/Step (\d+)/.exec(line)[1])), Array.from({ length: 30 }, (_unused, index) => 30 - index));
});

test('the list is read again when the journal gained a revision, and not otherwise; the selection stays on its episode', t => {
  const { journal, write, claim, chunk, rollout, at } = lark(t);
  const watched = counting(journal.store);
  const { frame, press } = paneOn(watched.journal);
  frame(100);
  press(DOWN);
  for (let drawing = 0; drawing < 5; drawing++) frame(100);
  assert.equal(watched.calls.episodeHeads, 1, 'six drawings of an unchanged journal and a key read the episodes once');
  assert.equal(watched.calls.revisions, 2, 'and each of the two episodes that were selected once');
  assert.equal(watched.calls.latest, undefined, 'the whole latest revisions are never read');
  assert.equal(parts(frame(100)).under[0], '  Chunk size 16 passes the F-22 fixture');
  // Another session records a new episode and revises an older one: both are in the list at the next drawing.
  write(T0 + MINUTE, B, null, 'Gateway restart cleared the queue', 'deployment', 'succeeded', [claim('outcome', 'observed', 'The queue held 0 pending jobs after the restart.')]);
  write(T0 + 2 * MINUTE, B, rollout, rollout.title, 'deployment', 'succeeded', [claim('outcome', 'observed', 'All three replicas run build 418.')]);
  at(T0 + 3 * MINUTE);
  const after = parts(frame(100));
  assert.deepEqual(titlesOf(frame(100)), ['Rollout of the KESTREL gateway waits for a registry token', 'Gateway restart cleared the queue', 'Export of the Lark index times out', 'Chunk size 16 passes the F-22 fixture']);
  assert.deepEqual([selectedRow(frame(100)), after.under[0], after.under[1]], [3, '  Chunk size 16 passes the F-22 fixture', '  episode 4 of 4 · experiment · 1 revision'], 'the selection is on its episode, in its new place');
  assert.equal(watched.calls.episodeHeads, 2);
  // The selected episode gains a revision: what is under the list is its latest one.
  write(T0 + 4 * MINUTE, A, chunk, chunk.title, 'experiment', 'failed', [claim('outcome', 'observed', 'A second run returned 55 rows.')]);
  at(T0 + 5 * MINUTE);
  const revised = parts(frame(100));
  assert.deepEqual([selectedRow(frame(100)), revised.under[1], revised.under[3]], [0, '  episode 1 of 4 · experiment · 2 revisions', '  Revision 2 · failed · 1m ago · this session']);
  // An episode that is being read stays as it was opened, whatever the journal gains: at the same time it is drawn the same.
  press(ENTER);
  const reading = frame(100);
  write(T0 + 6 * MINUTE, B, journal.store.revisions(chunk.episodeId)[0], chunk.title, 'experiment', 'succeeded', [claim('outcome', 'observed', 'A third run returned 57 rows.')]);
  at(T0 + 5 * MINUTE);
  assert.deepEqual(frame(100), reading);
  at(T0 + 6 * MINUTE);
  press(ESCAPE);
  assert.equal(parts(frame(100)).under[3], `  Revision 3 · succeeded · just now · ${OF_B}`);
});

test('the ages follow the clock, and the column of them is as wide as the widest', t => {
  const { journal, at } = lark(t);
  const { frame } = paneOn(journal.store);
  const ages = () => parts(frame(100)).list.map(line => line.split(/ {2,}/).at(-1));
  assert.deepEqual(ages(), ['2m ago', '14m ago', '1h 5m ago']);
  const column = () => parts(frame(100)).columns.indexOf('WHEN');
  const before = column();
  at(T0 + 30 * DAY);
  assert.deepEqual(ages(), ['30d ago', '30d ago', '30d 1h ago']);
  assert.equal(column(), before - 1, 'a wider age moves the column, and no age is cut');
});

test('a project without a journal, a journal without an episode and a journal that cannot be read each say so, and the Status tab stays', t => {
  const { journal } = journalAt(t);
  const said = (source, status) => { const { frame } = paneOn(null, { journal: source, status: content(status) }); return frame(100); };
  const footer = ['─'.repeat(100), 'tab status  esc close'];
  const title = right => `── Historian   Status   Journal  ${'─'.repeat(63 - right.length)} ${right} ──`;
  assert.deepEqual(said(() => null, OFF), [title('off · global'), '  No journal for this project yet. /historian on starts recording.', ...footer]);
  assert.deepEqual(said(() => null, READY), [title('on · session'), '  No journal yet. The Historian writes the first episode when this session has something to record.', ...footer]);
  assert.deepEqual(said(() => journal.store, OFF), [title('off · global'), '  No episode yet. /historian on starts recording.', ...footer]);
  assert.deepEqual(said(() => journal.store, READY), [title('on · session'), '  No episode yet. The Historian writes the first one when this session has something to record.', ...footer]);
  const unreadable = paneOn(null, { journal: () => { throw new Error("the project journal is not open in this session; the Historian's status reports why"); } });
  assert.deepEqual(unreadable.frame(100).slice(1), ["  The journal could not be read: the project journal is not open in this session; the Historian's", '  status reports why', ...footer]);
  // No key of the list does anything there, and the other tab is as it is in every pane.
  unreadable.press(DOWN, ENTER, 's', 'e', END);
  assert.equal(unreadable.frame(100)[1].startsWith('  The journal could not be read:'), true);
  unreadable.press(TAB);
  assert.deepEqual(unreadable.frame(100).slice(1, 3), ['  State      on (session setting) · capturing this session', '  Model      fixture/scripted · off']);
  assert.equal(unreadable.frame(100).at(-1), '↑↓ scroll  d details  tab journal  esc close');
});

test('a revision that cannot be read is said where the episode would stand, and the other episodes are read', t => {
  const { journal, chunk } = lark(t);
  // The first revision of an episode in a state that this build does not know: the list reads the latest alone.
  const database = new DatabaseSync(join(journal.directory, 'journal.sqlite'));
  try {
    const row = database.prepare('SELECT body FROM revisions WHERE episode=? AND revision=1').get(journal.store.episodeHeads(null)[0].episodeId);
    database.prepare('UPDATE revisions SET body=? WHERE episode=? AND revision=1').run(JSON.stringify({ ...JSON.parse(String(row.body)), status: 'paused' }), journal.store.episodeHeads(null)[0].episodeId);
  } finally { database.close(); }
  const { frame, press } = paneOn(journal.store);
  const list = parts(frame(100));
  assert.equal(list.list.length, 3);
  assert.deepEqual(list.under.slice(0, 4), ['  Export of the Lark index times out', '  episode 1 of 3 · investigation · 2 revisions', '', '  The episode could not be read: Invalid retained revision']);
  press(ENTER);
  assert.deepEqual(frame(100), [`── Historian · Journal · episode ${'─'.repeat(67)}`, '  The episode could not be read: Invalid retained revision', '─'.repeat(100), '←→ previous/next episode  esc back']);
  press(RIGHT);
  assert.equal(frame(100)[1], `  ${chunk.title}`);
  press(ESCAPE, UP);
  assert.equal(selectedRow(frame(100)), 0);
  // A journal whose list cannot be read says that, with the store's reason.
  const broken = new DatabaseSync(join(journal.directory, 'journal.sqlite'));
  try { broken.prepare("UPDATE revisions SET body=json_set(body, '$.kind', 'rumour') WHERE episode=? AND revision=2").run(journal.store.episodeHeads(null)[0].episodeId); } finally { broken.close(); }
  journal.begin(B, 'One more episode', ['A claim']);
  assert.equal(frame(100)[1], '  The journal could not be read: Invalid retained revision');
});

test('evidence that the journal cannot name is said to be unavailable, and the claim is read', t => {
  const { journal } = lark(t);
  const database = new DatabaseSync(join(journal.directory, 'journal.sqlite'));
  try { database.prepare("UPDATE evidence SET body=json_set(body, '$.at', 'no instant')").run(); } finally { database.close(); }
  const { frame, press } = paneOn(journal.store);
  press(ENTER, 'e');
  assert.deepEqual(frame(100).slice(6, 9), ['  observation (observed)', '  ./lark-export --chunk 62 ended with "deadline exceeded" after 600 s.', '  ← evidence unavailable']);
});

test('what a model wrote is drawn as text: no title or claim moves the cursor, restyles the pane or reorders it', t => {
  const { journal, write, claim, at } = journalAt(t);
  const HOSTILE_TITLE = 'A title \x1b[2J\x1b[31mwith an escape\u202e and a\ttab\nand a second line \x07';
  const HOSTILE_CLAIM = 'First line \x1b]0;a window title\x07\nsecond\tline \u2066isolated\u2069 \x9b31m \u2028 after a separator \x00';
  const episode = write(T0 - MINUTE, A, null, 'A harmless title', 'experiment', 'ongoing', [claim('observation', 'observed', 'A harmless claim')]);
  const database = new DatabaseSync(join(journal.directory, 'journal.sqlite'));
  try {
    database.prepare('UPDATE revisions SET body=? WHERE episode=?').run(JSON.stringify({ ...episode, title: HOSTILE_TITLE, owner: 'session-\x1b[41mz', claims: [{ ...episode.claims[0], text: HOSTILE_CLAIM }] }), episode.episodeId);
    database.prepare("UPDATE evidence SET body=json_set(body, '$.actor', ?)").run('/root/\x1b[5magent\u202e');
  } finally { database.close(); }
  at(T0);
  const { pane, press } = paneOn(journal.store);
  // The plain theme adds no style; the list's cut of a long cell adds only a reset of the styles.
  const drawn = () => pane.render(100).map(line => line.replaceAll('\x1b[0m', ''));
  const frames = [drawn()];
  press(ENTER, 'e');
  frames.push(drawn());
  for (const lines of frames) assert.equal(lines.some(line => /[\u0000-\u001f\u007f-\u009f\u061c\u200e\u200f\u2028\u2029\u202a-\u202e\u2066-\u2069]/.test(line)), false, 'no such character reaches the terminal');
  const reading = frames[1].map(line => line.trimEnd());
  assert.equal(reading[1], '  A title \\u{1b}[2J\\u{1b}[31mwith an escape\\u{202e} and a tab and a second line \\u{7}');
  assert.equal(reading[4], '  Revision 1 · ongoing · 1m ago · 2026-12-07 11:59:00Z · session session-…');
  assert.deepEqual(reading.slice(6, 10), ['  observation (observed)', '  First line \\u{1b}]0;a window title\\u{7}', '  second    line \\u{2066}isolated\\u{2069} \\u{9b}31m \\u{2028} after a separator \\u{0}',
    '  ← 2026-12-05 10:00:01Z · /root/\\u{1b}[5magent\\u{202e} · this session']);
  assert.equal(frames[0][2].trimEnd(), '▌ A title \\u{1b}[2J\\u{1b}[31mwith an escape\\u{202e} and a tab and…  ongoing  experiment    1  1m ago');
});

test('tab and shift+tab switch between the tabs, and the pane opens on the one it is asked for', t => {
  const { journal } = lark(t);
  const journalFirst = paneOn(journal.store);
  assert.equal(journalFirst.frame(100)[1].trim().startsWith('EPISODE'), true);
  const { frame, press, seen } = paneOn(journal.store, { tab: 'status' });
  const status = frame(100);
  assert.deepEqual([status[1], status.at(-1)], ['  State      on (session setting) · capturing this session', '↑↓ scroll  d details  tab journal  esc close']);
  press(TAB);
  assert.equal(parts(frame(100)).hints, '↑↓ select  ⏎ read  s this session  tab status  esc close');
  press(SHIFT_TAB);
  assert.deepEqual(frame(100), status);
  // Each tab keeps what it showed: the details of the status, the selection of the journal.
  press('d', TAB, DOWN, TAB);
  assert.deepEqual(frame(100).slice(1, 3), ['Historian ON (session)', '']);
  press(TAB);
  assert.equal(selectedRow(frame(100)), 1);
  // While an episode is read the tabs are not offered and tab does nothing; q closes from anywhere.
  press(ENTER);
  const reading = frame(100);
  press(TAB, SHIFT_TAB);
  assert.deepEqual(frame(100), reading);
  assert.ok(seen.renders > 0, 'a key asks for a drawing');
  press('q');
  assert.equal(frame(100)[1].trim().startsWith('EPISODE'), true, 'q leaves an episode as esc does');
  press('q');
  assert.equal(seen.closed, 1);
});

test('a click on a tab shows it, a click on a row selects its episode, a double click reads it, and the wheel moves or scrolls', t => {
  const { journal, episodes } = generated(t, 40);
  const { pane, frame, press } = paneOn(journal.store, { tab: 'status' });
  const title = frame(100)[0];
  assert.equal(pane.handleMouse(click(title.indexOf('Journal'), 0)).handled, true);
  assert.equal(frame(100)[1].trim().startsWith('EPISODE'), true);
  assert.equal(pane.handleMouse(click(title.indexOf('Status'), 0)).handled, true);
  assert.equal(frame(100)[1].startsWith('  State'), true);
  assert.equal(pane.handleMouse(click(title.indexOf('Historian'), 0)), undefined, 'the name is no tab');
  assert.equal(pane.handleMouse(click(5, 3)), undefined, 'the Status tab has no rows to select');
  press(TAB);
  const selected = () => parts(frame(100)).under[0].trim();
  // The rows of the list begin under the title and the column header.
  assert.equal(pane.handleMouse(click(5, 2 + 4)).handled, true);
  assert.equal(selected(), episodes.at(-5).title);
  assert.equal(pane.handleMouse(click(5, 1)), undefined, 'the column header is no episode');
  assert.equal(pane.handleMouse(click(5, 2 + 12)), undefined, 'the rule under the list is no episode');
  assert.equal(pane.handleMouse(click(5, 2 + 20)), undefined, 'what is under the list is no row of it');
  assert.equal(pane.handleMouse({ ...click(5, 2 + 6), button: 'right' }), undefined);
  assert.equal(selected(), episodes.at(-5).title);
  // In a window that has moved, a row is the episode that the frame drawn last shows there.
  press(END);
  frame(100);
  assert.equal(pane.handleMouse(click(5, 2)).handled, true);
  assert.equal(selected(), episodes[11].title);
  assert.equal(pane.handleMouse(wheel(1)).handled, true);
  assert.equal(selected(), episodes[10].title, 'the wheel moves the selection by a row');
  assert.equal(pane.handleMouse(wheel(-3)).handled, true);
  assert.equal(selected(), episodes[11].title, 'by one row a notch, whatever the notch counts');
  assert.equal(pane.handleMouse(click(5, 2 + 3, { clickCount: 2 })).handled, true);
  assert.deepEqual(frame(100).slice(0, 2).map(line => line.replace(/─+/g, '─')), ['─ Historian · Journal · episode ─ failed ─', `  ${episodes[8].title}`]);
  assert.equal(pane.handleMouse(click(5, 4)), undefined, 'an episode that is read has no rows to click');
  assert.equal(pane.handleMouse(pressAt(5, 4)), undefined, 'nor to press: its text can be selected');
  press(ESCAPE);
  assert.equal(selected(), episodes[8].title);
  // Pi makes a click, and counts a second one, only of a press that a component took: the pane takes the press where a
  // click acts, does nothing at it and asks for no frame, and leaves every other press to the selection of text.
  const before = frame(100);
  for (const [x, y] of [[5, 2], [5, 2 + 11], [title.indexOf('Status'), 0], [title.indexOf('Journal'), 0]]) {
    const taken = pane.handleMouse(pressAt(x, y));
    assert.deepEqual([taken.handled, taken.render, taken.target.component === pane], [true, false, true], `a press at ${x}, ${y}`);
  }
  assert.deepEqual(frame(100), before, 'a press alone selects nothing and shows no other tab');
  for (const [x, y, where] of [[title.indexOf('Historian'), 0, 'the name'], [5, 1, 'the column header'], [5, 2 + 12, 'the rule under the list'], [5, 2 + 20, 'the episode under the list'], [5, 34, 'the hints']]) {
    assert.equal(pane.handleMouse(pressAt(x, y)), undefined, where);
  }
  assert.equal(pane.handleMouse({ ...pressAt(5, 2), button: 'right' }), undefined);
});

test('a terminal too short for the list and an episode has the list alone, with the place of the selection in the footer', t => {
  const { journal } = generated(t, 40);
  // What is not between the column header and the footer: Pi's rows, the title, the column header, the rule and the hints.
  const OTHER_ROWS = PI_ROWS + 4;
  const short = paneOn(journal.store, { rows: () => OTHER_ROWS + MIN_SPLIT_ROWS - 1 });
  const lines = short.frame(100);
  // The row of the footer that says where the selection is is one that the list gives up.
  assert.equal(lines.length, 2 + (MIN_SPLIT_ROWS - 2) + 3);
  assert.equal(parts(lines).list.length, MIN_SPLIT_ROWS - 2);
  assert.deepEqual(lines.slice(-3), ['  episode 1 of 40', '─'.repeat(100), '↑↓ select  ⏎ read  s this session  tab status  esc close']);
  short.press(PAGE_DOWN);
  assert.equal(parts(short.frame(100)).note, '  episode 12 of 40');
  short.press('s');
  assert.equal(parts(short.frame(100)).note, '  episode 1 of 14 of this session');
  assert.equal(parts(short.frame(87)).note, '  episode 1 of 14 of this session · hidden at this width: KIND');
  // A note longer than the pane is wide takes a second row, which the list gives up too.
  const narrow = short.frame(60);
  assert.deepEqual(narrow.slice(-4), ['  episode 1 of 14 of this session · hidden at this width:', '  KIND, REV', '─'.repeat(60), '↑↓ select  ⏎ read  s all sessions  tab status  esc close']);
  assert.equal(narrow.length, 2 + (MIN_SPLIT_ROWS - 3) + 4);
  short.press(ENTER);
  assert.equal(short.frame(100)[1], '  Generated episode 40', 'an episode is read as in a taller terminal');
  const tall = paneOn(journal.store, { rows: () => OTHER_ROWS + MIN_SPLIT_ROWS });
  assert.deepEqual([parts(tall.frame(100)).list.length, parts(tall.frame(100)).under.length], [5, 8]);
});

test('in Pi\'s layout the pane asks for a frame when it is given another height, and that frame is drawn for it', t => {
  const { journal } = generated(t, 40);
  const { pane, press, seen } = paneOn(journal.store, { tab: 'status', rows: () => 60 });
  const drawn = height => renderLayoutFrame(pane, 100, height, () => {}).lines.map(line => line.replace(SGR, '').trimEnd());
  // The Status tab was given 16 rows. The Journal tab is first drawn for the body of that frame, which is too short for an episode under the list.
  drawn(16);
  const before = seen.renders;
  press(TAB);
  const first = drawn(40);
  assert.equal(parts(first).under.length, 0, 'the first frame after the allocation is drawn for the height before it');
  assert.ok(seen.renders > before + 1, 'the pane asks its terminal interface for another frame');
  const second = parts(drawn(40));
  // 40 rows less the title, the column header, the rule and the hints.
  assert.deepEqual([second.list.length, second.under.length], [14, 21]);
  assert.equal(drawn(40).length, 40);
});

// The pane's timer, with the clock of the test: the production interval, and the production path.
test('an open pane asks for a frame when the journal gained a revision or the ages moved on by a minute, and not otherwise', t => {
  const { journal } = lark(t, ['Date', 'setInterval']);
  const { frame, seen } = paneOn(journal.store);
  const asked = () => { const count = seen.renders; seen.renders = 0; return count; };
  assert.equal(REFRESH_MS, 1000);
  frame(100);
  t.mock.timers.tick(REFRESH_MS - 1);
  assert.equal(asked(), 0, 'the pane does not look before its interval has passed');
  t.mock.timers.tick(1);
  assert.equal(asked(), 0, 'and asks for nothing when the frame would be the one drawn');
  journal.begin(B, 'One more episode', ['A claim']);
  t.mock.timers.tick(REFRESH_MS - 1);
  assert.equal(asked(), 0);
  t.mock.timers.tick(1);
  assert.equal(asked(), 1, 'a revision of another session is seen at the next look');
  assert.equal(titlesOf(frame(100))[0], 'One more episode');
  t.mock.timers.tick(5 * REFRESH_MS);
  assert.equal(asked(), 0, 'the frame that was drawn since shows it');
  // Seven seconds have passed since the full minute that the test began at: 52 looks later the minute is still the same.
  t.mock.timers.tick(52 * REFRESH_MS);
  assert.equal(asked(), 0);
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(asked(), 1, 'the ages of the frame drawn last are a minute old');
  t.mock.timers.tick(2 * REFRESH_MS);
  assert.equal(asked(), 2, 'and are asked for at every look until a frame is drawn');
  // The new episode was recorded 61 seconds ago.
  assert.deepEqual(parts(frame(100)).list.map(line => line.split(/ {2,}/).at(-1)), ['1m ago', '3m ago', '15m ago', '1h 6m ago']);
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(asked(), 0);
});

test('the Status tab and an episode that is being read are as they were opened: only the ages of the episode ask for a frame', t => {
  const { journal } = lark(t, ['Date', 'setInterval']);
  const status = paneOn(journal.store, { tab: 'status' });
  status.frame(100);
  journal.begin(B, 'One more episode', ['A claim']);
  t.mock.timers.tick(90 * REFRESH_MS);
  assert.equal(status.seen.renders, 0, 'nothing of the Status tab follows the journal or the clock');

  const { frame, press, seen } = paneOn(journal.store);
  press(DOWN, ENTER);
  const reading = frame(100);
  seen.renders = 0;
  journal.begin(B, 'Yet another episode', ['A claim']);
  // A minute and a half have passed since the full minute: 29 looks later the minute is the same.
  t.mock.timers.tick(29 * REFRESH_MS);
  assert.equal(seen.renders, 0, 'a revision asks for no frame of an episode that is being read');
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(seen.renders, 1, 'the next minute does');
  assert.deepEqual(frame(100).map(line => line.replace(/\d+m ago/g, 'AGE')), reading.map(line => line.replace(/\d+m ago/g, 'AGE')), 'and the frame differs in its ages alone');
});

test('a frame that showed a fault is asked for again at every look, and a journal that the project gains is seen', t => {
  const { journal } = lark(t, ['Date', 'setInterval']);
  let source = () => { throw new Error('the journal is busy'); };
  const { frame, seen } = paneOn(null, { journal: () => source() });
  assert.equal(frame(100)[1], '  The journal could not be read: the journal is busy');
  t.mock.timers.tick(3 * REFRESH_MS);
  assert.equal(seen.renders, 3, 'what could not be read is read again, a look at a time');
  source = () => journal.store;
  assert.equal(parts(frame(100)).list.length, 3);
  seen.renders = 0;
  t.mock.timers.tick(3 * REFRESH_MS);
  assert.equal(seen.renders, 0);

  // A project without a journal: nothing is asked for until it has one.
  let present = null;
  const none = paneOn(null, { journal: () => present });
  assert.equal(none.frame(100)[1].startsWith('  No journal yet.'), true);
  t.mock.timers.tick(3 * REFRESH_MS);
  assert.equal(none.seen.renders, 0);
  present = journal.store;
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(none.seen.renders, 1);
  assert.equal(parts(none.frame(100)).list.length, 3);
});

test('an episode under the list that could not be read is read again at every look', t => {
  const { journal } = lark(t, ['Date', 'setInterval']);
  let failing = true;
  const flaky = new Proxy(journal.store, { get(target, name) {
    if (name === 'revisions') return episodeId => { if (failing) throw new Error('the journal is busy'); return target.revisions(episodeId); };
    const member = target[name];
    return typeof member === 'function' ? member.bind(target) : member;
  } });
  const { frame, seen } = paneOn(flaky);
  assert.equal(parts(frame(100)).under[3], '  The episode could not be read: the journal is busy');
  t.mock.timers.tick(2 * REFRESH_MS);
  assert.equal(seen.renders, 2);
  failing = false;
  assert.equal(parts(frame(100)).under[3], '  Revision 2 · ongoing · 2m ago · this session');
  seen.renders = 0;
  t.mock.timers.tick(2 * REFRESH_MS);
  assert.equal(seen.renders, 0);
});

test('a pane that is disposed of looks no more', t => {
  const { journal } = lark(t, ['Date', 'setInterval']);
  const { pane, frame, seen } = paneOn(journal.store);
  frame(100);
  pane.dispose();
  journal.begin(B, 'One more episode', ['A claim']);
  t.mock.timers.tick(120 * REFRESH_MS);
  assert.equal(seen.renders, 0);
  pane.dispose();
});

test('while there is no list the keys of the list do nothing: the list that comes back is the one that was left', t => {
  const { journal } = lark(t);
  let readable = true;
  const { frame, press } = paneOn(null, { journal: () => { if (!readable) throw new Error('the journal is busy'); return journal.store; } });
  press(DOWN);
  assert.deepEqual([titlesOf(frame(100)).length, selectedRow(frame(100))], [3, 1]);
  readable = false;
  assert.deepEqual(frame(100).slice(1), ['  The journal could not be read: the journal is busy', '─'.repeat(100), 'tab status  esc close']);
  // Neither the key that would narrow the list, nor the one that would read the episode that was selected, nor a move.
  press('s', ENTER, DOWN, END);
  assert.deepEqual(frame(100).slice(1), ['  The journal could not be read: the journal is busy', '─'.repeat(100), 'tab status  esc close']);
  readable = true;
  const back = frame(100);
  assert.deepEqual([titlesOf(back).length, selectedRow(back), parts(back).hints], [3, 1, '↑↓ select  ⏎ read  s this session  tab status  esc close']);
});

test('no row is wider than the pane whatever the text: wide characters, joined emoji, combining marks, a word longer than a row', t => {
  const { journal, write, claim, at } = journalAt(t);
  const WIDE_TITLE = '検索インデックスの再構築が三十分の予算を超える 🗃️👩‍💻 e\u0301te\u0301 naïve';
  const LONG_WORD = `https://example.invalid/${'segment-'.repeat(40)}end`;
  let episode = write(T0 - 2 * HOUR, A, null, WIDE_TITLE, 'investigation', 'ongoing', [claim('observation', 'observed', `夜間ビルドは四十七分かかった。 ${LONG_WORD} で確認した。`)]);
  episode = write(T0 - HOUR, B, episode, `${WIDE_TITLE} (続き)`, 'investigation', 'blocked',
    [claim('learning', 'hypothesis', 'セグメントの統合が三十一分を占める 🧪🧪🧪 '.repeat(6)), claim('decision', 'decision', `${'語'.repeat(120)} مرحبا بالعالم ${'x'.repeat(200)}`)]);
  // A title of one word, as long as a title may be.
  write(T0 - MINUTE, A, null, `https://example.invalid/${'segment-'.repeat(34)}end.`, 'discovery', 'succeeded', [claim('outcome', 'observed', 'A short claim.')]);
  at(T0);
  for (const rows of [10, 24, 40]) {
    for (let width = 8; width <= 170; width++) {
      const { pane, press } = paneOn(journal.store, { rows: () => rows });
      const fits = state => assert.ok(pane.render(width).every(line => visibleWidth(line) <= width), `${width} columns, ${rows} rows, ${state}`);
      fits('the list');
      press(DOWN); fits('the second episode');
      press('s'); fits('this session');
      press(ENTER); fits('an episode');
      press('e'); fits('with its evidence');
      press(END); fits('at its end');
      pane.dispose();
    }
  }
  // The wide title is cut at whole characters: the cell of a row is as wide as its column, and its cut is marked.
  const { frame } = paneOn(journal.store);
  const row = parts(frame(100)).list[1];
  assert.equal(visibleWidth(row), visibleWidth(parts(frame(100)).list[0]), 'both rows end in the same column');
  assert.match(row, /^ {2}検索インデックスの再構築が三十分の予算を超える 🗃️👩‍💻 é?.*… {2}blocked {2}/u);
});
