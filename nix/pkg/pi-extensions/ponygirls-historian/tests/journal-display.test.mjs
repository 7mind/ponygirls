// What the journal's pane and listing make of recorded text, and the listing that `/historian journal` gives where there is no pane.
import assert from 'node:assert/strict';
import test from 'node:test';
import { LISTED_EPISODES, journalListing, nothingRecorded, shown, shownLines } from '../src/journal-display.ts';

const MARKDOWN = '/agent/historian/projects/abc/journal.md';
const head = (index, more = {}) => ({ episodeId: `episode-${index}`, title: `Episode ${index}`, kind: 'experiment', status: 'ongoing', revision: 1,
  recordedAt: new Date(Date.UTC(2026, 11, 7, 12, 0, 0) - index * 60_000).toISOString(), ...more });

test('a recorded text is drawn on one line with every character that acts on a terminal as its escape', () => {
  assert.equal(shown('A plain title: 100% of "it", with ünïcödé and 絵文字 🗃️'), 'A plain title: 100% of "it", with ünïcödé and 絵文字 🗃️');
  assert.equal(shown('one\ntwo\r\nthree\rfour\tfive'), 'one two three four five');
  assert.equal(shown('\x1b[2J\x1b]0;title\x07\x00\x7f\x9b31m'), '\\u{1b}[2J\\u{1b}]0;title\\u{7}\\u{0}\\u{7f}\\u{9b}31m');
  assert.equal(shown('a\u202eb\u2066c\u2069d\u200ee\u200ff\u061cg\u2028h\u2029i'), 'a\\u{202e}b\\u{2066}c\\u{2069}d\\u{200e}e\\u{200f}f\\u{61c}g\\u{2028}h\\u{2029}i');
  // Every C0 and C1 control, DEL, and the controls of direction and of lines: none is left as it is.
  const acting = [...Array.from({ length: 0x20 }, (_unused, code) => code), ...Array.from({ length: 0x21 }, (_unused, code) => 0x7f + code),
    0x061c, 0x200e, 0x200f, 0x2028, 0x2029, 0x202a, 0x202b, 0x202c, 0x202d, 0x202e, 0x2066, 0x2067, 0x2068, 0x2069];
  for (const code of acting) {
    const drawn = shown(`a${String.fromCodePoint(code)}b`);
    assert.match(drawn, /^a(?: |\\u\{[0-9a-f]+\})b$/, `U+${code.toString(16)}`);
  }
});

test('the lines of a recorded text are its own, each safe to draw', () => {
  assert.deepEqual(shownLines('one\ntwo\r\nthree\rfour'), ['one', 'two', 'three', 'four']);
  assert.deepEqual(shownLines('a\tb\x1b[1m\n\nc\u2028d'), ['a    b\\u{1b}[1m', '', 'c\\u{2028}d']);
  assert.deepEqual(shownLines(''), ['']);
});

test('where nothing is recorded the words say whether a journal exists and how recording starts', () => {
  assert.equal(nothingRecorded(false, false), 'No journal for this project yet. /historian on starts recording.');
  assert.equal(nothingRecorded(false, true), 'No journal yet. The Historian writes the first episode when this session has something to record.');
  assert.equal(nothingRecorded(true, false), 'No episode yet. /historian on starts recording.');
  assert.equal(nothingRecorded(true, true), 'No episode yet. The Historian writes the first one when this session has something to record.');
  assert.equal(journalListing(null, MARKDOWN, true, false), nothingRecorded(false, false));
  assert.equal(journalListing([], MARKDOWN, true, true), nothingRecorded(true, true));
});

test('the listing is the newest episodes, a line each in aligned columns, and where every revision is', () => {
  const heads = [head(0, { title: 'Export of the Lark index times out', kind: 'investigation', revision: 1234 }), head(14, { title: 'Chunk size 16 passes', status: 'succeeded' }),
    head(65, { title: 'A title\nof two lines \x1b[31m', kind: 'deployment', status: 'blocked', revision: 2 })];
  assert.equal(journalListing(heads, MARKDOWN, true, true), [
    'Historian journal: 3 episodes, the newest first, a line each (recorded, status, kind, revisions, title):',
    '2026-12-07T12:00:00.000Z  ongoing    investigation  1,234  Export of the Lark index times out',
    '2026-12-07T11:46:00.000Z  succeeded  experiment         1  Chunk size 16 passes',
    '2026-12-07T10:55:00.000Z  blocked    deployment         2  A title of two lines \\u{1b}[31m',
    `Every revision, with its claims and evidence references: ${MARKDOWN}`,
  ].join('\n'));
  assert.equal(journalListing([heads[1]], MARKDOWN, true, false).split('\n')[0], 'Historian journal: 1 episode, the newest first, a line each (recorded, status, kind, revisions, title):');
  // A file that could not be written last time is not said to hold every revision as it is now.
  assert.equal(journalListing(heads, MARKDOWN, false, true).split('\n').at(-1),
    `Every revision, with its claims and evidence references: ${MARKDOWN} (not current: the last writing of it failed; /historian status says why)`);
});

test('a journal of more episodes than the listing holds is listed by its newest twenty, and says how many it has', () => {
  assert.equal(LISTED_EPISODES, 20);
  const heads = Array.from({ length: 1283 }, (_unused, index) => head(index));
  const lines = journalListing(heads, MARKDOWN, true, true).split('\n');
  assert.equal(lines[0], 'Historian journal: 1,283 episodes. The newest 20, a line each (recorded, status, kind, revisions, title):');
  assert.deepEqual(lines.slice(1, -1).map(line => line.split('  ').at(-1)), Array.from({ length: 20 }, (_unused, index) => `Episode ${index}`));
  assert.equal(lines.length, 22);
  const exactly = journalListing(heads.slice(0, 20), MARKDOWN, true, true).split('\n');
  assert.deepEqual([exactly[0], exactly.length], ['Historian journal: 20 episodes, the newest first, a line each (recorded, status, kind, revisions, title):', 22]);
  assert.equal(journalListing(heads.slice(0, 21), MARKDOWN, true, true).split('\n')[0], 'Historian journal: 21 episodes. The newest 20, a line each (recorded, status, kind, revisions, title):');
});
