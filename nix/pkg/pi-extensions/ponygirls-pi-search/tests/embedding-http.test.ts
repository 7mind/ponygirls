// The embedding client with the dependencies of Node against a server on the loopback interface: what is on the
// wire, where reading stops, and how the credential file is read.
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { createServer as createHttpServer } from 'node:http';
import type { IncomingHttpHeaders, IncomingMessage, Server, ServerResponse } from 'node:http';
import { createServer } from 'node:net';
import type { AddressInfo } from 'node:net';
import { crc32, deflateRawSync } from 'node:zlib';
import { tmpdir } from 'node:os';
import { join, relative } from 'node:path';
import test from 'node:test';
import {
  embeddingService, manifestDocument, manifestId, nodeEmbeddingDependencies, MAX_CREDENTIAL_BYTES,
  type BoundEmbedder, type EmbeddingConfiguration, type EmbeddingService,
} from '../src/index.ts';
import { bodyOf, embeddingBody, failureOf, numberAtEnd, reportedConfiguration, vectorOf, withServer, CREDENTIAL, NEVER_ABORTED, REPORTED } from './embedding-support.ts';

const STAMP = manifestId(REPORTED);
const DIMENSIONS = REPORTED.space.dimensions;
const OPERATION_PATH = '/v1/embeddings';
const MANIFEST_PATH = '/v1/embeddings/manifest';
const float32 = (vector: readonly number[]): number[] => [...Float32Array.from(vector)];

/** Runs `body` with a directory of its own, which is removed afterwards. */
async function withDirectory(body: (directory: string) => Promise<void>): Promise<void> {
  const directory = mkdtempSync(join(tmpdir(), 'pi-search-embedding-'));
  try { await body(directory); } finally { rmSync(directory, { recursive: true, force: true }); }
}

/** A file that holds `content`. */
function fileOf(directory: string, name: string, content: string): string {
  const path = join(directory, name);
  writeFileSync(path, content);
  return path;
}

interface Received { readonly method: string; readonly path: string; readonly headers: IncomingHttpHeaders; readonly body: string }
type Handler = (request: IncomingMessage, response: ServerResponse, received: Received) => void;

/** Answers an embedding request as the service's model does: each text has the vector of the number at its end. */
function embedded(response: ServerResponse, received: Received, stamps: readonly string[]): void {
  const inputs = (JSON.parse(received.body) as { input: string[] }).input;
  response.writeHead(200, { 'Content-Type': 'application/json', 'X-Embedding-Space': [...stamps] });
  response.end(embeddingBody(inputs.map((text, index) => ({ index, embedding: vectorOf(numberAtEnd(text), DIMENSIONS) }))));
}

/** How long a test waits for a connection to close before it fails; a connection that is closed takes none of it. */
const CLOSE_GUARD_MS = 20000;

interface Setting {
  readonly service: EmbeddingService;
  readonly embedder: BoundEmbedder;
  readonly received: Received[];
  /** Whether the server has seen the answer of the request it received last end: answered, or its connection closed. */
  closed(): Promise<boolean>;
}

/** Makes what a test needs in the directory and gives the path of the credential file. */
type CredentialFile = (directory: string) => string;
const holding = (content: string): CredentialFile => (directory) => fileOf(directory, 'api-key', content);

/** Runs `body` with a reported service whose operation and manifest are served by `handler`. */
async function withService(changes: Partial<EmbeddingConfiguration>, credentialFile: CredentialFile, handler: Handler, body: (setting: Setting) => Promise<void>): Promise<void> {
  const received: Received[] = [];
  let closed = Promise.resolve(true);
  await withDirectory((directory) => withServer((request, response) => {
    closed = new Promise<boolean>((resolve) => {
      const guard = setTimeout(() => resolve(false), CLOSE_GUARD_MS);
      response.on('close', () => { clearTimeout(guard); resolve(true); });
    });
    void bodyOf(request).then((text) => {
      const seen: Received = { method: String(request.method), path: String(request.url), headers: request.headers, body: text };
      received.push(seen);
      handler(request, response, seen);
    });
  }, async (server) => {
    const configuration = reportedConfiguration({
      operationUrl: `${server.origin}${OPERATION_PATH}`, manifestUrl: `${server.origin}${MANIFEST_PATH}`,
      credentialFile: credentialFile(directory), ...changes,
    });
    const service = embeddingService(configuration, nodeEmbeddingDependencies());
    await body({ service, embedder: service.bound(REPORTED), received, closed: () => closed });
  }));
}

