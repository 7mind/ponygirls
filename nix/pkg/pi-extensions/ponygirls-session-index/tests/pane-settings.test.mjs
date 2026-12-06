// The settings pane /session-index settings: the switch in its three scopes with the project's rule, the account's
// setting `Activity indexed` with its file, a link and a faulty file, the closed row, and that every save is
// followed by the one function that carries a change out.
import assert from 'node:assert/strict';
import { execFile, execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { ACCOUNT_ONLY } from '../src/pane-settings.ts';
import { readIndex } from '../src/pane-reading.ts';
import { INDEXED_FILE, SETTINGS_FILE_MAX_BYTES, SWITCH_ENTRY, SWITCH_FILE, indexedPlace, indexedSetting, savedIndexedSetting, writeIndexedSetting } from '../src/settings.ts';
import { DEFAULT_SETTING, SETTINGS } from '../src/setting.ts';
import { holdingBench, withScratch } from './support.ts';
import { DAY, DOWN, ENTER, ESCAPE, INHERIT, NARROW, SAVE, SPACE, TAB, WIDE, corpusOf, ended, harness, listing } from './pane-support.mjs';

const MAIN = 'conversation-and-main-activity', EVERY = 'everything', NONE = 'conversation-only';
const CONFIG_DIRECTORY = '.pi';
const VERY_WIDE = 400;

function fixture(scratch, options = {}) {
  const { corpus } = corpusOf(scratch, 1, 0, 3);
  const cwd = join(scratch, 'project');
  mkdirSync(cwd);
  const h = harness({ agentDir: corpus.agentDirectory, cwd, ...options });
  return { h, agentDir: corpus.agentDirectory, cwd, projectFile: join(cwd, CONFIG_DIRECTORY, SWITCH_FILE), switchFile: join(corpus.agentDirectory, SWITCH_FILE), indexedFile: join(corpus.agentDirectory, INDEXED_FILE) };
}
const drawn = (h, width = WIDE) => h.settingsPane().render(width).map(line => line.trimEnd());
/** The two rows as the pane draws them, each as its cells: the marker of the selection apart. */
function rows(h, width = VERY_WIDE) {
  const lines = drawn(h, width);
  const cells = label => {
    const line = lines.find(candidate => candidate.includes(` ${label}  `));
    assert.notEqual(line, undefined, lines.join('\n'));
    const marked = /^(\[.\]|✎) +(.*)$/.exec(line.slice(1).trim());
    assert.notEqual(marked, null, line);
    const [name, here, effective, note] = marked[2].split(/ {2,}/);
    return { selected: line.startsWith('▌'), box: marked[1], name, here, effective, note: note === undefined ? '' : note };
  };
  return { switch: cells('Session index'), indexed: cells('Activity indexed') };
}
/** Everything under the rows, as one text: a description that is longer than a line is whole in it. */
const below = (h) => { const lines = drawn(h, WIDE); return lines.slice(lines.findIndex(line => /^─+$/.test(line)) + 1).join(' '); };
const tab = { session: [], project: [TAB], global: [TAB, TAB] };

test('the pane as it opens: two rows, three tabs, at 100 and 60 columns; the row of the setting is closed on the tabs session and project', async () => {
  await withScratch(async (scratch) => {
    const { h, indexedFile, switchFile } = fixture(scratch);
    const { showing } = await h.settings();
    assert.deepEqual(drawn(h).slice(0, 5), [
      '── Session index settings   session   project   global  ────────────────────────────────────────────',
      '      SETTING           HERE     EFFECTIVE',
      '▌ [ ] Session index     inherit  off · default',
      '   ✎  Activity indexed  ·        main sessions · default',
      '─'.repeat(WIDE)]);
    assert.deepEqual(drawn(h, NARROW).slice(0, 5), [
      '── Session index settings   session   project   global  ────',
      '      SETTING           HERE     EFFECTIVE',
      '▌ [ ] Session index     inherit  off · default',
      '   ✎  Activity indexed  ·        main sessions · default',
      '─'.repeat(NARROW)]);
    assert.equal(below(h), 'Offers the tool session_recall to this session: a search of the Pi sessions of this project or of every project of this account. ' +
      'While it is on in a running session, one Pi process of the account keeps the index of all session files, also those of sessions that have it off. ' +
      'Nothing leaves the host. A saved change applies to this session at once; other sessions follow at the end of their next turn. ' +
      'Applies to this session only. ↑↓ select  tab scope  space toggle  esc close');
    for (const line of drawn(h, NARROW)) assert.ok(line.length <= NARROW, line);
    // The row of the setting on the three tabs.
    h.keys(DOWN);
    const description = 'The conversation of every session is always indexed. This sets whose activity is indexed too: thinking, tool calls and tool results. ' +
      'On this host: main sessions (default) · not read: the session index is off in this session; every session · not read: the session index is off in this session; ' +
      'none · not read: the session index is off in this session. A change is carried out by the worker of the session that keeps the index.';
    for (const scope of ['session', 'project']) {
      assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: '·', effective: 'main sessions · default', note: '' }, scope);
      assert.equal(below(h), `${description} Now: main sessions (default) ${ACCOUNT_ONLY} ↑↓ select  tab scope  esc close`, scope);
      // No key stages anything on a closed row, and the value list is not opened.
      h.keys(ENTER, SPACE, INHERIT, 'e');
      assert.deepEqual(rows(h).indexed.here, '·');
      assert.equal(h.selections.length, 0);
      assert.equal(drawn(h).some(line => line.includes('unsaved')), false);
      h.keys(TAB);
    }
    assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: 'inherit', effective: 'main sessions · default', note: '' });
    assert.equal(below(h), `${description} Now: main sessions (default) Saved to ${indexedFile} ↑↓ select  tab scope  ⏎ edit  esc close`);
    h.keys('\x1b[A');
    assert.ok(below(h).includes(`Saved to ${switchFile}`));
    await h.close(showing);
    assert.equal(ACCOUNT_ONLY, 'One index for the whole account: set it on the global tab.');
    assert.equal(h.state.reconciled, 0, 'nothing was saved');
  });
});

