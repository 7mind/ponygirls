// Exercise Pi's stores in two independent Node processes with one disposable profile and project.
import assert from 'node:assert/strict';
import { fork } from 'node:child_process';
import { once } from 'node:events';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { ProjectTrustStore } from '@earendil-works/pi-coding-agent';
import { CompactionSettings } from './ponygirls-compaction/src/settings.ts';
import { FileOverrideStore } from './ponygirls-compaction/src/stores.ts';
import { ArchiveSettings } from './ponygirls-context-archive/src/settings.ts';
import { FileArchiveProjectStore, FilePreferenceStore as ArchiveStore } from './ponygirls-context-archive/src/preferences.ts';
import { InstructionPreferences } from './ponygirls-context-junkie/preferences.ts';
import { CuckooPreferences, FilePreferenceStore } from './ponygirls-cuckoo/src/preferences.ts';
import { PromptCachePreferences, filePreferences } from './ponygirls-prompt-cache/settings.ts';
import { CapacityPreferences, capacityPreferenceFiles } from './ponygirls-subagents/src/capacity-settings.ts';
import { registerStatsCollector, readStatsRecords } from './ponygirls-model-stats-collector.ts';
import picker from './ponygirls-model-picker.ts';

const pair = ['alpha', 'beta'];
const increments = 100;
const json = path => JSON.parse(readFileSync(path, 'utf8'));
const set = (key, value) => [{ key, op: 'set', value }];

async function writer(id) {
  const agent = process.env.PI_CODING_AGENT_DIR;
  const name = pair[id];
  const signal = new AbortController().signal;
  const ctx = { cwd: process.cwd(), isProjectTrusted: () => true, sessionManager: { getSessionId: () => name, getEntries: () => [] } };
  const jiti = createRequire(import.meta.resolve('@earendil-works/pi-coding-agent'))('jiti').createJiti(import.meta.url, { fsCache: false });
  const { incrementExaUsage } = await jiti.import(process.env.PI_SEARCH_HUB + '/extensions/utils.ts');
  const hooks = {};
  registerStatsCollector({ on: (event, handler) => { hooks[event] = handler; } }, agent);
  let pick, dialog, closed;
  picker({ on() {}, registerShortcut() {}, setModel: async () => true, getThinkingLevel: () => 'off', events: { on() {}, emit() {} },
    registerCommand(command, spec) { if (command === 'pick-model') pick = spec.handler; } });
  const operations = {
    cuckoo() {
      new CuckooPreferences({}, new FilePreferenceStore(join(agent, 'cuckoo.json')), path => new FilePreferenceStore(path))
        .apply(ctx, 'project', [{ field: 'feature', id: id ? 'reader' : 'critic', value: true }], signal);
    },
    compaction() {
      new CompactionSettings({}, { projects: path => new FileOverrideStore(path, 'fixture') })
        .apply(ctx, 'project', id ? set('summaryTokens', 12345) : set('thinkingLevel', 'low'), signal);
    },
    'context-archive'() {
      new ArchiveSettings({}, new ArchiveStore(join(agent, 'archive.json')), path => new FileArchiveProjectStore(path))
        .apply(ctx, 'project', id ? set('enabled', false) : set('thresholds', { lowWatermark: 0.3, highWatermark: 0.8 }), signal);
    },
    'prompt-cache'() {
      new PromptCachePreferences(filePreferences, join(agent, 'prompt-cache.json'), undefined, () => assert.fail())
        .apply(ctx, 'project', set(name, 'long'), signal);
    },
    'subagents-project-limits'() {
      new CapacityPreferences(agent, capacityPreferenceFiles, () => assert.fail())
        .save(ctx, { maxRunnable: 3, maxResidentWorkers: 8, maxOpenAgents: 12 }, 'project', id ? set('maxRunnable', 5) : set('maxOpenAgents', 18), signal);
    },
    'context-junkie'() {
      new InstructionPreferences(agent).apply({}, ctx, 'project', set(id ? 'mainNested' : 'enabled', true));
    },
    global() {
      new InstructionPreferences(agent).apply({}, { ...ctx, isProjectTrusted: () => false }, 'global', set(id ? 'mainNested' : 'enabled', true));
    },
    open() {
      const model = { provider: 'fixture', id: name, contextWindow: 80000 };
      closed = pick('', { ...ctx, mode: 'tui', isIdle: () => true, scopedModels: [{ model }], modelRegistry: { getAvailable: () => [model] },
        ui: { notify: (message, type) => { if (type !== 'info') assert.fail(message); }, custom: build => new Promise(resolve => {
          dialog = build({ terminal: { rows: 40 } }, { fg: (_colour, text) => text }, {}, resolve);
        }) } });
      assert.ok(dialog);
    },
    async favourite() {
      dialog.handleInput('\t'); dialog.handleInput(' '); dialog.handleInput('\x1b'); await closed;
    },
    async select() { dialog.handleInput('\r'); await closed; },
    repair() {
      if (id === 0) readStatsRecords(join(agent, 'model-stats.jsonl'));
      else this.stats();
    },
    stats() {
      for (let i = 0; i < 128; i++) {
        hooks.before_provider_headers();
        hooks.message_end({ message: { role: 'assistant', provider: name, model: String(i), stopReason: 'aborted' } });
      }
    },
    exa() { for (let i = 0; i < increments; i++) incrementExaUsage(); },
  };
  process.on('message', async op => { await operations[op](); process.send(op); });
  process.send('ready');
}

