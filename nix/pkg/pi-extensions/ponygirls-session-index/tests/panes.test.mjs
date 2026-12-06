// The status pane /session-index: every fact and figure against the session files of the test, counted by other
// code than the index's, in each state that a real worker brings a catalogue to; off and before any catalogue it
// reads nothing and makes nothing; a reading that is late or fails is said in place of the facts.
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { collectPonyEntries } from '@ponygirls/pi-ui';
import { inProcess } from '../src/asking.ts';
import { LEASE_EXPIRY_MILLISECONDS } from '../src/indexer.ts';
import { COMMAND, PANE_READ_BOUND_MILLISECONDS, readInProcess } from '../src/pane-command.ts';
import { readIndex } from '../src/pane-reading.ts';
import { INDEXED_FILE, SWITCH_FILE } from '../src/settings.ts';
import { append, bench, entries, holdingBench, Random, withScratch } from './support.ts';
import { DAY, NARROW, WIDE, corpusOf, ended, factsOf, harness, listing, size, sizeOf, sum, textOf } from './pane-support.mjs';

const ON = JSON.stringify({ version: 2, enabled: true });
const MAIN = 'conversation-and-main-activity', EVERY = 'everything', NONE = 'conversation-only';
/** What the worker's clock moves by at each look at it: more than a renewal of the lease is apart, so that every
 *  renewal is written and the lease says what the worker did last. */
const STEP_MILLISECONDS = 6_000;
/** How long after the worker's last look at its clock a pane reads. */
const LATER_MILLISECONDS = 2_000;
/** The rows a worker gives in its first look before it hears a stop for the first time. */
const HEARD_AFTER_ROWS = 255;
const SLOW_THREAD = new URL('./slow-pane-thread.ts', import.meta.url);
/** Waits, within a bound, for what follows an event of another process: the end of a child that was killed. */
async function settled(what, holds) {
  const deadline = Date.now() + 10_000;
  while (!holds()) {
    assert.ok(Date.now() < deadline, what);
    await new Promise(done => setTimeout(done, 20));
  }
}
const children = () => process.getActiveResourcesInfo().filter(resource => resource === 'ProcessWrap').length;

/** A worker's clock that moves at each look, and the clock of a pane that reads `LATER_MILLISECONDS` after. */
function clocks() {
  const worker = { time: DAY, step: STEP_MILLISECONDS, now() { this.time += this.step; return this.time; } };
  return { worker, reader: { later: LATER_MILLISECONDS, now() { return worker.time + this.later; } } };
}

/** An agent directory with session files, a project, the switch on for the account, and the panes over them. */
function fixture(scratch, main, subagent, entriesEach) {
  const { corpus, files } = corpusOf(scratch, main, subagent, entriesEach);
  const cwd = join(scratch, 'project');
  mkdirSync(cwd);
  writeFileSync(join(corpus.agentDirectory, SWITCH_FILE), ON);
  const { worker, reader } = clocks();
  const h = harness({ agentDir: corpus.agentDirectory, cwd, clock: reader });
  h.state.half = { offered: true, setting: MAIN, worker: process.pid, ended: null };
  const workerOf = options => bench({ root: h.root, agentDirectory: corpus.agentDirectory, clock: worker, ...options });
  return { corpus, files, cwd, h, worker, reader, workerOf };
}

/** The facts of the status pane at both widths, which must be the same facts; and the title line of each. */
async function facts(h) {
  const { drawn: [wide, narrow], details } = await h.status([WIDE, NARROW]);
  for (const [drawn, width] of [[wide, WIDE], [narrow, NARROW]]) for (const line of drawn) assert.ok(line.length <= width, `${width}: ${line}`);
  assert.deepEqual(factsOf(narrow), factsOf(wide), 'the facts at 60 columns are those at 100');
  return { facts: factsOf(wide), wide, narrow, details };
}
const title = (state, width) => { const right = ` ${state} ──`; return `── Session index ${'─'.repeat(width - 17 - right.length)}${right}`; };
const FOOTER = wide => ['─'.repeat(wide), '↑↓ scroll  d details  esc close'];

