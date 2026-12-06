// `list` and `read`: the order, the filters and the pages of the one; the bounds, the cuts, the reading on and the
// redaction of the other.
import assert from 'node:assert/strict';
import { statSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { find, list, read, type Budget } from '../src/asked.ts';
import { PARTS_AN_ENTRY, PART_BYTES, READ_BYTES_EACH_WAY, RESULT_BYTES, type EntryShown, type Filter, type ReadOut } from '../src/question.ts';
import { repositoryRedaction } from '../src/redaction.ts';
import { compareInstants } from '../src/dates.ts';
import { FIRST_PAGE, at as instant, jointFilters, jointFixtures } from './recall-support.ts';
import { Corpus, NO_REDACTION, WHOLE_FILE, assistant, compaction, countedParts, holdingBench, text, thinking, toolCall, toolResult, user, withScratch, write } from './support.ts';

const UNBOUNDED: Budget = { over: () => false };
const ALL: Filter = { project: null, session: null, after: null, before: null };

test('list: newest first by the last entry, under every filter, on pages that neither repeat nor skip', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const { files, unendedBytes } = jointFixtures(corpus, scratch, 71);
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      await bench.pass('conversation-and-main-activity');
      const filters = jointFilters(files);
      assert.ok(filters.length > 25);
      for (const { name, filter } of filters) {
        const expected = files.filter((file) => (filter.project === null || file.project === filter.project) && (filter.session === null || file.session === filter.session)
          && (filter.after === null || compareInstants(instant(file.started), filter.after) >= 0) && (filter.before === null || compareInstants(instant(file.started), filter.before) < 0)).sort((a, b) => b.lastEntry - a.lastEntry);
        const listed = [];
        let view: string | null = null;
        for (let offset = 0; ; offset += 4) {
          const page = list({ index: bench.index, redaction: NO_REDACTION, ownFile: null }, { kind: 'list', filter, limit: 4, offset, setting: 'conversation-and-main-activity', ownFile: null, view });
          assert.ok(page.kind === 'listed');
          view = page.view;
          assert.equal(page.total, expected.length, name);
          assert.deepEqual(page.state.unread, { files: 1, bytes: unendedBytes }, 'the line that is not ended is said to be unread');
          listed.push(...page.sessions);
          if (page.sessions.length < 4) break;
        }
        assert.deepEqual(listed.map((session) => [session.session, session.project, session.started]), expected.map((file) => [file.session, file.project, new Date(file.started).toISOString()]), name);
        for (const [at, session] of listed.entries()) {
          const file = expected[at]!;
          const prompt = countedParts(file.path, NO_REDACTION, WHOLE_FILE).find((part) => part.kind === 'user');
          assert.deepEqual(session, {
            session: file.session, name: file.name, prompt: file.name !== null || prompt === undefined ? null : prompt.text, started: new Date(file.started).toISOString(),
            lastEntry: new Date(file.lastEntry).toISOString(), bytes: statSync(file.path).size, project: file.project, origin: file.origin, governing: file.governing, own: false,
          });
        }
      }
    } finally {
      bench.close();
    }
  });
});

const SECRET = 'zzsecretvalue';