test('the switch is saved in each scope in the form its place has, and inherit takes it back; each save is followed by the one function that carries it out, and by a new reading', async () => {
  await withScratch(async (scratch) => {
    const { h, projectFile, switchFile, agentDir } = fixture(scratch);
    const { showing } = await h.settings();
    const sessionId = h.manager.getSessionId();
    let saves = 0;
    const saved = async () => { await h.act(SAVE); saves += 1; assert.equal(h.state.reconciled, saves, 'reconciled once a save'); assert.ok(drawn(h).some(line => line.startsWith('Saved ')), drawn(h).join('\n')); };
    // session: an entry of the session.
    h.keys(SPACE);
    assert.deepEqual(rows(h).switch, { selected: true, box: '[x]', name: 'Session index', here: 'on •', effective: 'on · session', note: '' });
    assert.equal(h.entriesAppended.length, 0, 'staged, not saved');
    await saved();
    assert.deepEqual(h.entriesAppended.at(-1), { type: SWITCH_ENTRY, data: { version: 1, sessionId, enabled: true } });
    assert.deepEqual(rows(h).switch, { selected: true, box: '[x]', name: 'Session index', here: 'on', effective: 'on · session', note: '' });
    assert.equal(h.asked.length, 1, 'on now: the index was read after the save');
    h.keys(INHERIT);
    await saved();
    assert.deepEqual(h.entriesAppended.at(-1), { type: SWITCH_ENTRY, data: { version: 1, sessionId, enabled: null } });
    assert.deepEqual(rows(h).switch.effective, 'off · default');
    // project: the project's file.
    h.keys(TAB, SPACE);
    await saved();
    assert.equal(readFileSync(projectFile, 'utf8'), '{"version":1,"enabled":true}\n');
    assert.deepEqual(rows(h).switch, { selected: true, box: '[x]', name: 'Session index', here: 'on', effective: 'on · project', note: '' });
    h.keys(SPACE);
    await saved();
    assert.equal(readFileSync(projectFile, 'utf8'), '{"version":1,"enabled":false}\n');
    h.keys(INHERIT);
    await saved();
    assert.equal(readFileSync(projectFile, 'utf8'), '{"version":1}\n');
    assert.deepEqual(rows(h).switch.effective, 'off · default');
    // global: the account's file.
    h.keys(TAB, SPACE);
    await saved();
    assert.equal(readFileSync(switchFile, 'utf8'), '{"version":2,"enabled":true}\n');
    assert.deepEqual(rows(h).switch, { selected: true, box: '[x]', name: 'Session index', here: 'on', effective: 'on · global', note: '' });
    h.keys(INHERIT);
    await saved();
    assert.equal(readFileSync(switchFile, 'utf8'), '{"version":2}\n');
    assert.deepEqual(rows(h).switch, { selected: true, box: '[ ]', name: 'Session index', here: 'inherit', effective: 'off · default', note: '' });
    assert.equal(h.asked.length, 3, 'the index was read after each save that left the switch on, and after no other');
    await h.close(showing);
    assert.equal(existsSync(join(agentDir, INDEXED_FILE)), false);
    assert.deepEqual(h.notices, []);
  });
});

