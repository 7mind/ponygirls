import { test } from 'node:test';
import assert from 'node:assert/strict';
import { formatCollectorStatus, type CollectorStatus } from '../src/status.ts';

function status(): CollectorStatus {
  return { controls: { paused: false, exclusions: [] }, heldRequests: [], namespace: 'synthetic-namespace', uploadProtocol: 'whole', server: { endpoint: 'http://127.0.0.1:9', probe: null }, lastRun: null, queue: [], uploads: [], recordsOverLimit: [], identifierRefusals: [], unicodeRepairs: [], diagnostics: [], dropped: [], sources: [],
    reporting: { sequence: '0', acceptedSequence: null, acceptedAt: null, error: null } };
}

test('GoodAtomic human status retains actionable queue IDs, attempts, errors and dropped receipts', () => {
  const value = status();
  value.queue = [
    { requestId: '00000000-0000-4000-8000-000000000001', sourceKey: 'first-source', attempts: 2, nextAt: Date.parse('2026-01-02T03:04:05Z'), status: 'pending', error: 'upload-unavailable', payloadBytes: 1 },
    { requestId: '00000000-0000-4000-8000-000000000002', sourceKey: 'second-source', attempts: 5, nextAt: 0, status: 'stopped', error: 'upload-unavailable', payloadBytes: 1 },
    { requestId: '00000000-0000-4000-8000-000000000003', sourceKey: 'third-source', attempts: 1, nextAt: 0, status: 'conflict', error: 'revision-conflict', payloadBytes: 1 },
    { requestId: '00000000-0000-4000-8000-000000000004', sourceKey: 'fourth-source', attempts: 0, nextAt: 0, status: 'pending', error: null, payloadBytes: 1 },
  ];
  value.dropped = [{ requestId: '00000000-0000-4000-8000-000000000005', sourceKey: 'fifth-source', reason: 'operator-drop' }];
  const text = formatCollectorStatus(value);
  assert.match(text, /Queue: 4 entries/);
  assert.match(text, /000000000001: pending · attempts: 2 · next attempt: 2026-01-02T03:04:05\.000Z/);
  assert.match(text, /000000000002: stopped · attempts: 5 · source: second-source/);
  assert.match(text, /000000000003: conflict · attempts: 1/);
  assert.match(text, /000000000004: pending · attempts: 0 · next attempt: due/);
  assert.match(text, /Error: revision-conflict/);
  assert.match(text, /Dropped: 1\n  00000000-0000-4000-8000-000000000005: operator-drop/);
});

test('GoodAtomic human status preserves exact large reporting sequences and explicit failures', () => {
  const value = status();
  value.reporting = { sequence: '9223372036854775807', acceptedSequence: '9223372036854775806', acceptedAt: Date.parse('2026-01-02T03:04:05Z'), error: 'report-failed' };
  const text = formatCollectorStatus(value);
  assert.match(text, /Reporting: sequence 9223372036854775807, acknowledged 9223372036854775806/);
  assert.match(text, /Last acknowledged: 2026-01-02T03:04:05\.000Z\n  Error: report-failed/);
  assert.doesNotMatch(text, /healthy|running|caught up|indexing complete/);
});

test('GoodAtomic human status renders control characters literally, not as terminal commands or forged lines', () => {
  const value = status();
  value.diagnostics = [{ rootId: 'fixture\nFORGED\x1b[2J\u009b\u202e', pathId: 'a'.repeat(64), code: 'unsafe\rdiagnostic' }];
  const text = formatCollectorStatus(value);
  assert.match(text, /fixture\\u000aFORGED\\u001b\[2J\\u009b\\u202e/);
  assert.match(text, /unsafe\\u000ddiagnostic/);
  assert.doesNotMatch(text, /\x1b|\r|\u009b|\u202e|\nFORGED/);
});

test('GoodAtomic human status groups noisy diagnostics, dropped entries, and empty roots by default while --verbose expands all', () => {
  const value = status();
  value.lastRun = {
    at: Date.parse('2026-12-29T19:00:00Z'),
    counters: { enabled: true, discovered: 100, scanned: 0, scannedBytes: 0, waiting: 0, excluded: 0, unchanged: 90, enqueued: 0, uploaded: 0, uploadFailures: 0, quarantined: 10, pending: 0, stopped: 0, conflicts: 0 },
    roots: [
      { format: 'pi', rootId: 'native', pathId: '1'.repeat(64), discovered: 100, scanned: 0, bytes: 0, waiting: 0, excluded: 0, quarantined: 10 },
      { format: 'codex', rootId: 'yolo:empty', pathId: '2'.repeat(64), discovered: 0, scanned: 0, bytes: 0, waiting: 0, excluded: 0, quarantined: 0 },
    ],
  };
  value.diagnostics = Array.from({ length: 8 }, (_, i) => ({
    rootId: 'native',
    pathId: `${i}`.padStart(64, '0'),
    code: 'snapshot-too-large',
    measured: (5 + i) * 1024 * 1024,
    limit: 4 * 1024 * 1024,
  }));
  value.dropped = Array.from({ length: 7 }, (_, i) => ({
    requestId: `00000000-0000-4000-8000-00000000000${i + 1}`,
    sourceKey: `src-${i}`,
    reason: 'source-changed',
  }));
  const compact = formatCollectorStatus(value);
  assert.match(compact, /1 active of 2/);
  assert.match(compact, /1 empty root omitted/);
  assert.match(compact, /snapshot-too-large: 8 \(5 MiB – 12 MiB\), limit 4 MiB/);
  assert.match(compact, /source-changed: 7/);
  assert.doesNotMatch(compact, /yolo:empty/);
  const full = formatCollectorStatus(value, { verbose: true });
  assert.match(full, /yolo:empty/);
  assert.match(full, /00000000-0000-4000-8000-000000000007: source-changed/);
});
