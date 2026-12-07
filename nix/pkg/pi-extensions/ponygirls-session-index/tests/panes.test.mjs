// The status pane /session-index: every fact and figure against the session files of the test, counted by other
// code than the index's, in each state that a real worker brings a catalogue to; off and before any catalogue it
// reads nothing and makes nothing; a reading that is late or fails is said in place of the facts.
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readdirSync, rmSync, statSync, utimesSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';
import { collectPonyEntries } from '@ponygirls/pi-ui';
import { WALL_CLOCK, inProcess } from '../src/asking.ts';
import { LEASE_EXPIRY_MILLISECONDS } from '../src/indexer.ts';
import { COMMAND, PANE_READ_BOUND_MILLISECONDS, PANE_THREAD, readInProcess } from '../src/pane-command.ts';
import { readMeaning } from '../src/meaning-state.ts';
import { readPane } from '../src/pane-reading.ts';
import { INDEXED_FILE, SWITCH_FILE } from '../src/settings.ts';
import { Corpus, append, bench, entries, header, holdingBench, lineOf, Random, user, withScratch, write } from './support.ts';
import { DAY, NARROW, WIDE, corpusOf, diskOf, ended, factsOf, harness, listing, size, sizeOf, sum, textOf } from './pane-support.mjs';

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
/** A clock whose bound comes when a test brings it: `come` is null until a bound was set, and after it was forgotten. */
function movedClock() {
  const moved = { come: null, set: [], clock: (milliseconds, come) => { moved.set.push(milliseconds); moved.come = come; return () => { moved.come = null; }; } };
  return moved;
}
/** The reading's own process as the panes start it, by a clock that no test moves: for the tests whose subject is
 *  what the process reads. How long a host takes to start it is the host's matter. */
const inOwnProcess = (asked, signal) => readInProcess({ asked, thread: PANE_THREAD, bound: PANE_READ_BOUND_MILLISECONDS, clock: movedClock().clock, signal });
/** Waits, within a bound, for what follows an event of another process: the end of a child that was killed. */
async function settled(what, holds) {
  const deadline = Date.now() + 10_000;
  while (!holds()) {
    assert.ok(Date.now() < deadline, what);
    await new Promise(done => setTimeout(done, 20));
  }
}
const children = () => process.getActiveResourcesInfo().filter(resource => resource === 'ProcessWrap').length;
/** The processes this file's own process has started before any test: a reading's process is one more until it is gone. */
const NO_READING = children();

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
  // A path that is longer than a line is broken after a slash, at either width: the facts are compared without their blanks.
  const unspaced = drawn => Object.fromEntries(Object.entries(factsOf(drawn)).map(([label, value]) => [label, value.replace(/\s+/g, '')]));
  assert.deepEqual(unspaced(narrow), unspaced(wide), 'the facts at 60 columns are those at 100');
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
    const h = harness({ agentDir: corpus.agentDirectory, cwd, index: inOwnProcess });
    const before = listing(scratch);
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
    assert.deepEqual(h.selections.at(-1), { title: 'Activity indexed · not measured yet', options: ['main sessions (default)', 'every session', 'none'] });
    await h.close(showing);
    assert.deepEqual(listing(scratch), made, 'nothing was made beside what the test put there');
    rmSync(h.root, { recursive: true });
    assert.deepEqual(listing(scratch), before);
    assert.equal(h.asked.length, 4);
    await settled('no process of a reading is left', () => children() === NO_READING);
    assert.deepEqual(h.notices, []);
  });
});