test('Activity indexed: the value list sets it, a save writes the account\'s file, inherit removes the file, and the switch and the setting are saved together', async () => {
  await withScratch(async (scratch) => {
    const { h, indexedFile, switchFile, agentDir } = fixture(scratch);
    const { showing } = await h.settings();
    h.keys(...tab.global, DOWN);
    const OFF_LINES = ['main sessions (default) · not read: the session index is off in this session', 'every session · not read: the session index is off in this session',
      'none · not read: the session index is off in this session'];
    for (const [choice, setting, words] of [[1, EVERY, 'every session'], [2, NONE, 'none'], [0, MAIN, 'main sessions']]) {
      h.state.choose = choice;
      await h.act(ENTER);
      assert.deepEqual(h.selections.at(-1), { title: 'Activity indexed', options: OFF_LINES });
      assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: `${words} •`, effective: `${words} · global`, note: '' });
      await h.act(SAVE);
      assert.equal(readFileSync(indexedFile, 'utf8'), `{"version":1,"indexed":"${setting}"}\n`);
      assert.equal(indexedSetting(agentDir), setting);
      assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: words, effective: `${words} · global`, note: '' });
    }
    assert.equal(h.state.reconciled, 3);
    // A list that is left without a choice stages nothing.
    h.state.choose = null;
    await h.act(ENTER);
    assert.equal(rows(h).indexed.here, 'main sessions');
    // Set back: the file is removed, and the default stands.
    h.keys(INHERIT);
    assert.equal(rows(h).indexed.here, 'inherit •');
    await h.act(SAVE);
    assert.equal(existsSync(indexedFile), false);
    assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: 'inherit', effective: 'main sessions · default', note: '' });
    // Both rows in one save of the global tab.
    h.state.choose = 1;
    await h.act(ENTER);
    h.keys('\x1b[A', SPACE);
    await h.act(SAVE);
    assert.equal(readFileSync(indexedFile, 'utf8'), '{"version":1,"indexed":"everything"}\n');
    assert.equal(readFileSync(switchFile, 'utf8'), '{"version":2,"enabled":true}\n');
    assert.equal(h.state.reconciled, 5);
    assert.deepEqual(h.asked.at(-1), { root: h.root, setting: EVERY }, 'the reading after the save asks under the saved value');
    await h.close(showing);
    assert.deepEqual(SETTINGS, [MAIN, EVERY, NONE]);
    assert.equal(DEFAULT_SETTING, MAIN);
  });
});