if (process.argv[2] === 'writer') {
  await writer(Number(process.argv[3]));
} else test('concurrent sessions retain independent changes', { timeout: 60000 }, async t => {
  const root = mkdtempSync(join(tmpdir(), 'pi-parallel-'));
  const agent = join(root, 'profile'), cwd = join(root, 'project'), project = join(cwd, '.pi');
  mkdirSync(project, { recursive: true }); mkdirSync(agent);
  new ProjectTrustStore(agent).set(cwd, true);
  t.after(() => rmSync(root, { force: true, recursive: true }));
  const writers = pair.map((_, i) => fork(new URL(import.meta.url), ['writer', String(i)], {
    cwd, env: { ...process.env, HOME: root, PI_CODING_AGENT_DIR: agent }, stdio: ['ignore', 'ignore', 'inherit', 'ipc'],
  }));
  const exits = writers.map(child => once(child, 'exit'));
  const run = async (op, children = writers) => Promise.all(children.map(async child => {
    const reply = once(child, 'message');
    if (op !== 'ready') child.send(op);
    assert.equal((await Promise.race([reply, exits[writers.indexOf(child)]]))[0], op);
  }));
  try {
    await run('ready');
    const both = (op, expected) => t.test(op, async () => {
      const path = op === 'global' ? join(agent, 'context-junkie.json') : join(project, `${op}.json`);
      for (let round = 0; round < 3; round++) {
        rmSync(path, { force: true });
        await run(op);
        assert.partialDeepStrictEqual(json(path), expected);
      }
    });
    await both('compaction', { summaryTokens: 12345, thinkingLevel: 'low' });
    await both('context-archive', { enabled: false, thresholds: { lowWatermark: 0.3, highWatermark: 0.8 } });
    await both('cuckoo', { features: { critic: true, reader: true } });
    await both('prompt-cache', { providers: { alpha: 'long', beta: 'long' } });
    await both('subagents-project-limits', { limits: { maxRunnable: 5, maxOpenAgents: 18 } });
    await both('context-junkie', { enabled: true, mainNested: true });
    await both('global', { enabled: true, mainNested: true });
    await t.test('picker saves merge even when both opened before either save', async () => {
      await run('open');
      for (const child of writers) await run('favourite', [child]);
      assert.deepEqual(json(join(agent, 'model-picker.json')).favourites.map(f => f.key), pair.map(name => `fixture/${name}`));
    });
    await t.test('selecting from an old picker keeps the other selection and does not restore a removed favourite', async () => {
      await run('open');
      await run('select', [writers[0]]);
      await run('open', [writers[0]]);
      await run('favourite', [writers[0]]);
      await run('select', [writers[1]]);
      const saved = json(join(agent, 'model-picker.json'));
      assert.deepEqual(saved.favourites.map(f => f.key), ['fixture/beta']);
      assert.deepEqual(saved.selections.map(s => s.key).sort(), pair.map(name => `fixture/${name}`));
    });
    for (const op of ['stats', 'repair']) await t.test(`${op}: rewriting preserves another collector’s records`, async () => {
      const path = join(agent, 'model-stats.jsonl');
      const record = ts => JSON.stringify({ type: 'fail', kind: 'error', key: 'seed/sample', ts }) + '\n';
      const seed = record(Date.now()).repeat(20000);
      writeFileSync(path, op === 'stats' ? record(1) + seed : seed + 'invalid\n');
      await run(op);
      const entries = readStatsRecords(path).filter(r => r.key !== 'seed/sample').map(r => r.key).sort();
      const collectors = op === 'stats' ? pair : [pair[1]];
      assert.deepEqual(entries, collectors.flatMap(name => Array.from({ length: 128 }, (_, i) => `${name}/${i}`)).sort());
    });
    await t.test('local Exa usage counts every increment', async () => {
      await run('exa');
      assert.equal(json(join(root, '.pi/agent/exa-usage.json')).count, increments * writers.length);
    });
  } finally {
    for (const child of writers) if (child.connected) child.disconnect();
    await Promise.all(exits);
  }
});