test('first build: while no pass has begun, and while no file was settled; then indexing, with figures of a part of the files', async () => {
  await withScratch(async (scratch) => {
    const { files, h, workerOf, corpus } = fixture(scratch, 200, 100, 3);
    const made = workerOf({});
    try {
      // The worker has taken the lease and has begun no pass.
      assert.equal(made.indexer.acquire(), true);
      assert.equal(made.index.catalogue.setting(), null);
      const begun = await facts(h);
      assert.equal(begun.facts.Worker, `this session's worker holds the lease (pid ${process.pid}) · first build · lease renewed 2s ago`);
      assert.equal(begun.facts.Indexed, '0 of 0 session files in full · 0 B of text counted for this setting');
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
        Indexed: '0 of 255 session files in full · 0 B of text counted for this setting',
        Waiting: `255 session files · ${size(sum(registered.map(file => sizeOf(file) - file.headerBytes)))} of session files to read · activity of 200 session files to add (${size(sum(mains.map(file => file.headerBytes)))} to read again)`,
        Meaning: 'off · no embedding service in the search settings',
        Worker: `this session's worker holds the lease (pid ${process.pid}) · first build · lease renewed 2s ago`,
        Index: `${h.root} · ${size(diskOf(h.root))} on disk`,
      });
      assert.equal(listed.wide[0], title('on · global', WIDE));
      // The next pass gives the other files their rows and reads one file, the newest, to its end.
      assert.equal((await made.indexer.pass(MAIN, { stopped: () => true })).complete, false);
      const [newest, ...others] = files;
      const one = await facts(h);
      assert.equal(one.facts.Indexed, `1 of 300 session files in full · ${size(textOf([newest])[MAIN])} of text counted for this setting`);
      assert.equal(one.facts.Waiting, `299 session files · ${size(sum(others.map(file => sizeOf(file) - file.headerBytes)))} of session files to read · activity of 199 session files to add (${size(sum(others.filter(file => file.origin === 'main').map(file => file.headerBytes)))} to read again)`);
      assert.equal(one.facts.Worker, `this session's worker holds the lease (pid ${process.pid}) · indexing · lease renewed 2s ago`);
      // The value list: figures of the one file, and of how many files they are.
      const { showing } = await h.settings();
      h.keys('\t', '\t', '\x1b[B');
      await h.act('\r');
      const counted = textOf([newest]);
      assert.deepEqual(h.selections.at(-1), { title: 'Activity indexed · text counted in 1 session file; 299 of 300 have more to read',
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
      const idle = await facts(h);
      assert.deepEqual(idle.facts, {
        State: 'on (global setting) · session_recall is offered',
        Indexes: 'the conversation of every session · the activity of main sessions',
        Indexed: `7 of 7 session files in full · ${size(text[MAIN])} of text counted for this setting`,
        Waiting: 'nothing',
        Meaning: 'off · no embedding service in the search settings',
        Worker: `this session's worker holds the lease (pid ${process.pid}) · idle · lease renewed 2s ago`,
        Index: `${h.root} · ${size(diskOf(h.root))} on disk`,
      });
      assert.ok(text[NONE] > 0 && text[NONE] < text[MAIN] && text[MAIN] < text[EVERY], 'the three values index different text of the fixture');
      assert.equal(idle.details[1], 'Session index: on · global');
      assert.equal(idle.details[6], 'Meaning: off · no embedding service in the search settings');
      assert.equal(idle.details[7], `Worker: this session's worker holds the lease (pid ${process.pid}) · idle · lease renewed 2s ago`);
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
      assert.equal(stopped.facts.Indexed, `7 of 7 session files in full · ${size(text[MAIN])} of text counted for this setting`, 'the catalogue has not seen the files grow');
      assert.equal(made.indexer.acquire(), true);
      assert.equal((await made.indexer.pass(MAIN, { stopped: () => true })).complete, false);
      const partly = await facts(h);
      const counted = textOf(files.map(file => file === older ? { ...file, upTo: before } : file));
      assert.equal(partly.facts.Indexed, `6 of 7 session files in full · ${size(counted[MAIN])} of text counted for this setting`);
      assert.equal(partly.facts.Waiting, `1 session file · ${size(sizeOf(older) - before)} of session files to read`);
      assert.notEqual(counted[MAIN], text[MAIN]);
      assert.ok(worker.time > DAY);
    } finally {
      made.close();
    }
  });
});

test('a change of the setting being carried out: what the worker still has to add or to remove, before it began and after it was stopped halfway', async () => {
  await withScratch(async (scratch) => {
    const { files, h, workerOf, corpus } = fixture(scratch, 3, 4, 40);
    const text = textOf(files);
    const saved = value => writeFileSync(join(corpus.agentDirectory, INDEXED_FILE), JSON.stringify({ version: 1, indexed: value }));
    saved(EVERY);
    let released = 0;
    const made = workerOf({ observe: (step) => { if (step === 'activity-released') released += 1; } });
    try {
      assert.equal(made.indexer.acquire(), true);
      assert.equal((await made.pass(EVERY)).complete, true);
      const whole = await facts(h);
      assert.equal(whole.facts.Indexes, 'the conversation of every session · the activity of every session');
      assert.equal(whole.facts.Indexed, `7 of 7 session files in full · ${size(text[EVERY])} of text counted for this setting`);
      assert.equal(whole.facts.Waiting, 'nothing');
      // The account now leaves all activity out; the worker has not begun a pass under that.
      saved(NONE);
      const told = await facts(h);
      assert.equal(told.facts.Indexes, 'the conversation of every session · no activity · the worker\'s last pass began under "every session"');
      assert.equal(told.facts.Indexed, `7 of 7 session files in full · ${size(text[NONE])} of text counted for this setting`);
      assert.equal(told.facts.Waiting, 'activity of 7 session files to remove');
      assert.equal(told.wide[0], title('on · global', WIDE));
      // The worker removes the activity of one file and is stopped.
      assert.equal((await made.indexer.pass(NONE, { stopped: () => released > 0 })).complete, false);
      assert.equal(released, 1);
      const removing = await facts(h);
      assert.equal(removing.facts.Indexes, 'the conversation of every session · no activity');
      assert.equal(removing.facts.Waiting, 'activity of 6 session files to remove');
      // The settings pane's row says the same, and its description what is left.
      const { showing } = await h.settings();
      h.keys('\x1b[B');
      const drawn = h.settingsPane().render(WIDE).map(line => line.trimEnd());
      assert.ok(drawn.includes('▌  ✎  Activity indexed  ·        none · global  activity to remove: 6 session files'), drawn.join('\n'));
      assert.ok(drawn.join(' ').includes('The activity of 6 session files is still to be removed. The conversation of every session is always indexed.'));
      await h.close(showing);
      assert.equal((await made.pass(NONE)).complete, true);
      assert.equal((await facts(h)).facts.Waiting, 'nothing');
      // Back to the default: the activity of the three main sessions is to be added, by reading them again.
      saved(MAIN);
      const mains = files.filter(file => file.origin === 'main');
      const adding = await facts(h);
      assert.equal(adding.facts.Indexes, 'the conversation of every session · the activity of main sessions · the worker\'s last pass began under "none"');
      assert.equal(adding.facts.Waiting, `activity of 3 session files to add (${size(sum(mains.map(sizeOf)))} to read again)`);
      let settled = 0;
      const second = workerOf({ observe: (step) => { if (step === 'settled') settled += 1; }, holder: 'worker-two' });
      second.close();
      assert.equal((await made.indexer.pass(MAIN, { stopped: () => true })).complete, false);
      const added = await facts(h);
      assert.equal(added.facts.Waiting, `activity of 2 session files to add (${size(sum(mains.slice(1).map(sizeOf)))} to read again)`);
      assert.equal(added.facts.Indexed, `7 of 7 session files in full · ${size(text[MAIN])} of text counted for this setting`);
      assert.equal(settled, 0);
    } finally {
      made.close();
    }
  });
});

