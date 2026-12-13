import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, symlinkSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { loadConfig } from '../src/config.ts';
import { discoverRoots, scanRoots, readSnapshot } from '../src/discovery.ts';

function home() { return mkdtempSync(join(tmpdir(), 'chronicle-fixture-')); }
function file(path: string, content: string) { mkdirSync(join(path, '..'), { recursive: true }); writeFileSync(path, content); }
function config(homeDir: string, extra: Record<string, unknown>) {
  return loadConfig({ enabled: true, endpoint: 'http://127.0.0.1:9', tokenFile: join(homeDir, 'token'), stateDir: join(homeDir, 'state'), homeDir, ...extra });
}

test('BG dynamic native/Linux/Darwin yolo discovery includes all profiles and only transcript paths', () => {
  const root = home();
  try {
    const c = config(root, {});
    const native = join(root, '.pi/agent');
    file(join(native, 'sessions/project/main.jsonl'), '{}\n');
    file(join(native, 'subagents/root/sessions/child/session.jsonl'), '{}\n');
    file(join(native, 'subagents/root/events.jsonl'), '{}\n');
    file(join(native, 'subagents/root/sessions/child/events/journal.jsonl'), '{}\n');
    const first = scanRoots(discoverRoots(c, 'linux'), c);
    assert.equal(first.files.length, 2);
    const linuxProfile = join(root, '.config/yolo/second');
    file(join(linuxProfile, 'claude/home/projects/p/parent.jsonl'), '{}\n');
    file(join(linuxProfile, 'claude/home/projects/p/parent/subagents/workflows/run/agent-child.jsonl'), '{}\n');
    file(join(linuxProfile, 'claude/home/projects/p/memory/notes.jsonl'), '{}\n');
    file(join(linuxProfile, 'codex/home/archived_sessions/2026/archive.jsonl'), '{}\n');
    file(join(linuxProfile, 'codex/home/sessions/2026/live.jsonl'), '{}\n');
    file(join(linuxProfile, 'pi/home/agent/subagents/root/sessions/child/session.jsonl'), '{}\n');
    const next = scanRoots(discoverRoots(c, 'linux'), c);
    assert.equal(next.files.length, 7);
    assert.equal(next.files.filter(f => f.root.id === 'yolo:second').length, 5);
    file(join(root, '.config/yolo/darwin/pi/sessions/p/s.jsonl'), '{}\n');
    file(join(root, '.config/yolo/darwin/claude/projects/p/s.jsonl'), '{}\n');
    file(join(root, '.config/yolo/darwin/codex/archived_sessions/s.jsonl'), '{}\n');
    assert.equal(scanRoots(discoverRoots(c, 'darwin'), c).files.filter(f => f.root.id === 'yolo:darwin').length, 3);
    assert.equal(scanRoots(discoverRoots(config(root, { exclusions: { profiles: ['second'] } }), 'linux'), c).files.length, 2);
  } finally { rmSync(root, { recursive: true }); }
});