test('over HTTP: the manifest is asked for with the credential of the file, and a stamped answer gives the vectors of the texts', async () => {
  await withService({}, holding(`${CREDENTIAL}\n`), (_request, response, received) => {
    if (received.method === 'GET' && received.path === MANIFEST_PATH) response.end(manifestDocument(REPORTED));
    else embedded(response, received, [STAMP]);
  }, async ({ service, received }) => {
    const manifest = await service.current(NEVER_ABORTED);
    assert.deepEqual(manifest, REPORTED);
    const embedder = service.bound(manifest);
    const vectors = await embedder.documents(['first 1', 'second 2'], NEVER_ABORTED);
    assert.deepEqual(vectors.map((vector) => [...vector]), [float32(vectorOf(1, DIMENSIONS)), float32(vectorOf(2, DIMENSIONS))]);
    assert.deepEqual([...await embedder.query('which 2', NEVER_ABORTED)], float32(vectorOf(2, DIMENSIONS)));
    assert.deepEqual(received.map((request) => [request.method, request.path, request.headers.authorization]), [
      ['GET', MANIFEST_PATH, `Bearer ${CREDENTIAL}`], ['POST', OPERATION_PATH, `Bearer ${CREDENTIAL}`], ['POST', OPERATION_PATH, `Bearer ${CREDENTIAL}`],
    ]);
    assert.deepEqual(received.map((request) => request.headers['content-type']), [undefined, 'application/json', 'application/json']);
    assert.equal(received[1]?.body, JSON.stringify({ model: 'synthetic/model', input: ['document: first 1', 'document: second 2'], encoding_format: 'float' }));
    assert.equal(received[2]?.body, JSON.stringify({ model: 'synthetic/model', input: ['query: which 2'], encoding_format: 'float' }));
  });
});

test('over HTTP: the stamp is the one value of its header: white space around it is no part of it, and two stamps are refused', async () => {
  let stamps: string[] = [];
  await withService({}, holding(CREDENTIAL), (_request, response, received) => embedded(response, received, stamps), async ({ embedder }) => {
    stamps = [`  ${STAMP}\t `];
    assert.equal((await embedder.query('text 1', NEVER_ABORTED)).length, DIMENSIONS);
    stamps = [STAMP, STAMP];
    assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'stamp', stamp: 'other' });
    stamps = [];
    assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'stamp', stamp: 'absent' });
    stamps = [manifestId({ space: { ...REPORTED.space, revision: 'r2' }, details: REPORTED.details })];
    assert.deepEqual(await failureOf(embedder.documents(['text 1'], NEVER_ABORTED)), { kind: 'stamp', stamp: 'other' });
  });
});

test('over HTTP: a redirect is not followed, so the credential reaches no other address', async () => {
  const elsewhere = '/elsewhere';
  await withService({}, holding(CREDENTIAL), (_request, response, received) => {
    if (received.path === elsewhere) embedded(response, received, [STAMP]);
    else response.writeHead(received.method === 'GET' ? 302 : 307, { Location: elsewhere }).end();
  }, async ({ service, embedder, received }) => {
    assert.deepEqual(await failureOf(service.current(NEVER_ABORTED)), { kind: 'status', status: 302 });
    // The reference decodes the answer to a POST of every status below 400; this one has no stamp.
    assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'stamp', stamp: 'absent' });
    assert.deepEqual(received.map((request) => request.path), [MANIFEST_PATH, OPERATION_PATH]);
  });
});

test('over HTTP: an answer larger than its bound is refused, and reading stops: the connection of a body without end is closed', async () => {
  const chunk = Buffer.alloc(16384, ' ');
  let written = 0;
  await withService({ maxResponseBytes: 100000, deadlineMs: 60000 }, holding(CREDENTIAL), (_request, response) => {
    response.writeHead(200, { 'Content-Type': 'application/json', 'X-Embedding-Space': STAMP });
    const more = (): void => {
      while (!response.destroyed) {
        written += chunk.byteLength;
        if (!response.write(chunk)) { response.once('drain', more); return; }
      }
    };
    more();
  }, async ({ embedder, closed }) => {
    assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'response-bound', maxBytes: 100000 });
    assert.equal(await closed(), true);
    assert.ok(written > 100000);
  });
});

/** A gzip stream of `content` whose header holds a comment of `commentBytes` bytes, which a decoder takes in
 *  without giving anything out. */