test('a failure: a pass that failed, after which nobody holds the lease; a file\'s failure under the worker that goes on; a failure of an earlier worker is past', async () => {
  await withScratch(async (scratch) => {
    const { h, worker, workerOf } = fixture(scratch, 2, 1, 10);
    let failing = true, sleeps = 0, release = () => {}, arrived = () => {};
    const held = [new Promise(resolve => { release = resolve; })];
    let waiting = new Promise(resolve => { arrived = resolve; });
    const made = workerOf({ observe: () => { if (failing) throw new Error('the pass failed\nwith a second line'); } });
    try {
      // The real loop: its first pass fails, it records that, gives the lease up and waits for its next try.
      const running = made.indexer.run({ setting: () => MAIN, stopped: () => sleeps >= 2,
        sleep: async () => { sleeps += 1; arrived(); await held[sleeps - 1]; } });
      await waiting;
      const failedAt = made.index.catalogue.failure().at;
      h.state.half = { ...h.state.half, worker: process.pid };
      const failed = await facts(h);
      assert.equal(failed.wide[0], title('attention', WIDE));
      assert.equal(failed.narrow[0], title('attention', NARROW));
      assert.equal(failed.facts.Error, `failed ${Math.floor((worker.time + LATER_MILLISECONDS - failedAt) / 1000)}s ago: Error: the pass failed with a second line`);
      assert.equal(failed.facts.Worker, `no worker holds the lease · this session's worker (pid ${process.pid}) has not taken it`);
      assert.equal(Object.keys(failed.facts)[0], 'Error', 'the error is the first fact');
      // It tries again and does not fail: it holds the lease anew, and the failure it recorded before is past.
      failing = false;
      waiting = new Promise(resolve => { arrived = resolve; });
      held.push(new Promise(() => {}));
      release();
      await waiting;
      assert.ok(made.index.catalogue.failure() !== null && made.index.catalogue.lease().acquired > failedAt);
      const again = await facts(h);
      assert.equal(again.facts.Error, undefined);
      assert.equal(again.wide[0], title('on · global', WIDE));
      assert.equal(again.facts.Indexed.startsWith('3 of 3 session files in full · '), true);
      assert.ok(running instanceof Promise);
    } finally {
      made.close();
    }
  });
  await withScratch(async (scratch) => {
    // Git cannot say the project of one directory: the worker records it and indexes on.
    const { h, worker, workerOf } = fixture(scratch, 2, 1, 10);
    const made = workerOf({ resolveProject: () => { throw new Error('git could not say'); } });
    try {
      assert.equal(made.indexer.acquire(), true);
      assert.equal((await made.pass(MAIN)).complete, true);
      const failure = made.index.catalogue.failure();
      assert.ok(failure !== null && failure.at >= made.index.catalogue.lease().acquired);
      const shown = await facts(h);
      assert.ok(worker.time + LATER_MILLISECONDS - failure.at >= 60_000 && worker.time + LATER_MILLISECONDS - failure.at < 120_000);
      assert.equal(shown.facts.Error, 'failed 1m ago: Error: git could not say');
      assert.equal(shown.facts.Indexed.startsWith('3 of 3 session files in full · '), true, 'the files are indexed all the same');
      assert.equal(shown.facts.Worker.startsWith(`this session's worker holds the lease (pid ${process.pid}) · `), true);
      assert.equal(shown.wide[0], title('attention', WIDE));
    } finally {
      made.close();
    }
  });
});