test('off, which is the default: State and Switch only, at both widths; nothing is read and nothing is made, also beside an index that another session keeps', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch, 2, 1, 5);
    const cwd = join(scratch, 'project');
    mkdirSync(cwd);
    for (const kept of [false, true]) {
      if (kept) { const made = holdingBench({ root: join(corpus.agentDirectory, 'session-index'), agentDirectory: corpus.agentDirectory }); await made.pass(MAIN); made.close(); }
      const h = harness({ agentDir: corpus.agentDirectory, cwd, index: () => { throw new Error('the index was read'); } });
      const before = listing(scratch);
      const { drawn: [wide, narrow], details } = await h.status([WIDE, NARROW]);
      assert.deepEqual(wide, [title('off · default', WIDE),
        '  State   off (default setting) · no tool, no worker, and the index is not read',
        '  Switch  /session-index settings switches it on for this session, this project or the account', ...FOOTER(WIDE)]);
      assert.deepEqual(narrow, [title('off · default', NARROW),
        '  State   off (default setting)', '          · no tool, no worker, and the index is not read',
        '  Switch  /session-index settings switches it on for this', '          session, this project or the account', ...FOOTER(NARROW)]);
      assert.deepEqual(details.slice(1, -2), ['Session index: off · default', 'State: off (default setting) · no tool, no worker, and the index is not read',
        'Switch: /session-index settings switches it on for this session, this project or the account']);
      // The settings pane, its value list, and both commands as text.
      const { showing } = await h.settings();
      h.keys('\t', '\t', '\x1b[B');
      await h.act('\r');
      await h.close(showing);
      await h.command('', { ...h.ctx, mode: 'print', hasUI: false });
      await h.command('settings', { ...h.ctx, mode: 'print', hasUI: false });
      assert.deepEqual(h.asked, []);
      assert.deepEqual(listing(scratch), before, 'no file or directory was made or changed');
      assert.equal(existsSync(h.root), kept);
      assert.deepEqual(h.notices, []);
    }
  });
});

test('off for the session while the account has it on, and a session that the switch has left and that has not followed yet', async () => {
  await withScratch(async (scratch) => {
    const { h } = fixture(scratch, 1, 0, 3);
    h.manager.appendCustomEntry('ponygirls.session-index.setting', { version: 1, sessionId: h.manager.getSessionId(), enabled: false });
    const off = await facts(h);
    assert.deepEqual(off.facts, { State: 'off (session setting) · this session keeps the tool and its worker until the end of its next turn',
      Switch: '/session-index settings switches it on for this session, this project or the account' });
    assert.equal(off.wide[0], title('off · session', WIDE));
    assert.deepEqual(h.asked, []);
    h.state.half = { ...h.state.half, offered: false, worker: null };
    assert.equal((await facts(h)).facts.State, 'off (session setting) · no tool, no worker, and the index is not read');
  });
});

test('on before any catalogue: the pane says so, read by the reading\'s own process, and nothing is made', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch, 1, 1, 3);
    const cwd = join(scratch, 'project');
    mkdirSync(cwd);
    writeFileSync(join(corpus.agentDirectory, SWITCH_FILE), ON);
    const h = harness({ agentDir: corpus.agentDirectory, cwd, index: readInProcess });
    const before = listing(scratch), running = children();
    const shown = await facts(h);
    assert.deepEqual(shown.facts, {
      State: 'on (global setting) · session_recall is offered from the end of this session\'s next turn',
      Indexes: 'the conversation of every session · the activity of main sessions',
      Worker: 'this session runs no worker',
      Index: `${h.root} · no catalogue yet: nothing is indexed`,
    });
    assert.equal(shown.wide[0], title('on · global', WIDE));
    assert.equal(shown.narrow[0], title('on · global', NARROW));
    // A directory without a catalogue, and a catalogue's file without its tables, are no catalogue either.
    mkdirSync(h.root);
    assert.equal((await facts(h)).facts.Index, `${h.root} · no catalogue yet: nothing is indexed`);
    writeFileSync(join(h.root, 'catalogue.sqlite'), '');
    const made = listing(scratch);
    assert.equal((await facts(h)).facts.Index, `${h.root} · no catalogue yet: nothing is indexed`);
    const { showing } = await h.settings();
    h.keys('\t', '\t', '\x1b[B');
    h.state.choose = null;
    await h.act('\r');
    assert.deepEqual(h.selections.at(-1), { title: 'Activity indexed', options: ['main sessions (default) · not measured yet', 'every session · not measured yet', 'none · not measured yet'] });
    await h.close(showing);
    assert.deepEqual(listing(scratch), made, 'nothing was made beside what the test put there');
    rmSync(h.root, { recursive: true });
    assert.deepEqual(listing(scratch), before);
    assert.equal(h.asked.length, 4);
    await settled('no process of a reading is left', () => children() === running);
    assert.deepEqual(h.notices, []);
  });
});