function gzipWithComment(content: Buffer, commentBytes: number): Buffer {
  const header = Buffer.from([0x1f, 0x8b, 0x08, 0x10, 0, 0, 0, 0, 0, 0xff]);
  const comment = Buffer.concat([Buffer.alloc(commentBytes, 'c'), Buffer.from([0])]);
  const trailer = Buffer.alloc(8);
  trailer.writeUInt32LE(crc32(content), 0);
  trailer.writeUInt32LE(content.byteLength, 4);
  return Buffer.concat([header, comment, deflateRawSync(content), trailer]);
}

test('over HTTP: the bound of an answer is that of the bytes received: a compressed body beyond it is refused though its content is within it, and no compressed body is decoded', async () => {
  const content: Buffer = Buffer.from(embeddingBody([{ index: 0, embedding: [0, 1, 0, 0] }]), 'utf8');
  let body = content;
  let encoding: string | null = null;
  await withService({ maxResponseBytes: 128 }, holding(CREDENTIAL), (_request, response) => {
    response.writeHead(200, { 'Content-Type': 'application/json', 'X-Embedding-Space': STAMP, ...(encoding === null ? {} : { 'Content-Encoding': encoding }) });
    response.end(body);
  }, async ({ embedder, received }) => {
    assert.ok(content.byteLength < 128);
    assert.deepEqual([...await embedder.query('text 1', NEVER_ABORTED)], [0, 1, 0, 0]);
    encoding = 'gzip';
    body = gzipWithComment(content, 4096);
    assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'response-bound', maxBytes: 128 });
    // Within the bound the compressed bytes are the body, and they are no JSON, as for the reference.
    body = gzipWithComment(content, 0);
    assert.ok(body.byteLength <= 128);
    assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'not-json' });
    // The client asks for no compression.
    assert.deepEqual(received.map((request) => request.headers['accept-encoding']), [undefined, undefined, undefined]);
  });
});

/** Ports that the `fetch` of a browser, and of Node, refuses to reach. */
const PORTS_REFUSED_BY_FETCH = [6000, 6566, 6665, 6666, 6667, 6668, 6669, 6697, 10080];

/** Whether the server listens on the port now; false for a port that is in use. */
function listening(server: Server, port: number): Promise<boolean> {
  return new Promise<boolean>((resolve, reject) => {
    server.once('error', (error: NodeJS.ErrnoException) => { if (error.code === 'EADDRINUSE') resolve(false); else reject(error); });
    server.listen(port, '127.0.0.1', () => resolve(true));
  });
}

test('over HTTP: a service on a port that fetch refuses is reached as any other', async () => {
  const server = createHttpServer((request, response) => {
    void bodyOf(request).then((text) => {
      if (request.method === 'GET') response.end(manifestDocument(REPORTED));
      else embedded(response, { method: 'POST', path: String(request.url), headers: request.headers, body: text }, [STAMP]);
    });
  });
  let port: number | null = null;
  for (const candidate of PORTS_REFUSED_BY_FETCH) {
    if (port === null && await listening(server, candidate)) port = candidate;
  }
  assert.ok(port !== null, 'every port that fetch refuses is in use on this host');
  try {
    await withDirectory(async (directory) => {
      const origin = `http://127.0.0.1:${port}`;
      const configuration = reportedConfiguration({ operationUrl: `${origin}${OPERATION_PATH}`, manifestUrl: `${origin}${MANIFEST_PATH}`, credentialFile: fileOf(directory, 'api-key', CREDENTIAL) });
      const service = embeddingService(configuration, nodeEmbeddingDependencies());
      const manifest = await service.current(NEVER_ABORTED);
      assert.deepEqual(manifest, REPORTED);
      assert.deepEqual([...await service.bound(manifest).query('text 3', NEVER_ABORTED)], float32(vectorOf(3, DIMENSIONS)));
    });
  } finally {
    server.closeAllConnections();
    await new Promise<void>((resolve) => { server.close(() => resolve()); });
  }
});

test('over HTTP: a service that does not answer, and one that does not end its answer, within the deadline ends the call as late, and the request is closed', async () => {
  let afterHeaders = false;
  await withService({ deadlineMs: 300 }, holding(CREDENTIAL), (_request, response) => {
    if (!afterHeaders) return;
    response.writeHead(200, { 'Content-Type': 'application/json', 'X-Embedding-Space': STAMP });
    response.write('{"data":[');
  }, async ({ embedder, closed }) => {
    assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'deadline', deadlineMs: 300 });
    assert.equal(await closed(), true);
    afterHeaders = true;
    assert.deepEqual(await failureOf(embedder.documents(['text 1'], NEVER_ABORTED)), { kind: 'deadline', deadlineMs: 300 });
    assert.equal(await closed(), true);
  });
});