test('a worker of this session that ended by itself is the first fact, with whether another is started; with a recorded failure there are two', async () => {
  await withScratch(async (scratch) => {
    const { h, workerOf } = fixture(scratch, 1, 1, 5);
    for (const again of [true, false]) {
      h.state.half = { offered: true, setting: MAIN, worker: null, ended: { said: 'RootNotPrivate: the session index\'s directory is not private: /somewhere', again } };
      const shown = await facts(h);
      assert.deepEqual(Object.entries(shown.facts)[0], ['Error', `this session's worker ended: RootNotPrivate: the session index's directory is not private: /somewhere · ${
        again ? 'it is started again when the settings are next read' : 'it is not started again in this session'}`]);
      assert.equal(shown.facts.Worker, 'this session runs no worker');
      assert.equal(shown.wide[0], title('attention', WIDE));
    }
    // A worker that runs again: the end of the one before it is past.
    h.state.half = { ...h.state.half, worker: process.pid };
    assert.equal((await facts(h)).facts.Error, undefined);
    // Both sources of an error at once, made through the catalogue's own methods: no worker can be held so.
    const made = workerOf({});
    try {
      assert.equal(made.indexer.acquire(), true);
      made.index.catalogue.holding('worker-one', () => made.index.catalogue.setFailure({ at: DAY, text: 'Error: a\u001b[31m coloured\u0007 failure' }));
      made.indexer.release();
      h.state.half = { ...h.state.half, worker: null };
      const both = await facts(h);
      assert.equal(both.facts.Error.startsWith('this session\'s worker ended: '), true);
      assert.equal(both.facts['Error#2'], 'failed 8s ago: Error: a [31m coloured failure', 'control characters of a recorded text are blanks');
    } finally {
      made.close();
    }
  });
});

test('a reading that is late or fails stands in place of the facts, in both panes; the pane waits for its reading up to the bound, and the reading\'s process is ended there', async () => {
  await withScratch(async (scratch) => {
    const { corpus, cwd, h: first, workerOf } = fixture(scratch, 1, 1, 5);
    const made = workerOf({});
    assert.equal(made.indexer.acquire(), true);
    await made.pass(MAIN);
    made.close();
    // What the panes ask for: the reading's own thread, the production bound, and the host's clock.
    await first.status();
    assert.equal(first.readings.length, 1);
    const { asked, thread, bound, clock, signal } = first.readings[0];
    assert.deepEqual(asked, { root: first.root, setting: MAIN, agentDirectory: first.agentDir, meaning: true });
    assert.equal(thread, PANE_THREAD);
    assert.equal(bound, PANE_READ_BOUND_MILLISECONDS);
    assert.equal(PANE_READ_BOUND_MILLISECONDS, 2_000);
    assert.equal(clock, WALL_CLOCK, 'the clock of a session is the host\'s');
    assert.ok(signal instanceof AbortSignal);
    // A reading whose thread stands still, asked as the panes ask it but by a clock that the test moves: the
    // pane is not shown while the bound has not come, however long that is, and when it comes the pane says so.
    const moved = movedClock();
    const slow = harness({ agentDir: corpus.agentDirectory, cwd, index: (asked, signal) => readInProcess({ asked, thread: SLOW_THREAD, bound: PANE_READ_BOUND_MILLISECONDS, clock: moved.clock, signal }) });
    const opening = slow.open('');
    await settled('the reading\'s process to run, with its bound set', () => moved.come !== null && children() === NO_READING + 1);
    assert.deepEqual(moved.set, [PANE_READ_BOUND_MILLISECONDS]);
    assert.equal(slow.panes.at(-1).component, null, 'just before the bound the pane still waits for its reading');
    moved.come();
    const { showing, pane } = await opening;
    const late = factsOf(pane.render(WIDE).map(line => line.trimEnd()));
    assert.deepEqual(late, {
      State: 'on (global setting) · session_recall is offered from the end of this session\'s next turn',
      Indexes: 'the conversation of every session · the activity of main sessions',
      Worker: 'this session runs no worker',
      Index: `not read in time · the catalogue gave nothing within 2 s · ${slow.root}`,
    });
    const unspaced = text => text.replace(/\s+/g, '');
    assert.equal(unspaced(factsOf(pane.render(NARROW).map(line => line.trimEnd())).Index), unspaced(late.Index));
    pane.handleInput('\x1b');
    await ended(showing, 'the command of the status pane ends when the pane is closed');
    await settled('the process of the reading that was ended at the bound is gone', () => children() === NO_READING);
    // The settings pane the same.
    const settings = slow.open('settings');
    await settled('the second reading\'s process to run, with its bound set', () => moved.set.length === 2 && moved.come !== null && children() === NO_READING + 1);
    assert.equal(slow.panes.length, 1, 'just before the bound the settings pane is not shown');
    moved.come();
    const shownSettings = await settings;
    slow.keys('\t', '\t', '\x1b[B');
    assert.ok(slow.settingsPane().render(WIDE).some(line => line.trimEnd().endsWith('main sessions · default  index not read in time')));
    assert.ok(slow.settingsPane().render(WIDE).map(line => line.trim()).join(' ').includes('On this host the text of each value is not read in time. A change is carried out'));
    await slow.act('\r');
    assert.deepEqual(slow.selections.at(-1), { title: 'Activity indexed · not read in time', options: ['main sessions (default)', 'every session', 'none'] });
    await slow.close(shownSettings.showing);
    await settled('the process of the settings pane\'s reading is gone too', () => children() === NO_READING);
    // A catalogue of another form is refused by the reader, and the pane says what the reader said.
    const failing = harness({ agentDir: corpus.agentDirectory, cwd, index: async () => ({ kind: 'failed', reason: 'the session index\'s catalogue has format 9' }) });
    const failed = await facts(failing);
    assert.equal(failed.facts.Index, `could not be read · the session index's catalogue has format 9 · ${failing.root}`);
    assert.equal(failed.facts.Indexed, undefined);
  });
});