test('Antigravity CLI auto-discovery is separately opt-in, follows native/named switches, and accepts only canonical logs', () => {
  const root = home();
  try {
    const id = 'a4de0000-0000-4000-8000-000000000001';
    const other = 'a4de0000-0000-4000-8000-000000000002';
    const native = join(root, '.gemini/antigravity-cli/brain');
    const named = join(root, '.config/yolo/example/agy/home/.gemini/antigravity-cli/brain');
    const logs = (base: string, conversation: string) => join(base, conversation, '.system_generated/logs');
    const full = join(logs(native, id), 'transcript_full.jsonl');
    const namedFallback = join(logs(named, id), 'transcript.jsonl');
    for (const path of [full, join(logs(native, id), 'transcript.jsonl'), namedFallback,
      join(logs(native, 'not-a-uuid'), 'transcript_full.jsonl'), join(native, id, 'artifact/transcript_full.jsonl'),
      join(logs(native, id), 'chunks/transcript_full.jsonl'), join(native, 'history.jsonl')]) file(path, '{}\n');
    for (let i = 0; i < 20; i++) file(join(native, id, 'artifact', `${i}.jsonl`), '{}\n');
    const linked = join(logs(native, other), 'transcript_full.jsonl');
    file(join(logs(native, other), 'transcript.jsonl'), '{}\n');
    symlinkSync(full, linked);
    const scan = (extra: Record<string, unknown>, platform: string) => {
      const c = config(root, { maxFiles: 24, ...extra });
      return scanRoots(discoverRoots(c, platform), c);
    };
    assert.deepEqual(scan({}, 'linux').files, []);
    for (const platform of ['linux', 'darwin']) {
      const both = scan({ discoverAgy: true }, platform);
      assert.deepEqual(both.files.map(f => [f.root.id, f.root.origin.kind, f.path]), [['native', 'native', full], ['yolo:example', 'named-yolo', namedFallback]]);
      assert.ok(both.diagnostics.some(d => d.code === 'symlink-rejected'));
      assert.ok(!both.diagnostics.some(d => d.code === 'scan-entry-limit'));
    }
    const depthLimited = scan({ discoverAgy: true, maxDepth: 2 }, 'linux');
    assert.deepEqual(depthLimited.files, []);
    assert.ok(depthLimited.diagnostics.some(d => d.code === 'scan-depth-limit'));
    assert.deepEqual(scan({ discoverAgy: true, discoverNative: false }, 'linux').files.map(f => f.path), [namedFallback]);
    assert.deepEqual(scan({ discoverAgy: true, discoverYolo: false, exclusions: { paths: [full] } }, 'linux').files, []);
    assert.deepEqual(scan({ discoverNative: false, discoverYolo: false, roots: [{ id: 'my-brain', format: 'agy', path: native }] }, 'linux').files.map(f => f.path), [full]);
  } finally { rmSync(root, { recursive: true }); }
});

test('Antigravity CLI brain entries count toward the scan cap even if none look like conversations', () => {
  const root = home();
  try {
    const brain = join(root, '.gemini/antigravity-cli/brain');
    for (let i = 0; i < 20; i++) file(join(brain, `artifact-${i}`, 'ignored.jsonl'), '{}\n');
    const c = config(root, { discoverAgy: true, discoverYolo: false, maxFiles: 3 });
    const scan = scanRoots(discoverRoots(c, 'linux'), c);
    assert.deepEqual(scan.files, []);
    assert.equal(scan.visited, c.maxFiles + 1);
    assert.ok(scan.diagnostics.some(d => d.code === 'scan-entry-limit'));
  } finally { rmSync(root, { recursive: true }); }
});

test('Antigravity CLI uses the actual log names and does not fall back after an incomplete scan', () => {
  const root = home();
  try {
    const brain = join(root, 'brain');
    const logs = join(brain, 'bf58a77d-f547-4f4d-aa08-b39403cbb641', '.system_generated/logs');
    const preferredAlias = join(logs, 'TRANSCRIPT_FULL.JSONL');
    const fallback = join(logs, 'transcript.jsonl');
    file(preferredAlias, '{}\n');
    file(fallback, '{}\n');
    const c = config(root, { discoverNative: false, discoverYolo: false, roots: [{ id: 'agy', format: 'agy', path: brain }],
      exclusions: { paths: [preferredAlias] } });
    const roots = discoverRoots(c, 'darwin');
    assert.deepEqual(scanRoots(roots, c).files.map(f => f.path), [fallback]);
    const bounded = scanRoots(roots, { ...c, maxFiles: 4 });
    assert.ok(bounded.diagnostics.some(d => d.code === 'scan-entry-limit'));
    assert.deepEqual(bounded.files, []);
  } finally { rmSync(root, { recursive: true }); }
});

// Regression: unrelated harness worktrees exhausted the entry budget before canonical sessions.
test('GoodCommunication Pi subagent discovery ignores unrelated trees before entry limits and diagnostics', () => {
  const root = home();
  try {
    const subagents = join(root, '.pi/agent/subagents');
    for (let i = 0; i < 30; i++) file(join(subagents, 'root/worktrees/node_modules', `package-${i}/index.jsonl`), '{}\n');
    symlinkSync(join(root, 'missing'), join(subagents, 'root/worktrees/node_modules/link'));
    symlinkSync(join(root, 'missing'), join(subagents, 'root/attachments'));
    file(join(subagents, 'root/events.jsonl'), '{}\n');
    file(join(subagents, 'root/sessions/child/session.jsonl'), '{}\n');
    file(join(subagents, 'root/sessions/child/attachments/deep.jsonl'), '{}\n');
    symlinkSync(join(root, 'missing'), join(subagents, 'root/sessions/child/attachments/link'));
    const c = config(root, { discoverYolo: false, maxFiles: 4 });
    const roots = discoverRoots(c, 'linux').filter(r => r.layout === 'pi-subagents');
    const scan = scanRoots(roots, c);
    assert.deepEqual(scan.files.map(f => f.relativePath), ['root/sessions/child/session.jsonl']);
    assert.deepEqual(scan.diagnostics, []);
    assert.equal(scan.visited, 4);
  } finally { rmSync(root, { recursive: true }); }
});

