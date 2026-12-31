import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer, type IncomingMessage, type ServerResponse } from 'node:http';
import { once } from 'node:events';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { randomUUID } from 'node:crypto';
import { HttpIngester, endpointURL, UploadError, encodeSnapshot, sourceIdentity, sourceKey } from '../src/ingest.ts';
import { loadConfig } from '../src/config.ts';
import { parseTranscript } from '../src/parsers.ts';
import { privacyPolicy } from '../src/privacy.ts';
import { HttpUploader } from '../src/uploads.ts';
import { IngestReceipt } from '../../generated/typescript/chronicle/api/IngestReceipt.js';
import { IngestRequest, IngestRequest_JsonCodec } from '../../generated/typescript/chronicle/api/IngestRequest.js';
import { UploadLimits } from '../../generated/typescript/chronicle/api/UploadLimits.js';
import { BaboonCodecContext, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from '../../generated/typescript/BaboonSharedRuntime.js';
import { hash } from '../src/domain.ts';

async function harness(handler: (req: IncomingMessage, res: ServerResponse) => void) {
  const directory = mkdtempSync(join(tmpdir(), 'chronicle-http-')); const tokenFile = join(directory, 'token'); writeFileSync(tokenFile, 'synthetic-token', { mode: 0o600 });
  const server = createServer(handler); server.listen(0, '127.0.0.1'); await once(server, 'listening');
  const address = server.address(); assert.ok(address !== null && typeof address === 'object');
  const config = loadConfig({ enabled: true, endpoint: `http://127.0.0.1:${address.port}`, tokenFile, stateDir: join(directory, 'state'), uploadTimeoutMs: 100 });
  return { config, tokenFile, close: async () => { server.closeAllConnections(); await new Promise<void>((resolve, reject) => server.close(error => error === undefined ? resolve() : reject(error))); rmSync(directory, { recursive: true }); } };
}

function fixture() {
  const requestId = randomUUID();
  const transcript = parseTranscript('pi', Buffer.from('{"type":"session","version":3,"id":"synthetic"}\n{"type":"message","id":"m","parentId":null,"message":{"role":"user","content":"你好 🦄"}}\n'), '/synthetic/s.jsonl', privacyPolicy({ fieldNames: [], textPatterns: [] }));
  const payload = encodeSnapshot(requestId, sourceIdentity('namespace', 'fixture', 'pi', transcript, '/synthetic/s.jsonl'), 0, transcript, 's.jsonl');
  return { requestId, transcript, payload };
}

test('GoodCommunication generated UEBA boundary, UTF8/file digests and runtime token rotation', async () => {
  const { requestId, transcript, payload } = fixture(); const received: Buffer[] = []; const tokens: (string | undefined)[] = [];
  const h = await harness(async (req, res) => {
    tokens.push(req.headers.authorization);
    assert.equal(req.headers.accept, UEBA_MEDIA_TYPE); assert.equal(req.headers['content-type'], UEBA_MEDIA_TYPE);
    const chunks: Buffer[] = []; for await (const chunk of req) chunks.push(chunk as Buffer);
    const wire = Buffer.concat(chunks); received.push(wire); assert.equal(Number(req.headers['content-length']), wire.byteLength);
    const receipt = new IngestReceipt(requestId, randomUUID(), 1, randomUUID());
    res.setHeader('Content-Type', UEBA_MEDIA_TYPE); res.end(encodeUeba(IngestReceipt.binCodec(), receipt));
  });
  try {
    const adapter = new HttpIngester(h.config);
    assert.equal((await adapter.send(payload)).requestId, requestId);
    writeFileSync(h.tokenFile, 'rotated-synthetic-token'); await adapter.send(payload);
    const decoded = decodeUeba(IngestRequest.binCodec(), received[0]!);
    assert.equal(JSON.stringify(IngestRequest.jsonCodec().encode(BaboonCodecContext.Default, decoded)), payload);
    assert.deepEqual(received, [received[0], received[0]]); assert.deepEqual(tokens, ['Bearer synthetic-token', 'Bearer rotated-synthetic-token']);
    assert.equal(decoded.digest, hash(transcript.raw)); assert.equal(decoded.files[0]!.sha256, decoded.digest);
    assert.equal(decoded.messages[0]!.text, '你好 🦄'); assert.equal(decoded.completion, 'Quiescent');
  } finally { await h.close(); }
});

for (const [status, code, retryable, conflict] of [[409, 'cas-conflict', false, true], [401, 'unauthorized', false, false], [429, 'http-429', true, false], [503, 'http-503', true, false], [413, 'server-payload-too-large', false, false], [302, 'protocol-rejected', false, false]] as const) {
  test(`GoodCommunication HTTP ${status} has observable safe ${code} policy`, async () => {
    const h = await harness((_req, res) => { res.writeHead(status, { Location: 'http://example.invalid/forbidden' }); res.end('SYNTHETIC_PRIVATE_ERROR'); });
    try { await assert.rejects(new HttpIngester(h.config).send(fixture().payload), e => e instanceof UploadError && e.code === code && e.retryable === retryable && e.conflict === conflict && !e.message.includes('PRIVATE')); }
    finally { await h.close(); }
  });
}

test('GoodCommunication blackholed upload and oversized/malformed acknowledgements are bounded', async () => {
  for (const variant of ['blackhole', 'oversized', 'malformed', 'legacy', 'wrong-media', 'trailing', 'nil-uuid']) {
    const { requestId, payload } = fixture();
    const receipt = new IngestReceipt(requestId, variant === 'nil-uuid' ? '00000000-0000-0000-0000-000000000000' : randomUUID(), 1, randomUUID());
    const bytes = encodeUeba(IngestReceipt.binCodec(), receipt);
    const h = await harness((_req, res) => {
      if (variant === 'blackhole') return;
      res.setHeader('Content-Type', variant === 'legacy' || variant === 'wrong-media' ? 'application/json' : UEBA_MEDIA_TYPE);
      if (variant === 'legacy') res.end(JSON.stringify(receipt));
      else if (variant === 'malformed') res.end('{"requestId":"not-uuid"}');
      else if (variant === 'oversized') res.end(Buffer.alloc(65_537));
      else res.end(variant === 'trailing' ? Buffer.concat([bytes, Buffer.of(0)]) : bytes);
    });
    try { await assert.rejects(new HttpIngester(h.config).send(payload), e => e instanceof UploadError && e.code === (variant === 'blackhole' ? 'network-failed' : variant === 'oversized' ? 'receipt-too-large' : 'invalid-receipt'), variant); }
    finally { await h.close(); }
  }
});

test('GoodCommunication a JSON server cannot announce upload limits or turn a proxy error into a missing attempt', async () => {
  const limits = new UploadLimits(100n, 200n, 150n, 500n, 20);
  const h = await harness((req, res) => {
    assert.equal(req.headers.accept, UEBA_MEDIA_TYPE); assert.equal(req.headers['content-type'], undefined);
    res.setHeader('Content-Type', 'application/json');
    if (req.url === '/api/ingest/uploads') res.end(JSON.stringify(UploadLimits.jsonCodec().encode(BaboonCodecContext.Default, limits)));
    else { res.statusCode = 404; res.end(JSON.stringify({ code: 'not-found', message: 'synthetic' })); }
  });
  try {
    const uploader = new HttpUploader(h.config);
    await assert.rejects(uploader.probe(), /invalid-upload-response/);
    await assert.rejects(uploader.status(randomUUID()), /server-upload-unsupported/);
  } finally { await h.close(); }
});

test('GoodCommunication only a valid stored DTO fitting the actual byte limit can reach the server', async () => {
  const { requestId, payload } = fixture();
  const bytes = encodeUeba(IngestRequest.binCodec(), IngestRequest.jsonCodec().decode(BaboonCodecContext.Default, JSON.parse(payload)));
  let requests = 0;
  const h = await harness((_req, res) => {
    requests++; res.setHeader('Content-Type', UEBA_MEDIA_TYPE);
    res.end(encodeUeba(IngestReceipt.binCodec(), new IngestReceipt(requestId, randomUUID(), 1, randomUUID())));
  });
  try {
    const adapter = new HttpIngester({ ...h.config, maxPayloadBytes: bytes.length });
    await assert.rejects(adapter.send(payload.replace(requestId, 'invalid')), /protocol-rejected/);
    await assert.rejects(new HttpIngester({ ...h.config, maxPayloadBytes: bytes.length - 1 }).send(payload), /payload-too-large/);
    assert.equal(requests, 0);
    assert.equal((await adapter.send(payload)).requestId, requestId); assert.equal(requests, 1);
  } finally { await h.close(); }
});

test('BA Pi subagent metadata tags follow trusted source identity, preserving raw digests and existing provenance tags', () => {
  const raw = '{"type":"session","version":3,"id":"child-producer","parentSession":"/synthetic/parent.jsonl"}\n' + JSON.stringify({ type: 'message', id: 'u', message: { role: 'user', content: '[subagent synthetic-agent task synthetic-task]\nTask title' } }) + '\n';
  for (const [path, child] of [['/synthetic/subagents/root/sessions/synthetic-agent/session.jsonl', true], ['/synthetic/sessions/session.jsonl', false]] as const) for (const observed of [false, true]) {
    const transcript = parseTranscript('pi', Buffer.from(raw), path, privacyPolicy({ fieldNames: [], textPatterns: [] }));
    transcript.metadata.gitRemoteObserved = observed;
    const source = sourceIdentity('namespace', 'fixture', 'pi', transcript, path), requestId = randomUUID();
    const request = IngestRequest_JsonCodec.instance.decode(BaboonCodecContext.Default, JSON.parse(encodeSnapshot(requestId, source, 0, transcript, 'session.jsonl')) as unknown);
    assert.deepEqual(request.metadata.tags, [...(observed ? ['collector-observed-current-git-remote'] : []), ...(child ? ['subagent'] : [])]);
    assert.deepEqual(request.source, source); assert.equal(request.requestId, requestId); assert.equal(request.expectedRevision, 0);
    assert.equal(request.digest, hash(raw)); assert.equal(request.files[0]!.sha256, hash(raw)); assert.equal(request.files[0]!.content, raw);
    assert.equal(request.messages[0]!.text, '[subagent synthetic-agent task synthetic-task]\nTask title');
  }
});

test('BA URL policy rejects credential/query endpoints and plaintext outside loopback without explicit trust', () => {
  assert.throws(() => endpointURL('http://example.invalid', false), /insecure-endpoint/);
  assert.throws(() => endpointURL('https://user:password@example.invalid', false), /endpoint-credentials-forbidden/);
  assert.throws(() => endpointURL('https://example.invalid/?token=secret', false), /endpoint-credentials-forbidden/);
  assert.equal(endpointURL('http://example.invalid', true).pathname, '/api/ingest');
  assert.equal(endpointURL('https://example.invalid', false).pathname, '/api/ingest');
});

test('BA Pi restoration namespace scopes stable episodes without inventing producer or agent IDs', () => {
  const transcript = parseTranscript('pi', Buffer.from('{"type":"session","version":3,"id":"origin"}\n'), '/synthetic/subagents/root/sessions/agent/canonical.jsonl', privacyPolicy({ fieldNames: [], textPatterns: [] }));
  const identity = (format: 'pi' | 'claude' | 'codex', path: string) => sourceIdentity('namespace', 'native', format, transcript, path);
  const canonical = identity('pi', '/original/2026-01-01_origin.jsonl');
  assert.equal(sourceKey(canonical), hash(JSON.stringify(['namespace', 'native', 'Pi', 'origin', 'agent'])));
  assert.deepEqual(identity('pi', '/moved/another.jsonl'), canonical);
  const restored = identity('pi', '/original/restored-12345678-abcdef01.jsonl');
  assert.equal(restored.collectorNamespace, `namespace/pi-restored/${hash('restored-12345678-abcdef01')}`);
  assert.equal(restored.producerSessionId, 'origin'); assert.equal(restored.subagentId, 'agent');
  assert.notEqual(sourceKey(restored), sourceKey(canonical));
  assert.deepEqual(identity('pi', '/copied/restored-12345678-abcdef01.jsonl'), restored);
  assert.deepEqual(identity('pi', 'C:\\copied\\restored-12345678-abcdef01.jsonl'), restored);
  assert.equal(sourceIdentity('namespace', 'native', 'pi', { ...transcript, subagentId: null }, '/original/restored-12345678-abcdef01.jsonl').subagentId, undefined);
  assert.notEqual(sourceKey(identity('pi', '/original/restored-12345678-abcdef02.jsonl')), sourceKey(restored));
  assert.notEqual(sourceKey(sourceIdentity('namespace', 'native', 'pi', { ...transcript, subagentId: 'other-agent' }, '/original/restored-12345678-abcdef01.jsonl')), sourceKey(restored));
  for (const path of ['/original/not-restored-12345678-abcdef01.jsonl', '/original/restored-invalid.jsonl', '/original/restored-1234567-abcdef01.jsonl', '/original/restored-12345678-ABCDEF01.jsonl', '/restored-12345678-abcdef01.jsonl/canonical.jsonl']) assert.deepEqual(identity('pi', path), canonical);
  for (const format of ['claude', 'codex'] as const) assert.equal(identity(format, '/original/restored-12345678-abcdef01.jsonl').collectorNamespace, 'namespace');
});