test('the reading\'s own process reads what the reader reads, of a catalogue that a worker keeps open, and is gone afterwards', async () => {
  await withScratch(async (scratch) => {
    const { h, workerOf } = fixture(scratch, 2, 2, 20);
    const made = workerOf({});
    try {
      assert.equal(made.indexer.acquire(), true);
      await made.pass(MAIN);
      const outcome = await inOwnProcess({ root: h.root, setting: EVERY, agentDirectory: h.agentDir, meaning: true }, new AbortController().signal);
      assert.equal(outcome.kind, 'answered');
      const { at: _at, leaseExpired: _expired, ...read } = outcome.answer.reading;
      const { at: _other, leaseExpired: _stale, ...direct } = (await readPane({ root: h.root, setting: EVERY, agentDirectory: h.agentDir, meaning: true }, { now: () => 0 }, readMeaning)).reading;
      assert.deepEqual(direct.meaning.state.service, false, 'the process read the state of the search by meaning too');
      assert.deepEqual(read, direct);
      assert.equal(read.files, 4);
      assert.equal(read.progress.activityMissing.files, 2, 'under the asked setting the two subagents\' sessions lack their activity');
      await settled('the process of the reading is gone', () => children() === NO_READING);
      // A reading whose asker gives up is ended with its process.
      const abort = new AbortController();
      const cancelled = inProcess({ root: h.root, setting: MAIN, agentDirectory: h.agentDir, meaning: true }, SLOW_THREAD, PANE_READ_BOUND_MILLISECONDS, movedClock().clock, abort.signal);
      abort.abort();
      assert.deepEqual(await cancelled, { kind: 'failed', reason: 'the call was cancelled' });
      await settled('the process of the cancelled reading is gone', () => children() === NO_READING);
    } finally {
      made.close();
    }
  });
});

test('the command given again closes the pane, also while its reading runs; a session\'s end closes it; nothing stays subscribed', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch, 1, 0, 3);
    const cwd = join(scratch, 'project');
    mkdirSync(cwd);
    writeFileSync(join(corpus.agentDirectory, SWITCH_FILE), ON);
    let answer = () => {};
    const signals = [];
    const h = harness({ agentDir: corpus.agentDirectory, cwd, index: (_asked, signal) => { signals.push(signal); return new Promise(resolve => { answer = () => resolve({ kind: 'answered', answer: { kind: 'none' } }); }); } });
    assert.deepEqual(h.subscriptions(), [], 'registering subscribes to nothing');
    assert.deepEqual([...new Set(h.used)].sort(), ['events', 'registerCommand']);
    // Status: given again while its reading runs.
    const first = h.command('');
    await new Promise(resolve => setImmediate(resolve));
    assert.deepEqual(h.subscriptions(), [['session_shutdown', 1], ['session_start', 1]]);
    await h.command('');
    answer();
    await ended(first, 'the command whose pane was closed while it read ends');
    assert.equal(h.panes.at(-1).closed, true);
    assert.equal(h.panes.at(-1).component, null, 'the pane that was closed before its reading came was never shown');
    assert.equal(signals.at(-1).aborted, true, 'the reading of a pane that closed is given up');
    assert.deepEqual(h.subscriptions(), []);
    // Status: open, then the command again; open, then the session's end; open, then a new session.
    for (const close of [() => h.command(''), () => h.emit('session_shutdown'), () => h.emit('session_start'), null]) {
      const opening = h.open('');
      await new Promise(resolve => setImmediate(resolve));
      answer();
      const { showing, pane } = await opening;
      assert.notEqual(pane, null);
      if (close === null) pane.handleInput('\x1b'); else await close();
      await ended(showing, 'the command of a pane that was closed ends');
      assert.deepEqual(h.subscriptions(), []);
    }
    // Settings: given again while its reading runs, the pane is not shown.
    const panesBefore = h.panes.length;
    const settings = h.command('settings');
    await new Promise(resolve => setImmediate(resolve));
    assert.deepEqual(h.subscriptions(), [['session_shutdown', 1], ['session_start', 1], ['session_tree', 1]]);
    await h.command('settings');
    assert.equal(signals.at(-1).aborted, true);
    answer();
    await ended(settings, 'the command whose settings pane was given up ends');
    assert.equal(h.panes.length, panesBefore);
    assert.deepEqual(h.subscriptions(), []);
    for (const close of [() => h.command('settings'), () => h.emit('session_shutdown'), () => h.emit('session_start'), () => h.emit('session_tree'), null]) {
      const opening = h.open('settings');
      await new Promise(resolve => setImmediate(resolve));
      answer();
      const { showing, pane } = await opening;
      assert.notEqual(pane, null);
      if (close === null) pane.handleInput('\x1b'); else await close();
      await ended(showing, 'the command of a settings pane that was closed ends');
      assert.equal(h.panes.at(-1).closed, true);
      assert.deepEqual(h.subscriptions(), []);
    }
    assert.deepEqual(h.notices, []);
  });
});