test('GoodCommunication Pi subagent supported paths retain symlink rejection and entry/depth bounds', () => {
  const root = home();
  try {
    const subagents = join(root, '.pi/agent/subagents');
    file(join(subagents, 'root/sessions/child/session.jsonl'), '{}\n');
    symlinkSync(join(root, 'missing'), join(subagents, 'linked-root'));
    symlinkSync(join(root, 'missing'), join(subagents, 'root/sessions/linked-child'));
    symlinkSync(join(root, 'missing'), join(subagents, 'root/sessions/child/linked.jsonl'));
    const c = config(root, { discoverYolo: false });
    const roots = discoverRoots(c, 'linux').filter(r => r.layout === 'pi-subagents');
    assert.equal(scanRoots(roots, c).diagnostics.filter(d => d.code === 'symlink-rejected').length, 3);
    assert.ok(scanRoots(roots, { ...c, maxFiles: 2 }).diagnostics.some(d => d.code === 'scan-entry-limit'));
    assert.ok(scanRoots(roots, { ...c, maxDepth: 1 }).diagnostics.some(d => d.code === 'scan-depth-limit'));
  } finally { rmSync(root, { recursive: true }); }
});

test('BG symlinks including root ancestors are rejected; regular snapshots are bounded and consistent', () => {
  const root = home();
  try {
    const transcripts = join(root, 'sessions'); const outside = join(root, 'outside');
    file(join(transcripts, 'normal.jsonl'), '{"synthetic":true}\n');
    file(join(outside, 'outside.jsonl'), '{}\n');
    symlinkSync(outside, join(transcripts, 'escape'));
    symlinkSync(join(outside, 'outside.jsonl'), join(transcripts, 'escape.jsonl'));
    const c = config(root, { discoverNative: false, discoverYolo: false, roots: [{ id: 'test', format: 'pi', path: transcripts }] });
    const scan = scanRoots(discoverRoots(c, 'linux'), c);
    assert.equal(scan.files.length, 1);
    assert.equal(scan.diagnostics.filter(d => d.code === 'symlink-rejected').length, 2);
    assert.equal(readSnapshot(scan.files[0]!, c.maxFileBytes, c.maxScanBytes).bytes.toString(), '{"synthetic":true}\n');
    assert.throws(() => readSnapshot(scan.files[0]!, 1, c.maxScanBytes), /snapshot-too-large/);
    symlinkSync(root, join(root, 'alias'));
    const aliased = config(root, { discoverNative: false, discoverYolo: false, roots: [{ id: 'alias', format: 'pi', path: join(root, 'alias/sessions') }] });
    assert.equal(scanRoots(discoverRoots(aliased, 'linux'), aliased).files.length, 0);
    assert.ok(scanRoots(discoverRoots(aliased, 'linux'), aliased).diagnostics.some(d => d.code === 'symlink-rejected'));
  } finally { rmSync(root, { recursive: true }); }
});

test('BA disabled configuration never discovers homes; malformed config fails at boundary', () => {
  const c = loadConfig({ enabled: false });
  assert.deepEqual(discoverRoots(c, 'linux'), []);
  assert.throws(() => loadConfig({ enabled: true }), /invalid-config/);
  assert.throws(() => loadConfig({ enabled: false, unknown: 1 }), /invalid-config/);
  assert.throws(() => loadConfig({ enabled: false, quietMs: -1 }), /invalid-config/);
  assert.throws(() => loadConfig({ enabled: false, maxFileBytes: 2, maxScanBytes: 1 }), /invalid-config/);
  assert.deepEqual([c.uploadProtocol, c.maxRecordBytes], ['parts', 33_554_432]);
  for (const extra of [{ uploadProtocol: 'stream' }, { maxRecordBytes: 1_048_575 }, { maxRecordBytes: 134_217_729 }]) assert.throws(() => loadConfig({ enabled: false, ...extra }), /invalid-config/);
});