test('an untrusted project: its file is never opened, the project tab says why it is closed, and nothing is staged or saved there', async () => {
  await withScratch(async (scratch) => {
    const { h, cwd, projectFile } = fixture(scratch, { trusted: false });
    // A file that would be refused if it were looked at: a link to a file that is no JSON.
    mkdirSync(join(cwd, CONFIG_DIRECTORY));
    writeFileSync(join(scratch, 'elsewhere'), '{ not JSON');
    symlinkSync(join(scratch, 'elsewhere'), projectFile);
    const before = listing(scratch);
    const { showing } = await h.settings();
    h.keys(TAB);
    assert.ok(drawn(h).includes('Project settings require a trusted project.'), drawn(h).join('\n'));
    h.keys(SPACE, INHERIT, SAVE);
    assert.deepEqual(rows(h).switch, { selected: true, box: '[ ]', name: 'Session index', here: 'inherit', effective: 'off · default', note: '' });
    assert.ok(drawn(h).includes('Project settings require a trusted project.'));
    // The other tabs work as in any project.
    h.keys(TAB, SPACE);
    await h.act(SAVE);
    assert.deepEqual(rows(h).switch.effective, 'on · global');
    await h.close(showing);
    assert.equal(h.state.reconciled, 1);
    const { [`agent/${SWITCH_FILE}`]: written, ...after } = listing(scratch);
    assert.equal(written, '{"version":2,"enabled":true}\n');
    assert.deepEqual(after, before, 'the project\'s file and its target are as they were');
    // The text of a run without a terminal says the same.
    await h.command('settings', { ...h.ctx, mode: 'print', hasUI: false });
    assert.equal(h.written.at(-1).split('\n')[1], 'Session index: on (global); session inherit; project closed (Project settings require a trusted project.); global on');
    assert.deepEqual(h.notices, []);
  });
});

test('a trusted project whose file is a link is not the project\'s own: neither pane opens, and the reason is said; the status pane of another scope is not touched', async () => {
  await withScratch(async (scratch) => {
    const { h, cwd, projectFile } = fixture(scratch);
    mkdirSync(join(cwd, CONFIG_DIRECTORY));
    writeFileSync(join(scratch, 'elsewhere'), '{"version":1,"enabled":true}');
    symlinkSync(join(scratch, 'elsewhere'), projectFile);
    const before = listing(scratch);
    for (const args of ['settings', '']) {
      await ended(h.command(args), 'the command ends');
      assert.deepEqual(h.notices.at(-1), { message: `Session index: The project's file of the session index's switch must be a real file: ${projectFile}`, level: 'error' });
    }
    assert.equal(h.panes.every(pane => pane.closed && pane.component === null), true);
    assert.deepEqual(listing(scratch), before);
    assert.deepEqual(h.asked, []);
    // The project's own file of another form is the reader's fault, said as it says it.
    rmSync(projectFile);
    writeFileSync(projectFile, '{"version":2,"enabled":true}');
    await ended(h.command('settings'), 'the command ends');
    assert.match(h.notices.at(-1).message, /^Session index: Invalid project toggle preferences in .*Expected project toggle version 1/);
    assert.equal(readFileSync(projectFile, 'utf8'), '{"version":2,"enabled":true}');
  });
});

test('the account\'s file of the setting as a link: shown as the host\'s, closed on the global tab too, and never written', async () => {
  await withScratch(async (scratch) => {
    for (const [content, effective, faulty] of [['{"version":1,"indexed":"everything"}', 'every session · managed', false], ['{ not JSON', 'main sessions · default', true], [null, 'main sessions · default', false]]) {
      const directory = join(scratch, String(content === null ? 'dangling' : content.length));
      mkdirSync(directory);
      const { h, indexedFile, agentDir } = fixture(directory);
      const target = join(directory, 'store-file');
      if (content !== null) writeFileSync(target, content);
      symlinkSync(target, indexedFile);
      assert.deepEqual(indexedPlace(agentDir).link, true);
      const before = listing(directory);
      const { showing } = await h.settings();
      h.keys(...tab.global, DOWN);
      assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: '·', effective, note: faulty ? 'settings file faulty' : '' }, String(content));
      assert.ok(below(h).includes(`Set by the host's configuration: ${INDEXED_FILE} is a symbolic link and is not written here.`), below(h));
      assert.equal(below(h).includes('saving a value here replaces it'), false);
      assert.equal(below(h).startsWith(`${INDEXED_FILE} is faulty (`), faulty);
      h.keys(ENTER, INHERIT, 'e', SAVE);
      assert.equal(h.selections.length, 0, 'the value list is not opened');
      assert.equal(rows(h).indexed.here, '·');
      await h.close(showing);
      assert.deepEqual(listing(directory), before);
      // The writer itself refuses a link, whatever it leads to.
      for (const value of [NONE, null]) assert.throws(() => writeIndexedSetting(agentDir, value), new Error(`${INDEXED_FILE} is a symbolic link, which the host's configuration sets: it is not written`));
      assert.deepEqual(listing(directory), before);
      assert.equal(h.state.reconciled, 0);
    }
  });
});