test('a switch that cannot be read is the command\'s failure, said once, and the command given again is not held by it', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch, 1, 0, 3);
    const cwd = join(scratch, 'project');
    mkdirSync(cwd);
    writeFileSync(join(corpus.agentDirectory, SWITCH_FILE), '{');
    const h = harness({ agentDir: corpus.agentDirectory, cwd });
    for (const args of ['', 'settings', '', 'settings']) {
      const before = h.notices.length;
      await ended(h.command(args), 'the command ends');
      assert.equal(h.notices.length, before + 1);
      assert.equal(h.notices.at(-1).level, 'error');
      assert.match(h.notices.at(-1).message, /^Session index: Invalid toggle defaults in .*session-index\.json/);
      assert.deepEqual(h.subscriptions(), []);
    }
    assert.equal(h.panes.every(pane => pane.closed), true);
    await h.command('', { ...h.ctx, mode: 'print', hasUI: false });
    assert.match(h.written.at(-1), /^Session index: Invalid toggle defaults in /);
  });
});

test('outside the terminal interface both commands give their rows as text: a notification where pi delivers one, the process output where it does not', async () => {
  await withScratch(async (scratch) => {
    const { files, h, workerOf } = fixture(scratch, 2, 1, 10);
    const made = workerOf({});
    try {
      assert.equal(made.indexer.acquire(), true);
      await made.pass(MAIN);
      const text = textOf(files);
      const status = ['Session index: on · global', 'State: on (global setting) · session_recall is offered',
        'Indexes: the conversation of every session · the activity of main sessions', `Indexed: 3 of 3 session files in full · ${size(text[MAIN])} of text counted for this setting`, 'Waiting: nothing'];
      const settings = ['Session index settings', 'Session index: on (global); session inherit; project inherit; global on',
        'Activity indexed: main sessions (default); session closed (One index for the whole account: set it on the global tab.); project closed (One index for the whole account: set it on the global tab.); global inherit',
        'Values of Activity indexed:', `- main sessions (default) · ${size(text[MAIN])} of text`, `- every session · ${size(text[EVERY])} of text`, `- none · ${size(text[NONE])} of text`];
      for (const context of [{ ...h.ctx, mode: 'print', hasUI: false }, { ...h.ctx, mode: 'json', hasUI: false }, { ...h.ctx, mode: 'tui', hasUI: false }]) {
        const before = h.written.length;
        await h.command('', context); await h.command('status', context); await h.command(' Settings ', context); await h.command('on', context);
        const [first, second, third, usage] = h.written.slice(before);
        assert.deepEqual(first.split('\n').slice(0, 5), status);
        assert.equal(first.endsWith('\n'), true);
        assert.equal(second, first);
        assert.deepEqual(third.trimEnd().split('\n'), settings);
        assert.equal(usage, 'Usage: /session-index [status|settings]\n');
      }
      const rpc = { ...h.ctx, mode: 'rpc', hasUI: true };
      const written = h.written.length;
      await h.command('', rpc); await h.command('settings', rpc); await h.command('nothing', rpc);
      assert.deepEqual(h.notices.slice(-3).map(notice => notice.level), ['info', 'info', 'warning']);
      assert.deepEqual(h.notices.at(-3).message.split('\n').slice(0, 5), status);
      assert.deepEqual(h.notices.at(-2).message.split('\n'), settings);
      assert.equal(h.written.length, written);
      assert.equal(h.panes.length, 0, 'no pane was opened');
      assert.equal(h.state.reconciled, 0);
      // Under the user's home the index's directory is shown from the home on.
      const homed = harness({ agentDir: h.agentDir, cwd: h.cwd, home: scratch });
      await homed.command('', { ...homed.ctx, mode: 'print', hasUI: false });
      assert.match(homed.written.at(-1).split('\n').at(-2), /^Index: ~\/agent\/session-index · [0-9.]+ [KM]iB on disk$/);
    } finally {
      made.close();
    }
  });
});