test('first build: while no pass has begun, and while no file was read to its end; then indexing, with figures of a part of the files', async () => {
  await withScratch(async (scratch) => {
    const { files, h, workerOf, corpus } = fixture(scratch, 200, 100, 3);
    const made = workerOf({});
    try {
      // The worker has taken the lease and has begun no pass.
      assert.equal(made.indexer.acquire(), true);
      assert.equal(made.index.catalogue.setting(), null);
      const begun = await facts(h);
      assert.equal(begun.facts.Worker, `this session's worker holds the lease (pid ${process.pid}) · first build · 0 of 0 session files read to their end · lease renewed 2s ago`);
      assert.equal(begun.facts.Indexed, '0 of 0 session files · 0 B of text counted for this setting');
      assert.equal(begun.facts.Waiting, 'nothing');
      // Told to stop, it ends its pass at the first place where it hears: before it gives the 256th file its row.
      assert.equal((await made.indexer.pass(MAIN, { stopped: () => true })).complete, false);
      const registered = [...files.filter(file => file.origin === 'main'), ...files.filter(file => file.origin === 'subagent')].slice(0, HEARD_AFTER_ROWS);
      assert.equal(made.index.catalogue.files().length, registered.length);
      const mains = registered.filter(file => file.origin === 'main');
      const listed = await facts(h);
      assert.deepEqual(listed.facts, {
        State: 'on (global setting) · session_recall is offered',
        Indexes: 'the conversation of every session · the activity of main sessions',
        Indexed: '0 of 255 session files · 0 B of text counted for this setting',
        Waiting: `255 session files · ${size(sum(registered.map(file => sizeOf(file) - file.headerBytes)))} of session files to read · activity of 200 session files to add (${size(sum(mains.map(file => file.headerBytes)))} to read again)`,
        Worker: `this session's worker holds the lease (pid ${process.pid}) · first build · 0 of 255 session files read to their end · lease renewed 2s ago`,
        Index: `${h.root} · ${size(readIndex({ root: h.root, setting: MAIN }, { now: () => 0 }).reading.diskBytes)} on disk`,
      });
      assert.equal(listed.wide[0], title('on · global', WIDE));
      // The next pass gives the other files their rows and reads one file, the newest, to its end.
      assert.equal((await made.indexer.pass(MAIN, { stopped: () => true })).complete, false);
      const [newest, ...others] = files;
      const one = await facts(h);
      assert.equal(one.facts.Indexed, `1 of 300 session files · ${size(textOf([newest])[MAIN])} of text counted for this setting`);
      assert.equal(one.facts.Waiting, `299 session files · ${size(sum(others.map(file => sizeOf(file) - file.headerBytes)))} of session files to read · activity of 199 session files to add (${size(sum(others.filter(file => file.origin === 'main').map(file => file.headerBytes)))} to read again)`);
      assert.equal(one.facts.Worker, `this session's worker holds the lease (pid ${process.pid}) · indexing · 1 of 300 session files read to their end · lease renewed 2s ago`);
      // The value list: figures of the one file, and of how many files they are.
      const { showing } = await h.settings();
      h.keys('\t', '\t', '\x1b[B');
      await h.act('\r');
      const counted = textOf([newest]);
      assert.deepEqual(h.selections.at(-1), { title: 'Activity indexed · text counted in 1 of 300 session files',
        options: [`main sessions (default) · ${size(counted[MAIN])} of text`, `every session · ${size(counted[EVERY])} of text`, `none · ${size(counted[NONE])} of text`] });
      await h.close(showing);
      assert.ok(corpus.agentDirectory);
    } finally {
      made.close();
    }
  });
});