test('the account\'s file of the setting in another form: the reader\'s reason is shown, the file stays until a value is chosen, and a saved value replaces it', async () => {
  await withScratch(async (scratch) => {
    for (const [content, reason] of [['{"version":2,"indexed":"everything"}', 'Error: Expected version 1'], ['{"version":1,"indexed":"all"}', 'Error: Expected indexed to be one of the values of the setting'],
      ['[]', 'Error: Expected an object'], ['{', null]]) {
      const directory = join(scratch, String(content.length));
      mkdirSync(directory);
      const { h, indexedFile, agentDir } = fixture(directory);
      writeFileSync(indexedFile, content);
      const read = indexedPlace(agentDir).read;
      assert.equal(read.kind, 'faulty');
      assert.throws(() => savedIndexedSetting(agentDir), { message: read.reason });
      if (reason !== null) assert.equal(read.reason, `Invalid session index setting in ${indexedFile}: ${reason}`);
      const { showing } = await h.settings();
      h.keys(...tab.global, DOWN);
      assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: 'inherit', effective: 'main sessions · default', note: 'settings file faulty' }, content);
      assert.ok(below(h).startsWith(`${INDEXED_FILE} is faulty (${read.reason}): the tool and the worker stay as they are; saving a value here replaces it. The conversation of every session`), below(h));
      // Nothing to take back, and nothing to save: the file is as it was.
      h.keys(INHERIT, SAVE);
      assert.equal(rows(h).indexed.here, 'inherit');
      assert.equal(readFileSync(indexedFile, 'utf8'), content);
      assert.equal(h.state.reconciled, 0);
      // The list left without a choice leaves it too.
      h.state.choose = null;
      await h.act(ENTER);
      assert.equal(readFileSync(indexedFile, 'utf8'), content);
      // A chosen value, saved, replaces the file.
      h.state.choose = 2;
      await h.act(ENTER);
      assert.equal(readFileSync(indexedFile, 'utf8'), content, 'staged, not saved');
      await h.act(SAVE);
      assert.equal(readFileSync(indexedFile, 'utf8'), '{"version":1,"indexed":"conversation-only"}\n');
      assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: 'none', effective: 'none · global', note: '' });
      assert.equal(below(h).includes('faulty'), false);
      await h.close(showing);
    }
  });
});

test('a save that is refused says so, changes nothing, and the session is still brought to what the settings say', async () => {
  await withScratch(async (scratch) => {
    const { h, indexedFile, switchFile, agentDir } = fixture(scratch);
    const { showing } = await h.settings();
    h.keys(...tab.global, SPACE, DOWN);
    h.state.choose = 1;
    await h.act(ENTER);
    // The host's configuration puts a link at the path after the pane read its settings.
    writeFileSync(join(scratch, 'store-file'), '{"version":1,"indexed":"conversation-only"}');
    symlinkSync(join(scratch, 'store-file'), indexedFile);
    const before = listing(scratch);
    await h.act(SAVE);
    assert.ok(drawn(h, VERY_WIDE).some(line => line.startsWith(`Apply did not complete: Error: ${INDEXED_FILE} is a symbolic link, which the host's configuration sets: it is not written.`)), drawn(h, VERY_WIDE).join('\n'));
    assert.deepEqual(listing(scratch), before, 'neither the setting nor the switch was written');
    assert.equal(existsSync(switchFile), false);
    assert.equal(h.state.reconciled, 1, 'reconciled also after a save that failed');
    assert.deepEqual(rows(h).indexed.effective, 'none · managed');
    await h.close(showing);
    assert.equal(indexedSetting(agentDir), NONE);
  });
});