test('the entry of the /pony overview: what the session holds, without a look at a file or at the index', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch, 1, 0, 3);
    const cwd = join(scratch, 'project');
    mkdirSync(cwd);
    writeFileSync(join(corpus.agentDirectory, SWITCH_FILE), '{');
    const h = harness({ agentDir: corpus.agentDirectory, cwd, index: () => { throw new Error('the index was read'); } });
    const [entry] = collectPonyEntries(h.scripted.events);
    assert.deepEqual({ id: entry.id, title: entry.title, glyph: entry.glyph, actions: entry.actions }, { id: COMMAND, title: 'Session index', glyph: '🗂️',
      actions: [{ key: 'enter', label: 'status', command: 'session-index' }, { key: 's', label: 'settings', command: 'session-index settings' }] });
    assert.deepEqual(entry.summary(h.ctx), { state: { text: 'off · default', state: 'settled' },
      facts: [[{ label: 'State', value: [{ text: 'off (default setting)', state: 'settled' }, { text: 'no tool, no worker' }] }]] });
    h.state.found = { on: true, source: 'project' };
    h.state.half = { offered: true, setting: EVERY, worker: 4242, ended: null };
    assert.deepEqual(entry.summary(h.ctx), { state: { text: 'on · project', state: 'ok' }, facts: [[
      { label: 'State', value: [{ text: 'on (project setting)', state: 'ok' }, { text: 'session_recall is offered' }] },
      { label: 'Indexes', value: [{ text: 'the conversation of every session' }, { text: 'the activity of every session' }] },
      { label: 'Worker', value: [{ text: 'this session\'s worker runs (pid 4242)' }] }]] });
    h.state.half = { offered: true, setting: MAIN, worker: null, ended: { said: 'it ended with code 1', again: false } };
    const stopped = entry.summary(h.ctx);
    assert.deepEqual(stopped.state, { text: 'attention', state: 'attention' });
    assert.deepEqual(stopped.facts[0][2], { label: 'Worker', value: [{ text: 'this session\'s worker ended: it ended with code 1', state: 'error' }] });
    assert.deepEqual(h.asked, []);
    assert.deepEqual(h.notices, []);
  });
});

test('a file whose last line is not finished: its text is counted and shown, it is not read in full, and no file is said to be read to its end', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const cwd = join(scratch, 'project');
    mkdirSync(cwd);
    writeFileSync(join(corpus.agentDirectory, SWITCH_FILE), ON);
    const { worker, reader } = clocks();
    const h = harness({ agentDir: corpus.agentDirectory, cwd, clock: reader });
    h.state.half = { offered: true, setting: MAIN, worker: process.pid, ended: null };
    // A header, a whole prompt, and a line that Pi is still writing.
    const unfinished = { path: corpus.mainPath('--project--', 'unfinished'), origin: 'main' };
    const tail = lineOf(user(2, 'a prompt whose line has no end yet')).slice(0, -1);
    const whole = [header('unfinished', scratch), user(1, 'the harbour light, in a line that is whole')].map(lineOf).join('');
    writeFileSync(unfinished.path, whole + tail);
    const made = bench({ root: h.root, agentDirectory: corpus.agentDirectory, clock: worker });
    try {
      assert.equal(made.indexer.acquire(), true);
      assert.equal((await made.pass(MAIN)).complete, true);
      // By other code than the index's: the text of the file up to its last whole line.
      const counted = textOf([{ ...unfinished, upTo: Buffer.byteLength(whole) }]);
      assert.equal(counted[NONE], Buffer.byteLength('the harbour light, in a line that is whole'));
      const one = await facts(h);
      assert.equal(one.facts.Indexed, `0 of 1 session file in full · ${size(counted[MAIN])} of text counted for this setting`);
      assert.equal(one.facts.Waiting, `1 session file · ${size(Buffer.byteLength(tail))} of session files to read`);
      assert.equal(one.facts.Worker, `this session's worker holds the lease (pid ${process.pid}) · indexing · lease renewed 2s ago`);
      for (const drawn of [one.wide, one.narrow]) assert.equal(/read to (its|their) end/.test(drawn.join(' ')), false);
      const list = async () => {
        const { showing } = await h.settings();
        h.keys('\t', '\t', '\x1b[B');
        await h.act('\r');
        await h.close(showing);
        return h.selections.at(-1);
      };
      assert.deepEqual(await list(), { title: 'Activity indexed · text counted in 1 session file; 1 of 1 has more to read',
        options: [`main sessions (default) · ${size(counted[MAIN])} of text`, `every session · ${size(counted[EVERY])} of text`, `none · ${size(counted[NONE])} of text`] });
      // A second file, read in full: both have text in the figures, one has more to read.
      const second = { path: corpus.subagentPath('unfinished', 'agent', 'whole'), origin: 'subagent' };
      write(second.path, [header('whole', scratch), ...entries(new Random(3), 1, 12)]);
      assert.equal((await made.pass(MAIN)).complete, true);
      const both = textOf([{ ...unfinished, upTo: Buffer.byteLength(whole) }, second]);
      assert.ok(both[EVERY] > both[MAIN] && both[MAIN] > counted[MAIN]);
      assert.equal((await facts(h)).facts.Indexed, `1 of 2 session files in full · ${size(both[MAIN])} of text counted for this setting`);
      assert.deepEqual(await list(), { title: 'Activity indexed · text counted in 2 session files; 1 of 2 has more to read',
        options: [`main sessions (default) · ${size(both[MAIN])} of text`, `every session · ${size(both[EVERY])} of text`, `none · ${size(both[NONE])} of text`] });
    } finally {
      made.close();
    }
  });
});