test('read: around a hit within the bounds, cut where the bounds say, redacted, and on to both ends of the session', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const path = corpus.mainPath('--p--', 'long');
    const entries = [];
    for (let at = 1; at <= 120; at++) {
      if (at % 10 === 0) entries.push(toolResult(at, `result ${at} ${'output line '.repeat(400)}`));
      else if (at % 10 === 5) entries.push(assistant(at, [thinking(`thought ${at}`), text(`answer ${at} with password=${SECRET}`), ...Array.from({ length: 10 }, (_, call) => toolCall('bash', { command: `command ${at} ${call}`, token: SECRET }))]));
      else if (at === 63) entries.push(user(at, `the needle of entry ${at} ${'and a long prompt '.repeat(300)}`));
      else if (at % 10 === 7) entries.push({ type: 'custom', id: `c${at}`, parentId: null, timestamp: '2026-11-01T08:00:00.000Z', customType: 'x', data: { note: `custom ${at}` } });
      else if (at === 44) entries.push(compaction(at, `summary ${'of much that happened '.repeat(500)}`));
      else entries.push(user(at, `prompt ${at}`));
    }
    write(path, [{ type: 'session', version: 3, id: 'long', timestamp: '2026-11-01T08:00:00.000Z', cwd: scratch }, ...entries]);
    write(corpus.mainPath('--p--', 'other'), [{ type: 'session', version: 3, id: 'other', timestamp: '2026-11-02T08:00:00.000Z', cwd: scratch }, user(1, 'another session')]);
    const redaction = repositoryRedaction();
    const bench = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory, redaction });
    try {
      await bench.pass('everything');
      const { index } = bench;
      const file = index.catalogue.files().find((candidate) => candidate.session === 'long')!;
      const other = index.catalogue.files().find((candidate) => candidate.session === 'other')!;
      /** Every entry of the file that has a part, by a count that does not use the reader. */
      const offsets = [...new Set(countedParts(path, redaction, WHOLE_FILE).map((part) => part.offset))];
      const places = offsets.map((offset) => `${file.id}:${offset}`);
      assert.equal(places.length, 108);
      const ask = (place: string | null, direction: 'around' | 'before' | 'after'): ReadOut => {
        const out = read({ index, redaction, ownFile: null }, { kind: 'read', session: 'long', place, direction, setting: 'everything', ownFile: null });
        assert.equal(out.kind, 'read');
        if (out.kind !== 'read') throw new Error('not read');
        return out;
      };
      const shownBytes = (shown: readonly EntryShown[]): number => shown.reduce((sum, entry) => sum + entry.parts.reduce((bytes, part) => bytes + Buffer.byteLength(part.text), 0), 0);

      // Around the hit of a find.
      const found = find({ index, redaction, ownFile: null }, { kind: 'find', query: 'needle', mode: 'words', filter: ALL, limit: 5, offset: 0, setting: 'everything', ...FIRST_PAGE }, UNBOUNDED);
      assert.ok(found.kind === 'found' && found.hits.length === 1);
      const around = ask(found.hits[0]!.place, 'around');
      const asked = around.entries.findIndex((entry) => entry.asked);
      assert.equal(around.entries.filter((entry) => entry.asked).length, 1);
      assert.equal(around.entries[asked]!.place, places[62 - 6]);
      assert.match(around.entries[asked]!.parts[0]!.text, /^the needle of entry 63/);
      assert.deepEqual(around.entries.map((entry) => entry.place), places.slice(62 - 6 - asked, 62 - 6 - asked + around.entries.length), 'the entries are those of the file, in their order, none left out');
      const [before, after] = [around.entries.slice(0, asked), around.entries.slice(asked)];
      assert.ok(before.length > 3 && after.length > 3);
      assert.ok(shownBytes(before) <= READ_BYTES_EACH_WAY && shownBytes(after) <= READ_BYTES_EACH_WAY, 'each way within its bound');
      assert.ok(shownBytes(places.slice(0, 62 - 6 - asked).length === 0 ? [] : [...before, ask(around.earlier, 'before').entries.at(-1)!]) > READ_BYTES_EACH_WAY, 'and the next entry would have passed it');

      // The cuts.
      for (const entry of around.entries) {
        assert.ok(entry.parts.length <= PARTS_AN_ENTRY);
        for (const part of entry.parts) assert.ok(Buffer.byteLength(part.text) <= (part.kind === 'result' ? RESULT_BYTES : PART_BYTES));
      }
      const long = around.entries[asked]!.parts[0]!;
      assert.deepEqual({ shown: Buffer.byteLength(long.text), cut: long.cutBytes }, { shown: PART_BYTES, cut: Buffer.byteLength(`the needle of entry 63 ${'and a long prompt '.repeat(300)}`) - PART_BYTES });
      const result = around.entries.find((entry) => entry.parts[0]!.kind === 'result')!.parts[0]!;
      assert.equal(Buffer.byteLength(result.text), RESULT_BYTES);
      assert.ok(result.cutBytes > 3000);
      const many = around.entries.find((entry) => entry.partsLeftOut > 0)!;
      assert.deepEqual({ shown: many.parts.length, left: many.partsLeftOut }, { shown: PARTS_AN_ENTRY, left: 12 - PARTS_AN_ENTRY });

      // Nothing that the redaction removes is shown.
      assert.ok(!JSON.stringify(around).includes(SECRET));
      assert.ok(JSON.stringify(around).includes('password=[REDACTED]'));

      // On in both directions from the hit, to the ends.
      const forward = [...around.entries];
      for (let out = around; out.later !== null;) { out = ask(out.later, 'after'); forward.push(...out.entries); assert.ok(forward.length < 500); }
      const backward = [...around.entries];
      for (let out = around; out.earlier !== null;) { out = ask(out.earlier, 'before'); backward.unshift(...out.entries); assert.ok(backward.length < 500); }
      assert.deepEqual(forward.map((entry) => entry.place), places.slice(62 - 6 - asked));
      assert.deepEqual(backward.map((entry) => entry.place), places.slice(0, 62 - 6 - asked + around.entries.length));

      // From the beginning, without a place; and a whole walk forward equals the walk back from the end.
      const all = [];
      let last = ask(null, 'around');
      assert.equal(last.earlier, null);
      all.push(...last.entries);
      while (last.later !== null) { last = ask(last.later, 'after'); all.push(...last.entries); }
      assert.deepEqual(all.map((entry) => entry.place), places);
      const back = [];
      for (let out = ask(`${file.id}:${file.offset}`, 'before'); ; out = ask(out.earlier, 'before')) {
        back.unshift(...out.entries);
        if (out.earlier === null) break;
      }
      assert.deepEqual(back.map((entry) => entry.place), places);
      assert.equal(ask(`${file.id}:${file.offset}`, 'before').later, null, 'nothing follows the last entry');

      // Places that are none.
      const refused = (place: string | null, session: string): string => {
        const out = read({ index, redaction, ownFile: null }, { kind: 'read', session, place, direction: 'around', setting: 'everything', ownFile: null });
        assert.equal(out.kind, 'refused');
        return out.kind === 'refused' ? out.reason : '';
      };
      assert.match(refused(`${file.id}:${offsets[5]! + 1}`, 'long'), /no entry of the session begins/);
      assert.match(refused(`${file.id}:${file.size + 10}`, 'long'), /no entry of the session begins/);
      assert.match(refused(`${other.id}:0`, 'long'), /not in a session of this id/);
      assert.match(refused('here', 'long'), /a place is what a hit/);
      assert.match(refused(null, 'no-such-session'), /holds no session of this id/);
    } finally {
      bench.close();
    }
  });
});