test('a settings file that cannot be read in a bounded step (a pipe, an overlong file) is refused at once: no pane waits for it', async () => {
  await withScratch(async (scratch) => {
    // A pipe without a writer holds a plain read for ever: the readers are first run in a process of their own,
    // which is killed where they do not return.
    const piped = join(scratch, 'piped');
    mkdirSync(piped);
    for (const name of [INDEXED_FILE, SWITCH_FILE]) execFileSync('mkfifo', [join(piped, name)]);
    const script = `
      import { indexedPlace, sessionIndexSwitch } from ${JSON.stringify(new URL('../src/settings.ts', import.meta.url).href)};
      const header = { type: 'session', id: 'fixture' };
      const context = { cwd: ${JSON.stringify(piped)}, isProjectTrusted: () => false, sessionManager: { getSessionId: () => 'fixture', getHeader: () => header, getEntries: () => [], getEntryCount: () => 0 } };
      let switched;
      try { sessionIndexSwitch({ appendEntry() {} }, ${JSON.stringify(piped)}).read(context); switched = 'read'; } catch (error) { switched = error.message; }
      console.log(JSON.stringify({ place: indexedPlace(${JSON.stringify(piped)}), switched }));`;
    const run = await new Promise(done => execFile(process.execPath, ['--input-type=module', '-e', script], { timeout: 30_000, killSignal: 'SIGKILL' }, (error, stdout) => done({ error, stdout })));
    assert.equal(run.error, null, 'the readers returned');
    assert.deepEqual(JSON.parse(run.stdout), { place: { read: { kind: 'faulty', reason: `${join(piped, INDEXED_FILE)} is not a regular file` }, link: false }, switched: `${join(piped, SWITCH_FILE)} is not a regular file` });

    // The panes over such files, and over files that are too long to be a setting.
    const { h, indexedFile, switchFile, agentDir } = fixture(scratch);
    execFileSync('mkfifo', [indexedFile]);
    const { showing } = await h.settings();
    h.keys(...tab.global, DOWN);
    assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: 'inherit', effective: 'main sessions · default', note: 'settings file faulty' });
    assert.ok(below(h).startsWith(`${INDEXED_FILE} is faulty (${indexedFile} is not a regular file): the tool and the worker stay as they are; saving a value here replaces it. `), below(h));
    await h.close(showing);
    await h.status();
    rmSync(indexedFile);
    writeFileSync(indexedFile, `{"version":1,"indexed":"everything"${' '.repeat(SETTINGS_FILE_MAX_BYTES)}}`);
    assert.deepEqual(indexedPlace(agentDir).read, { kind: 'faulty', reason: `${indexedFile} is longer than ${SETTINGS_FILE_MAX_BYTES} bytes` });
    writeFileSync(indexedFile, `{"version":1,"indexed":"everything"${' '.repeat(SETTINGS_FILE_MAX_BYTES - 40)}}`);
    assert.deepEqual(indexedPlace(agentDir).read, { kind: 'set', value: EVERY }, 'a file of the bound\'s length is read');
    for (const make of [() => execFileSync('mkfifo', [switchFile]), () => writeFileSync(switchFile, `{"version":2${' '.repeat(SETTINGS_FILE_MAX_BYTES)}}`)]) {
      make();
      for (const args of ['', 'settings']) {
        await ended(h.command(args), 'the command ends');
        assert.equal(h.notices.at(-1).level, 'error');
        assert.match(h.notices.at(-1).message, /^Session index: .*session-index\.json is (not a regular file|longer than 65536 bytes)$/);
      }
      rmSync(switchFile);
    }
    assert.equal(h.state.reconciled, 0);
  });
});