test('a catalogue\'s file that a worker made and was kept from writing, in the mode of its write-ahead log: no catalogue yet, and nothing is put beside it', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch, 1, 0, 3);
    const cwd = join(scratch, 'project');
    mkdirSync(cwd);
    writeFileSync(join(corpus.agentDirectory, SWITCH_FILE), ON);
    const h = harness({ agentDir: corpus.agentDirectory, cwd });
    // What a worker does to a new root before its first transaction, and then no more.
    mkdirSync(h.root, { mode: 0o700 });
    const interrupted = new DatabaseSync(join(h.root, 'catalogue.sqlite'));
    interrupted.exec('PRAGMA journal_mode = WAL; PRAGMA synchronous = NORMAL;');
    interrupted.close();
    assert.deepEqual(readdirSync(h.root), ['catalogue.sqlite']);
    assert.ok(statSync(join(h.root, 'catalogue.sqlite')).size > 0, 'the file has the engine\'s header, which names the mode');
    const before = listing(scratch);
    assert.equal((await facts(h)).facts.Index, `${h.root} · no catalogue yet: nothing is indexed`);
    assert.deepEqual(listing(scratch), before, 'the status pane made nothing');
    const { showing } = await h.settings();
    h.keys('\t', '\t', '\x1b[B');
    await h.act('\r');
    assert.deepEqual(h.selections.at(-1), { title: 'Activity indexed · not measured yet', options: ['main sessions (default)', 'every session', 'none'] });
    await h.close(showing);
    assert.deepEqual(listing(scratch), before, 'the settings pane made nothing');
    assert.equal(h.asked.length, 2);
    // A worker that comes later makes the catalogue of that file, and then the pane reads it.
    const made = holdingBench({ root: h.root, agentDirectory: corpus.agentDirectory });
    try {
      await made.pass(MAIN);
      assert.equal((await facts(h)).facts.Indexed.startsWith('1 of 1 session file in full · '), true);
    } finally {
      made.close();
    }
  });
});

test('the account\'s file of the setting is faulty and the session has not been offered the tool: the pane does not promise that it will be', async () => {
  await withScratch(async (scratch) => {
    const { corpus } = corpusOf(scratch, 1, 0, 3);
    const cwd = join(scratch, 'project');
    mkdirSync(cwd);
    writeFileSync(join(corpus.agentDirectory, SWITCH_FILE), ON);
    writeFileSync(join(corpus.agentDirectory, INDEXED_FILE), '[]');
    const h = harness({ agentDir: corpus.agentDirectory, cwd });
    const reason = `Invalid session index setting in ${join(corpus.agentDirectory, INDEXED_FILE)}: Error: Expected an object`;
    const shown = await facts(h);
    assert.equal(shown.facts.State, `on (global setting) · session_recall is not offered: while ${INDEXED_FILE} is faulty this session keeps its tool and its worker as they are`);
    assert.equal(shown.facts.Indexes, `the conversation of every session · the activity of main sessions · ${INDEXED_FILE} is faulty: ${reason}`);
    assert.equal(shown.wide[0], title('attention', WIDE));
    // A session that was offered the tool before the file became faulty keeps it, and the pane says that it has it.
    h.state.half = { ...h.state.half, offered: true, setting: EVERY };
    const kept = await facts(h);
    assert.equal(kept.facts.State, 'on (global setting) · session_recall is offered');
    assert.equal(kept.facts.Indexes, `the conversation of every session · the activity of every session · ${INDEXED_FILE} is faulty: ${reason}`);
    assert.deepEqual(h.asked.at(-1), { root: h.root, setting: EVERY, agentDirectory: h.agentDir, meaning: true }, 'what waits is asked under the value this session last gave its worker');
    // With the file in order the promise stands: the session follows at the end of its next turn.
    rmSync(join(corpus.agentDirectory, INDEXED_FILE));
    h.state.half = { ...h.state.half, offered: false, setting: MAIN };
    assert.equal((await facts(h)).facts.State, 'on (global setting) · session_recall is offered from the end of this session\'s next turn');
  });
});
