// The Historian's pane in a session of the extension: the tab that each command opens it on, what the journal command
// gives where there is no pane, that the pane follows the journal, and that reading a journal creates none. The badge,
// which opens the pane on its Status tab, is in status-view.test.mjs.
import assert from 'node:assert/strict';
import test from 'node:test';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { REFRESH_MS } from '../src/pane.ts';
import { extensionFixture, extensionIn } from './pane-fixtures.mjs';
import { journalDirectory, journalIn } from './recall-fixtures.mjs';

const ESCAPE = '\x1b', TAB = '\t';
/** The first fact of the Status tab in a session that the Historian is off for. */
const STATE_OFF = '  State      off (global setting) · not capturing this session';
/** A session in a project whose journal an earlier session wrote two episodes into. */
async function recorded(t) {
  const seeded = {};
  const f = await extensionIn(t, ({ agentDir, cwd }) => {
    seeded.directory = journalDirectory(agentDir, cwd);
    seeded.journal = journalIn(t, seeded.directory, resolveProject(cwd));
    seeded.journal.begin('an-earlier-session', 'Gateway restart', ['The HTTPServer was restarted at noon']);
    seeded.journal.begin('an-earlier-session', 'Disk pressure', ['The disk of the build host filled up overnight']);
  });
  return { ...f, ...seeded };
}
/** The pane that a call opened last, as its lines without blanks at their ends. */
const paneOf = ui => ui.panels.at(-1).component;
const lines = (ui, width) => paneOf(ui).render(width).map(line => line.trimEnd());
const titles = frame => frame.filter(line => /^[▌ ] \S.* {2}ongoing {2}/.test(line)).map(line => line.slice(2).split(/ {2,}/)[0]);

test('the journal command opens the pane on the Journal tab and the status command on the Status tab; tab leads from each to the other', async t => {
  const f = await recorded(t);
  const showing = f.command.handler('journal', f.ctxB);
  await new Promise(setImmediate);
  assert.equal(f.commandUI.panels.length, 1);
  assert.deepEqual(f.commandUI.notices, [], 'the terminal interface shows the pane and prints nothing');
  const journal = lines(f.commandUI, 100);
  assert.match(journal[0], /^── Historian {3}Status {3}Journal {2}─+ off · global ──$/);
  assert.deepEqual(titles(journal), ['Disk pressure', 'Gateway restart'], 'the episodes of the project, the newest first');
  assert.equal(journal.at(-1), '↑↓ select  ⏎ read  s this session  tab status  esc close');
  // The episodes are of another session than this one.
  assert.ok(journal.includes('  Revision 1 · ongoing · just now · session an-earli…'));
  paneOf(f.commandUI).handleInput(TAB);
  const status = lines(f.commandUI, 100);
  assert.equal(status[1], STATE_OFF);
  assert.equal(status.at(-1), '↑↓ scroll  d details  tab journal  esc close');
  paneOf(f.commandUI).handleInput(ESCAPE);
  await showing;

  for (const args of ['', 'status']) {
    const opened = f.command.handler(args, f.ctxB);
    await new Promise(setImmediate);
    assert.equal(lines(f.commandUI, 100)[1], STATE_OFF, `"/historian ${args}" opens on the Status tab`);
    paneOf(f.commandUI).handleInput(TAB);
    assert.deepEqual(titles(lines(f.commandUI, 100)), ['Disk pressure', 'Gateway restart']);
    paneOf(f.commandUI).handleInput(ESCAPE);
    await opened;
  }
});

test('where there is no pane the notification of the journal command is the newest episodes, a line each, and the path of the Markdown file', async t => {
  const f = await recorded(t);
  for (const mode of ['rpc', 'print']) {
    f.commandUI.notices.length = 0;
    await f.command.handler('journal', { ...f.ctxB, mode });
    assert.equal(f.commandUI.panels.length, 0);
    assert.equal(f.commandUI.notices.length, 1);
    const [{ message, level }] = f.commandUI.notices;
    assert.equal(level, 'info');
    const printed = message.split('\n');
    assert.equal(printed[0], 'Historian journal: 2 episodes, the newest first, a line each (recorded, status, kind, revisions, title):');
    assert.deepEqual(printed.slice(1, 3).map(line => line.replace(/^\S+/, 'RECORDED')), ['RECORDED  ongoing  experiment  1  Disk pressure', 'RECORDED  ongoing  experiment  1  Gateway restart']);
    assert.equal(printed[3], `Every revision, with its claims and evidence references: ${join(f.directory, 'journal.md')}`);
    assert.equal(printed.length, 4);
  }
  // So it is for a terminal interface without a screen.
  f.commandUI.notices.length = 0;
  await f.command.handler('journal', { ...f.ctxB, hasUI: false });
  assert.equal(f.commandUI.notices[0].message.split('\n').length, 4);
});

test('the pane that the command opens follows the journal at the production interval, and stops when it is closed', async t => {
  t.mock.timers.enable({ apis: ['setInterval'] });
  const f = await recorded(t);
  const showing = f.command.handler('journal', f.ctxB);
  await new Promise(setImmediate);
  assert.equal(titles(lines(f.commandUI, 100)).length, 2);
  f.commandUI.renders = 0;
  t.mock.timers.tick(REFRESH_MS);
  assert.equal(f.commandUI.renders, 0, 'an unchanged journal asks for no frame');
  // Another session of the project records an episode.
  f.journal.begin('another-session', 'Certificate renewal', ['The certificate of the gateway was renewed']);
  t.mock.timers.tick(REFRESH_MS - 1);
  assert.equal(f.commandUI.renders, 0);
  t.mock.timers.tick(1);
  assert.equal(f.commandUI.renders, 1);
  assert.deepEqual(titles(lines(f.commandUI, 100)), ['Certificate renewal', 'Disk pressure', 'Gateway restart']);
  paneOf(f.commandUI).handleInput(ESCAPE);
  await showing;
  f.commandUI.renders = 0;
  f.journal.begin('another-session', 'One more episode', ['A claim']);
  t.mock.timers.tick(10 * REFRESH_MS);
  assert.equal(f.commandUI.renders, 0, 'a closed pane looks no more');
});

test('the journal command gives a project that has no journal none, in the terminal interface and outside it', async t => {
  const f = await extensionFixture(t);
  const database = join(journalDirectory(f.agentDir, f.cwd), 'journal.sqlite');
  assert.equal(existsSync(database), false, 'the Historian is off and the project has no journal');
  for (const mode of ['rpc', 'print']) {
    f.commandUI.notices.length = 0;
    await f.command.handler('journal', { ...f.ctxB, mode });
    assert.deepEqual(f.commandUI.notices, [{ message: 'No journal for this project yet. /historian on starts recording.', level: 'info' }]);
    assert.equal(existsSync(database), false, `${mode}: reading a journal creates none`);
  }
  const showing = f.command.handler('journal', f.ctxB);
  await new Promise(setImmediate);
  assert.equal(lines(f.commandUI, 100)[1], '  No journal for this project yet. /historian on starts recording.');
  paneOf(f.commandUI).handleInput(ESCAPE);
  await showing;
  assert.equal(existsSync(database), false, 'tui: reading a journal creates none');
});