test('up to date: every figure against a count of the files; whose worker holds the lease; a lease that expired; files that grew', async () => {
  await withScratch(async (scratch) => {
    const { files, h, worker, reader, workerOf } = fixture(scratch, 3, 4, 40);
    const made = workerOf({});
    try {
      // The real loop of a worker, held where it waits for its next look: after its first pass and a second one
      // that found nothing to do.
      let sleeps = 0, released = false, release = () => {};
      const held = new Promise(resolve => { release = () => { released = true; resolve(); }; });
      let arrived = () => {};
      const waiting = new Promise(resolve => { arrived = resolve; });
      // A second pass begins in the instant in which the wait before it ended, as a worker's does by the real
      // clock: the test's clock stands still from the renewal that ended the wait.
      const running = made.indexer.run({ setting: () => MAIN, stopped: () => { if (sleeps === 1) worker.step = 0; return released; },
        sleep: async () => { sleeps += 1; if (sleeps === 2) { arrived(); await held; worker.step = STEP_MILLISECONDS; } } });
      await waiting;
      const text = textOf(files);
      const disk = () => size(readIndex({ root: h.root, setting: MAIN }, { now: () => 0 }).reading.diskBytes);
      const idle = await facts(h);
      assert.deepEqual(idle.facts, {
        State: 'on (global setting) · session_recall is offered',
        Indexes: 'the conversation of every session · the activity of main sessions',
        Indexed: `7 of 7 session files · ${size(text[MAIN])} of text counted for this setting`,
        Waiting: 'nothing',
        Worker: `this session's worker holds the lease (pid ${process.pid}) · idle · lease renewed 2s ago`,
        Index: `${h.root} · ${disk()} on disk`,
      });
      assert.ok(text[NONE] > 0 && text[NONE] < text[MAIN] && text[MAIN] < text[EVERY], 'the three values index different text of the fixture');
      assert.equal(idle.details[1], 'Session index: on · global');
      assert.equal(idle.details[6], `Worker: this session's worker holds the lease (pid ${process.pid}) · idle · lease renewed 2s ago`);
      // The same catalogue in a session whose worker is another process, and in one that runs none.
      h.state.half = { ...h.state.half, worker: process.pid + 1 };
      assert.equal((await facts(h)).facts.Worker, `another session's worker holds the lease (pid ${process.pid}) · idle · lease renewed 2s ago`);
      h.state.half = { ...h.state.half, worker: null };
      assert.equal((await facts(h)).facts.Worker, `another session's worker holds the lease (pid ${process.pid}) · idle · lease renewed 2s ago`);
      h.state.half = { ...h.state.half, worker: process.pid };
      // The value list of a catalogue with nothing left to read: the figures, and no count of files.
      const { showing } = await h.settings();
      h.keys('\t', '\t', '\x1b[B');
      await h.act('\r');
      assert.deepEqual(h.selections.at(-1), { title: 'Activity indexed',
        options: [`main sessions (default) · ${size(text[MAIN])} of text`, `every session · ${size(text[EVERY])} of text`, `none · ${size(text[NONE])} of text`] });
      await h.close(showing);
      // A holder that fell silent: the lease expires at 30 s after its last renewal, and not a millisecond before.
      reader.later = LEASE_EXPIRY_MILLISECONDS - 1;
      assert.equal((await facts(h)).facts.Worker, `this session's worker holds the lease (pid ${process.pid}) · idle · lease renewed 29s ago`);
      reader.later = LEASE_EXPIRY_MILLISECONDS;
      assert.equal((await facts(h)).facts.Worker, `the lease of pid ${process.pid} has expired · renewed 30s ago · the next worker that looks takes it`);
      reader.later = 150_000;
      assert.equal((await facts(h)).facts.Worker, `the lease of pid ${process.pid} has expired · renewed 2m ago · the next worker that looks takes it`);
      reader.later = LATER_MILLISECONDS;
      // Two files grew since. The worker's next look, stopped after the first file it read, finds both grown and
      // reads the newer one: the other waits with what was appended to it.
      const [newer, older] = [files[0], files[5]];
      const before = sizeOf(older);
      for (const [file, time] of [[older, DAY / 1000 + 100], [newer, DAY / 1000 + 200]]) { append(file.path, entries(new Random(5), 500, 12)); utimesSync(file.path, time, time); }
      release();
      await running;
      assert.equal(made.index.catalogue.lease(), null, 'a worker that is told to stop gives the lease back');
      const stopped = await facts(h);
      assert.equal(stopped.facts.Worker, `no worker holds the lease · this session's worker (pid ${process.pid}) has not taken it`);
      assert.equal(stopped.facts.Indexed, `7 of 7 session files · ${size(text[MAIN])} of text counted for this setting`, 'the catalogue has not seen the files grow');
      assert.equal(made.indexer.acquire(), true);
      assert.equal((await made.indexer.pass(MAIN, { stopped: () => true })).complete, false);
      const partly = await facts(h);
      const counted = textOf(files.map(file => file === older ? { ...file, upTo: before } : file));
      assert.equal(partly.facts.Indexed, `6 of 7 session files · ${size(counted[MAIN])} of text counted for this setting`);
      assert.equal(partly.facts.Waiting, `1 session file · ${size(sizeOf(older) - before)} of session files to read`);
      assert.notEqual(counted[MAIN], text[MAIN]);
      assert.ok(worker.time > DAY);
    } finally {
      made.close();
    }
  });
});