test('the setting changed from outside while the pane\'s reading of the index ran: the row shows the file\'s value and no count of another value\'s activity', async () => {
  await withScratch(async (scratch) => {
    const { corpus, files } = corpusOf(scratch, 2, 2, 10);
    const cwd = join(scratch, 'project');
    mkdirSync(cwd);
    const agentDir = corpus.agentDirectory, indexedFile = join(agentDir, INDEXED_FILE);
    writeFileSync(join(agentDir, SWITCH_FILE), '{"version":2,"enabled":true}');
    // An index built under `none`; the account then says `everything`.
    const made = holdingBench({ root: join(agentDir, 'session-index'), agentDirectory: agentDir });
    try {
      await made.pass(NONE);
      writeFileSync(indexedFile, '{"version":1,"indexed":"everything"}');
      let answer = () => {};
      const h = harness({ agentDir, cwd, index: asked => new Promise(resolve => { answer = () => resolve({ kind: 'answered', answer: readIndex(asked, { now: () => DAY }) }); }) });
      // Held: the pane has read the settings (`everything`) and waits for the index, which is asked under that value.
      const opening = h.open('settings');
      await new Promise(resolve => setImmediate(resolve));
      assert.deepEqual(h.asked, [{ root: h.root, setting: EVERY }]);
      writeFileSync(indexedFile, '{"version":1,"indexed":"conversation-only"}');
      answer();
      const { showing } = await opening;
      h.keys(DOWN);
      assert.equal(readIndex({ root: h.root, setting: EVERY }, { now: () => DAY }).reading.progress.activityMissing.files, files.length, 'under the value that was asked, every file lacks its activity');
      assert.deepEqual(rows(h).indexed, { selected: true, box: '✎', name: 'Activity indexed', here: '·', effective: 'none · global', note: '' });
      assert.equal(below(h).includes('still to be'), false, below(h));
      assert.ok(below(h).startsWith('The conversation of every session is always indexed.'));
      await h.close(showing);
      // Without the change from outside, the same reading is shown with what is left under its value.
      writeFileSync(indexedFile, '{"version":1,"indexed":"everything"}');
      const again = h.open('settings');
      await new Promise(resolve => setImmediate(resolve));
      answer();
      const second = await again;
      h.keys(DOWN);
      assert.deepEqual(rows(h).indexed.note, `activity to add: ${files.length} session files`);
      assert.ok(below(h).startsWith(`The activity of ${files.length} session files is still to be indexed. The conversation of every session`), below(h));
      await h.close(second.showing);
    } finally {
      made.close();
    }
  });
});

test('a faulty file of the setting, outside the terminal interface and on the switch\'s row: the reader\'s reason is said, and that a session does not follow', async () => {
  await withScratch(async (scratch) => {
    const { h, indexedFile } = fixture(scratch);
    writeFileSync(indexedFile, '{ not JSON');
    const reason = indexedPlace(h.agentDir).read.reason;
    assert.match(reason, /^Invalid session index setting in .*session-index-activity\.json: SyntaxError: /);
    const fault = `${INDEXED_FILE} is faulty (${reason}): the tool and the worker stay as they are; saving a value here replaces it.`;
    for (const context of [{ ...h.ctx, mode: 'print', hasUI: false }, { ...h.ctx, mode: 'rpc', hasUI: true }]) {
      await h.command('settings', context);
      const said = context.hasUI ? h.notices.at(-1).message : h.written.at(-1).trimEnd();
      const lines = said.split('\n');
      assert.equal(lines[2], 'Activity indexed: main sessions (default); session closed (One index for the whole account: set it on the global tab.); ' +
        'project closed (One index for the whole account: set it on the global tab.); global inherit; settings file faulty');
      assert.equal(lines[3], fault);
      assert.equal(lines[4], 'Values of Activity indexed:');
    }
    // In the pane, the switch's row does not say that a saved change applies at once.
    const { showing } = await h.settings();
    assert.ok(below(h).includes(`Nothing leaves the host. While ${INDEXED_FILE} is faulty, a session that has the switch on does not follow a saved change. Applies to this session only.`), below(h));
    assert.equal(below(h).includes('applies to this session at once'), false);
    h.keys(DOWN);
    assert.ok(below(h).startsWith(fault));
    await h.close(showing);
  });
});