test('over HTTP: a call that its caller cancels while the service works ends as cancelled, and the request is closed', async () => {
  const caller = new AbortController();
  await withService({ deadlineMs: 60000 }, holding(CREDENTIAL), () => { caller.abort(); }, async ({ embedder, closed, received }) => {
    assert.deepEqual(await failureOf(embedder.query('text 1', caller.signal)), { kind: 'cancelled' });
    assert.equal(await closed(), true);
    assert.equal(received.length, 1);
  });
});

test('over HTTP: a service that cannot be reached is a failed request', async () => {
  // The port of a listener that has closed: nothing listens there.
  const listener = createServer();
  await new Promise<void>((resolve) => { listener.listen(0, '127.0.0.1', resolve); });
  const { port } = listener.address() as AddressInfo;
  await new Promise<void>((resolve) => { listener.close(() => resolve()); });
  await withDirectory(async (directory) => {
    const configuration = reportedConfiguration({ operationUrl: `http://127.0.0.1:${port}${OPERATION_PATH}`, manifestUrl: `http://127.0.0.1:${port}${MANIFEST_PATH}`, credentialFile: fileOf(directory, 'api-key', CREDENTIAL) });
    const service = embeddingService(configuration, nodeEmbeddingDependencies());
    assert.deepEqual(await failureOf(service.current(NEVER_ABORTED)), { kind: 'transport' });
    assert.deepEqual(await failureOf(service.bound(REPORTED).query('text 1', NEVER_ABORTED)), { kind: 'transport' });
  });
});

const answeringEveryRequest: Handler = (_request, response, received) => embedded(response, received, [STAMP]);

test('the credential file: an empty one sends no Authorization; a link to a file is followed; white space at the end is no part of the credential', async () => {
  const sent = async (credentialFile: CredentialFile): Promise<(string | undefined)[]> => {
    let authorizations: (string | undefined)[] = [];
    await withService({}, credentialFile, answeringEveryRequest, async ({ embedder, received }) => {
      await embedder.query('text 1', NEVER_ABORTED);
      authorizations = received.map((request) => request.headers.authorization);
    });
    return authorizations;
  };
  assert.deepEqual(await sent(holding('')), [undefined]);
  assert.deepEqual(await sent(holding('\n')), [undefined]);
  assert.deepEqual(await sent(holding(`${CREDENTIAL}\n`)), [`Bearer ${CREDENTIAL}`]);
  assert.deepEqual(await sent((directory) => {
    symlinkSync(fileOf(directory, 'managed', `${CREDENTIAL}\n`), join(directory, 'link'));
    return join(directory, 'link');
  }), [`Bearer ${CREDENTIAL}`]);
  // A file of exactly the bound is read.
  assert.deepEqual(await sent(holding(CREDENTIAL + '\n'.repeat(MAX_CREDENTIAL_BYTES - CREDENTIAL.length))), [`Bearer ${CREDENTIAL}`]);
});

test('the credential file: a missing one, a directory, a file beyond the bound and a path that is not absolute are the credential failure, and nothing is sent', async () => {
  const unavailable: CredentialFile[] = [
    (directory) => join(directory, 'missing'),
    (directory) => { mkdirSync(join(directory, 'directory')); return join(directory, 'directory'); },
    (directory) => { mkdirSync(join(directory, 'target')); symlinkSync(join(directory, 'target'), join(directory, 'link')); return join(directory, 'link'); },
    (directory) => { symlinkSync(join(directory, 'missing'), join(directory, 'dangling')); return join(directory, 'dangling'); },
    holding(CREDENTIAL + '\n'.repeat(MAX_CREDENTIAL_BYTES + 1 - CREDENTIAL.length)),
    (directory) => relative(process.cwd(), fileOf(directory, 'api-key', CREDENTIAL)),
  ];
  for (const [place, credentialFile] of unavailable.entries()) {
    await withService({}, credentialFile, answeringEveryRequest, async ({ service, embedder, received }) => {
      assert.deepEqual(await failureOf(service.current(NEVER_ABORTED)), { kind: 'credential', fault: 'unavailable' }, String(place));
      assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'credential', fault: 'unavailable' }, String(place));
      assert.deepEqual(await failureOf(embedder.documents(['text 1'], NEVER_ABORTED)), { kind: 'credential', fault: 'unavailable' }, String(place));
      assert.equal(received.length, 0);
    });
  }
  await withService({}, holding(`${CREDENTIAL}\nsecond line\n`), answeringEveryRequest, async ({ embedder, received }) => {
    assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'credential', fault: 'invalid' });
    assert.equal(received.length, 0);
  });
});
