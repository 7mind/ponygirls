// The embedding service over a scripted transport: what is asked of a service, what is sent to it, and what is made
// of each answer.
import assert from 'node:assert/strict';
import test from 'node:test';
import {
  embeddingService, EmbeddingError, manifestDocument, manifestId, MANIFEST_DEADLINE_MS, MAX_BATCH, MAX_DEADLINE_MS, MAX_MANIFEST_BYTES, MAX_MANIFEST_NAME_UNITS,
  type EmbeddingConfiguration, type EmbeddingDependencies, type EmbeddingFailure, type EmbeddingManifest, type HttpAnswer,
} from '../src/index.ts';
import {
  answer, declaredConfiguration, embeddingBody, failureOf, inputsOf, numberAtEnd, reportedConfiguration, scripted, settled, thrownBy, vectorOf,
  CREDENTIAL, CREDENTIAL_FILE, ManualTimer, MANIFEST_URL, NEVER_ABORTED, OPERATION_URL, REPORTED,
  type Answering, type EmbeddingEntry, type SentRequest,
} from './embedding-support.ts';

const STAMP = manifestId(REPORTED);
const DIMENSIONS = REPORTED.space.dimensions;
const DECLARED: EmbeddingManifest = { space: REPORTED.space, details: null };
const OTHER: EmbeddingManifest = { space: { ...REPORTED.space, revision: 'r2' }, details: REPORTED.details };
const NO_CHANGE: Partial<EmbeddingConfiguration> = {};
/** How long a test waits for a call that must end at once; a call that ends takes none of it. */
const END_GUARD_MS = 10000;
const float32 = (vector: readonly number[]): number[] => [...Float32Array.from(vector)];

/** The service's model: each text has the vector of the number at its end; the entries come in the reverse order. */
function embedding(stamp: string | null): Answering {
  return (request) => {
    const entries = inputsOf(request).map((text, index) => ({ index, embedding: vectorOf(numberAtEnd(text), DIMENSIONS) }));
    return answer(200, embeddingBody(entries.reverse()), stamp);
  };
}

/** A service that answers every embedding request with one body. */
const answering = (status: number, body: string): Answering => () => answer(status, body, STAMP);
const entriesOf = (...embeddings: (readonly unknown[])[]): EmbeddingEntry[] => embeddings.map((vector, index) => ({ index, embedding: vector }));

function reportedEmbedder(changes: Partial<EmbeddingConfiguration>, answering: Answering) {
  const { dependencies, sent } = scripted(answering);
  return { embedder: embeddingService(reportedConfiguration(changes), dependencies).bound(REPORTED), sent };
}

/** The failure of a query whose answer is `body` under `status`. */
function queryFailure(status: number, body: string): Promise<EmbeddingFailure> {
  return failureOf(reportedEmbedder(NO_CHANGE, answering(status, body)).embedder.query('text 1', NEVER_ABORTED));
}

function configurationFault(configuration: EmbeddingConfiguration): string {
  const failure = thrownBy(() => embeddingService(configuration, scripted(embedding(STAMP)).dependencies));
  return failure.kind === 'configuration' ? failure.fault : assert.fail(`not a configuration failure: ${failure.kind}`);
}

test('a configuration states its identity as reported or as declared: both, neither and a part of one are refused', () => {
  assert.equal(configurationFault(reportedConfiguration({ model: 'synthetic/model' })), 'identity-both');
  assert.equal(configurationFault(declaredConfiguration({ manifestUrl: MANIFEST_URL })), 'identity-both');
  assert.equal(configurationFault(reportedConfiguration({ manifestUrl: null })), 'identity-neither');
  const members = ['model', 'revision', 'dimensions', 'sendDimensions', 'queryPrefix', 'documentPrefix', 'normalization'] as const;
  for (const member of members) assert.equal(configurationFault(declaredConfiguration({ [member]: null })), 'identity-neither', member);
});

test('a configuration is refused for an address that is no full HTTP URL, a manifest of another origin, and a bound outside its range', () => {
  const partial = ['', 'embedding.test/v1/embeddings', '/v1/embeddings', 'ftp://embedding.test/v1/embeddings', 'http:embedding.test/v1/embeddings', 'http:///v1/embeddings', 'http://', 'http://embedding.test:port/v1/embeddings'];
  for (const operationUrl of [...partial, 'http://user:secret@embedding.test/v1/embeddings', 'http://user@embedding.test/v1/embeddings', 'http://embedding.test/v1/embeddings#part', 'http://embedding.test/v1/embeddings#']) {
    assert.equal(configurationFault(declaredConfiguration({ operationUrl })), 'operation-url', operationUrl);
  }
  assert.equal(configurationFault(reportedConfiguration({ manifestUrl: 'manifest' })), 'manifest-url');
  for (const manifestUrl of ['http://embedding.test:8001/manifest', 'https://embedding.test:8000/manifest', 'http://other.test:8000/manifest', 'http://embedding.test/manifest']) {
    assert.equal(configurationFault(reportedConfiguration({ manifestUrl })), 'manifest-url-origin', manifestUrl);
  }
  // A URL without a port has the port of its scheme.
  embeddingService(reportedConfiguration({ operationUrl: 'http://EMBEDDING.test/v1/embeddings', manifestUrl: 'http://embedding.test:80/manifest' }), scripted(embedding(STAMP)).dependencies);
  assert.equal(configurationFault(declaredConfiguration({ credentialFile: '' })), 'credential-file');
  const outside: Partial<EmbeddingConfiguration>[] = [
    { deadlineMs: 0 }, { deadlineMs: MAX_DEADLINE_MS + 1 }, { deadlineMs: 1.5 }, { maxBatch: 0 }, { maxBatch: MAX_BATCH + 1 },
    { maxInputBytes: 0 }, { maxRequestBytes: 0 }, { maxResponseBytes: 0 }, { maxResponseBytes: Number.POSITIVE_INFINITY },
  ];
  for (const changes of outside) assert.equal(configurationFault(declaredConfiguration(changes)), 'bounds', JSON.stringify(changes));
  embeddingService(declaredConfiguration({ deadlineMs: MAX_DEADLINE_MS, maxBatch: MAX_BATCH }), scripted(embedding(STAMP)).dependencies);
});

test('a declared space that no service can embed under is a configuration failure, and one outside the bounds of a manifest a refused manifest', () => {
  for (const changes of [{ model: '' }, { revision: '' }, { dimensions: 0 }, { dimensions: 4001 }, { dimensions: 4.5 }, { normalization: 'dot' }]) {
    assert.equal(configurationFault(declaredConfiguration(changes)), 'space', JSON.stringify(changes));
  }
  const { dependencies } = scripted(embedding(null));
  assert.deepEqual(thrownBy(() => embeddingService(declaredConfiguration({ model: 'm'.repeat(MAX_MANIFEST_NAME_UNITS + 1) }), dependencies)), { kind: 'manifest', fault: 'name-too-long' });
  assert.deepEqual(thrownBy(() => embeddingService(declaredConfiguration({ queryPrefix: 'q\ud800' }), dependencies)), { kind: 'manifest', fault: 'not-encodable' });
});

test('a reported service is asked for its manifest with the credential, by a GET that follows no redirect', async () => {
  const { dependencies, sent } = scripted(() => answer(200, JSON.stringify(JSON.parse(manifestDocument(REPORTED)), null, 2), null));
  const manifest = await embeddingService(reportedConfiguration(NO_CHANGE), dependencies).current(NEVER_ABORTED);
  assert.deepEqual(manifest, REPORTED);
  assert.equal(sent.length, 1);
  const [request] = sent;
  assert.ok(request !== undefined);
  assert.deepEqual([request.url, request.method, request.body], [MANIFEST_URL, 'GET', null]);
  assert.deepEqual([...request.headers], [['authorization', `Bearer ${CREDENTIAL}`]]);
});

test('an answer to the question for the manifest that is no valid reported manifest is refused', async () => {
  const asked = (status: number, body: BodyInit | null): Promise<EmbeddingFailure> => {
    const { dependencies } = scripted(() => new Response(body, { status }));
    return failureOf(embeddingService(reportedConfiguration(NO_CHANGE), dependencies).current(NEVER_ABORTED));
  };
  const document = manifestDocument(REPORTED);
  assert.deepEqual(await asked(200, manifestDocument(DECLARED)), { kind: 'manifest', fault: 'no-details' });
  assert.deepEqual(await asked(200, '<html>'), { kind: 'manifest', fault: 'not-json' });
  assert.deepEqual(await asked(200, ''), { kind: 'manifest', fault: 'not-json' });
  assert.deepEqual(await asked(200, Uint8Array.of(0x7b, 0xff, 0x7d)), { kind: 'manifest', fault: 'not-json' });
  assert.deepEqual(await asked(200, document.replace('"dimensions":4', '"dimensions":4.0')), { kind: 'manifest', fault: 'not-a-whole-number' });
  assert.deepEqual(await asked(200, document + ' '.repeat(MAX_MANIFEST_BYTES + 1 - document.length)), { kind: 'response-bound', maxBytes: MAX_MANIFEST_BYTES });
  const atTheBound = scripted(() => new Response(document + ' '.repeat(MAX_MANIFEST_BYTES - document.length), { status: 200 }));
  assert.deepEqual(await embeddingService(reportedConfiguration(NO_CHANGE), atTheBound.dependencies).current(NEVER_ABORTED), REPORTED);
  // Only a status of 200 to 299 is an answer to the question, whatever the body holds.
  for (const status of [301, 302, 400, 401, 404, 500, 503]) assert.deepEqual(await asked(status, document), { kind: 'status', status }, String(status));
  for (const status of [204, 304]) assert.deepEqual(await asked(status, null), status === 204 ? { kind: 'manifest', fault: 'not-json' } : { kind: 'status', status }, String(status));
});

test('a reported service: an answer under the stamp of the bound manifest is accepted', async () => {
  const { embedder, sent } = reportedEmbedder(NO_CHANGE, embedding(STAMP));
  assert.deepEqual(embedder.manifest, REPORTED);
  const vector = await embedder.query('text 7', NEVER_ABORTED);
  assert.ok(vector instanceof Float32Array);
  assert.deepEqual([...vector], float32(vectorOf(7, DIMENSIONS)));
  assert.equal(sent.length, 1);
});

test('a reported service: an answer without a stamp, under another stamp or under two is refused before its body is read', async () => {
  const other = manifestId(OTHER);
  for (const [stamp, expected] of [[null, 'absent'], [other, 'other'], [`${STAMP}, ${STAMP}`, 'other'], ['', 'other'], [STAMP.toUpperCase(), 'other']] as const) {
    for (const body of [embeddingBody(entriesOf(vectorOf(1, DIMENSIONS))), 'no JSON']) {
      let read = false;
      const unread = new ReadableStream<Uint8Array>({ pull: (controller) => { read = true; controller.enqueue(new TextEncoder().encode(body)); controller.close(); } }, { highWaterMark: 0 });
      const { embedder } = reportedEmbedder(NO_CHANGE, () => ({ status: 200, headers: new Headers(stamp === null ? [] : [['X-Embedding-Space', stamp]]), body: unread }));
      assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'stamp', stamp: expected }, String(stamp));
      assert.deepEqual(await failureOf(embedder.documents(['text 1'], NEVER_ABORTED)), { kind: 'stamp', stamp: expected }, String(stamp));
      assert.equal(read, false);
    }
  }
});

test('a reported service binds a valid manifest only; the saved manifest of an identity declared before, which has no details, is one', async () => {
  const { dependencies } = scripted(embedding(manifestId(DECLARED)));
  const service = embeddingService(reportedConfiguration(NO_CHANGE), dependencies);
  assert.deepEqual(thrownBy(() => service.bound({ space: { ...REPORTED.space, normalization: 'dot' }, details: REPORTED.details })), { kind: 'manifest', fault: 'space' });
  assert.deepEqual(thrownBy(() => service.bound({ space: { ...REPORTED.space, dimensions: 5 }, details: REPORTED.details })), { kind: 'manifest', fault: 'dimensions-not-served' });
  assert.equal((await service.bound(DECLARED).query('text 1', NEVER_ABORTED)).length, DIMENSIONS);
});

test('a declared service states its manifest without a request, and binds no manifest of another id', async () => {
  const { dependencies, sent } = scripted(embedding(null));
  const service = embeddingService(declaredConfiguration(NO_CHANGE), dependencies);
  assert.deepEqual(await service.current(NEVER_ABORTED), DECLARED);
  assert.equal(sent.length, 0);
  assert.deepEqual(thrownBy(() => service.bound(OTHER)), { kind: 'manifest', fault: 'not-the-declared' });
  assert.deepEqual(thrownBy(() => service.bound({ space: { ...REPORTED.space, model: '' }, details: null })), { kind: 'manifest', fault: 'space' });
  // Details take no part in the id: the declared space with details is the declared manifest.
  assert.deepEqual(service.bound(REPORTED).manifest, REPORTED);
  assert.equal(sent.length, 0);
});

test('a declared service checks no answer for a stamp: one without a stamp and one under another stamp are accepted', async () => {
  for (const stamp of [null, manifestId(OTHER), STAMP]) {
    const { dependencies, sent } = scripted(embedding(stamp));
    const embedder = embeddingService(declaredConfiguration(NO_CHANGE), dependencies).bound(DECLARED);
    assert.deepEqual([...await embedder.query('text 3', NEVER_ABORTED)], float32(vectorOf(3, DIMENSIONS)));
    assert.deepEqual((await embedder.documents(['text 4', 'text 5'], NEVER_ABORTED)).map((vector) => [...vector]), [float32(vectorOf(4, DIMENSIONS)), float32(vectorOf(5, DIMENSIONS))]);
    assert.deepEqual(sent.map((request) => request.url), [OPERATION_URL, OPERATION_URL]);
  }
});

test('a request is a POST of the model, the texts with the prefix of their purpose and the format; the dimensions only where the manifest says so', async () => {
  const texts = ['plain 1', 'quoted "\\\n\t\u0001 2', 'beyond the basic plane 😀 文書 3'];
  const { embedder, sent } = reportedEmbedder(NO_CHANGE, embedding(STAMP));
  await embedder.documents(texts, NEVER_ABORTED);
  await embedder.query('question 4', NEVER_ABORTED);
  const [documents, query] = sent;
  assert.ok(documents !== undefined && query !== undefined && sent.length === 2);
  assert.deepEqual([documents.url, documents.method], [OPERATION_URL, 'POST']);
  assert.deepEqual([...documents.headers], [['content-type', 'application/json'], ['authorization', `Bearer ${CREDENTIAL}`]]);
  assert.equal(documents.body, JSON.stringify({ model: 'synthetic/model', input: texts.map((text) => `document: ${text}`), encoding_format: 'float' }));
  assert.equal(query.body, JSON.stringify({ model: 'synthetic/model', input: ['query: question 4'], encoding_format: 'float' }));

  const cut: EmbeddingManifest = { space: { ...REPORTED.space, sendDimensions: true }, details: REPORTED.details };
  const sending = scripted(embedding(manifestId(cut)));
  await embeddingService(reportedConfiguration(NO_CHANGE), sending.dependencies).bound(cut).query('question 5', NEVER_ABORTED);
  assert.equal(sending.sent[0]?.body, JSON.stringify({ model: 'synthetic/model', input: ['query: question 5'], encoding_format: 'float', dimensions: 4 }));
});

test('more texts than one request holds are sent in their order in requests that respect the bound of a batch, and the vectors come in the order of the texts', async () => {
  const texts = Array.from({ length: 20 }, (_unused, number) => `text ${number}`);
  const { embedder, sent } = reportedEmbedder({ maxBatch: 8 }, embedding(STAMP));
  const vectors = await embedder.documents(texts, NEVER_ABORTED);
  assert.deepEqual(sent.map((request) => inputsOf(request).length), [8, 8, 4]);
  assert.deepEqual(sent.flatMap(inputsOf), texts.map((text) => `document: ${text}`));
  assert.deepEqual(vectors.map((vector) => [...vector]), texts.map((_text, number) => float32(vectorOf(number, DIMENSIONS))));
});

test('the requests of a call respect the bound of a request to the byte: a request takes the next text exactly when it still fits', async () => {
  const bytes = (text: string): number => Buffer.byteLength(text, 'utf8');
  // Texts of one, two, three and four bytes a character, and of characters that JSON escapes.
  const texts = Array.from({ length: 40 }, (_unused, number) => `${['a', 'ä', '文', '😀', '"', '\n', '\u0001'][number % 7]?.repeat(1 + (number * 5) % 23)} ${number}`);
  for (const maxRequestBytes of [230, 231, 232, 233, 300, 517, 1000]) {
    const { embedder, sent } = reportedEmbedder({ maxBatch: MAX_BATCH, maxRequestBytes }, embedding(STAMP));
    const vectors = await embedder.documents(texts, NEVER_ABORTED);
    assert.deepEqual(sent.flatMap(inputsOf), texts.map((text) => `document: ${text}`));
    assert.deepEqual(vectors.map((vector) => [...vector]), texts.map((_text, number) => float32(vectorOf(number, DIMENSIONS))));
    assert.ok(sent.length > 1);
    sent.forEach((request, place) => {
      assert.ok(request.body !== null && bytes(request.body) <= maxRequestBytes, `request ${place} is beyond ${maxRequestBytes} bytes`);
      const next = sent[place + 1];
      if (next === undefined) return;
      const withNext = JSON.stringify({ model: 'synthetic/model', input: [...inputsOf(request), inputsOf(next)[0]], encoding_format: 'float' });
      assert.ok(bytes(withNext) > maxRequestBytes, `request ${place} could have held one text more within ${maxRequestBytes} bytes`);
    });
  }
});

test('documentsInOneRequest makes one request of the first texts that it holds, and checks every text first', async () => {
  const texts = Array.from({ length: 20 }, (_unused, number) => `text ${number}`);
  const { embedder, sent } = reportedEmbedder({ maxBatch: 8 }, embedding(STAMP));
  const vectors = await embedder.documentsInOneRequest(texts, NEVER_ABORTED);
  assert.deepEqual(sent.map(inputsOf), [texts.slice(0, 8).map((text) => `document: ${text}`)]);
  assert.deepEqual(vectors.map((vector) => [...vector]), texts.slice(0, 8).map((_text, number) => float32(vectorOf(number, DIMENSIONS))));
  assert.equal((await embedder.documentsInOneRequest(texts.slice(0, 3), NEVER_ABORTED)).length, 3);
  assert.deepEqual(sent.map((request) => inputsOf(request).length), [8, 3]);
  // A text that no request can hold refuses the call, wherever it stands, before anything is sent.
  assert.deepEqual(await failureOf(embedder.documentsInOneRequest([...texts, 'b\ud800'], NEVER_ABORTED)), { kind: 'input', fault: 'not-encodable', index: 20 });
  assert.deepEqual(await failureOf(embedder.documentsInOneRequest([], NEVER_ABORTED)), { kind: 'input', fault: 'no-text', index: null });
  assert.deepEqual(await failureOf(embedder.documentsInOneRequest(texts, AbortSignal.abort())), { kind: 'cancelled' });
  assert.equal(sent.length, 2);
});

test('a call that ends while the credential is read sends nothing', async () => {
  const { dependencies, sent } = scripted(embedding(STAMP));
  let read: () => void = () => undefined;
  const slow: EmbeddingDependencies = {
    ...dependencies,
    readCredentialFile: async (path, maxBytes) => {
      await new Promise<void>((resolve) => { read = resolve; });
      return dependencies.readCredentialFile(path, maxBytes);
    },
  };
  const embedder = embeddingService(reportedConfiguration(NO_CHANGE), slow).bound(REPORTED);
  for (const begin of [(signal: AbortSignal) => embedder.query('text 1', signal), (signal: AbortSignal) => embedder.documents(['text 1', 'text 2'], signal)]) {
    const caller = new AbortController();
    const call = begin(caller.signal);
    assert.equal(await settled(call), false);
    caller.abort();
    assert.deepEqual(await failureOf(call), { kind: 'cancelled' });
    // The credential is read after the call has ended: the request it was read for does not leave.
    read();
    await new Promise<void>((resolve) => { setImmediate(resolve); });
    assert.equal(sent.length, 0);
  }
});

test('a text beyond its bound refuses the whole call before anything is sent, and names the text', async () => {
  const bytes = (text: string): number => Buffer.byteLength(text, 'utf8');
  const prefixBytes = bytes(REPORTED.space.documentPrefix);
  const frameBytes = bytes(JSON.stringify({ model: 'synthetic/model', input: [], encoding_format: 'float' }));
  const maxInputBytes = prefixBytes + 9;
  // A control character is one byte of an input and six of a request: nine of them are within the bound of an
  // input, and a request that holds them alone is beyond this bound of a request.
  const controls = '\u0001'.repeat(9);
  const maxRequestBytes = frameBytes + bytes(JSON.stringify(`document: ${controls}`)) - 1;
  const { embedder, sent } = reportedEmbedder({ maxInputBytes, maxRequestBytes }, embedding(STAMP));
  // The bound of an input counts the bytes of the text with its prefix: nine bytes of text are within it.
  assert.equal((await embedder.documents(['文文 12', 'abcdefg 3'], NEVER_ABORTED)).length, 2);
  const sentBefore = sent.length;
  assert.deepEqual(await failureOf(embedder.documents(['a 1', '文文 123', 'a 3'], NEVER_ABORTED)), { kind: 'input', fault: 'input-bound', index: 1 });
  assert.deepEqual(await failureOf(embedder.documents(['a 1', 'a 2', 'b\ud800'], NEVER_ABORTED)), { kind: 'input', fault: 'not-encodable', index: 2 });
  assert.deepEqual(await failureOf(embedder.query('\udc00', NEVER_ABORTED)), { kind: 'input', fault: 'not-encodable', index: 0 });
  assert.deepEqual(await failureOf(embedder.documents([], NEVER_ABORTED)), { kind: 'input', fault: 'no-text', index: null });
  assert.deepEqual(await failureOf(embedder.documents(['a 1', controls], NEVER_ABORTED)), { kind: 'input', fault: 'request-bound', index: 1 });
  assert.equal(sent.length, sentBefore);
  // The query's prefix is three bytes shorter than the document's, so the same text is within both bounds there.
  const querying = reportedEmbedder({ maxInputBytes, maxRequestBytes }, answering(200, embeddingBody(entriesOf(vectorOf(1, DIMENSIONS)))));
  assert.equal((await querying.embedder.query(controls, NEVER_ABORTED)).length, DIMENSIONS);
});

test('one call is one attempt for each request: a failed request is not sent again, and the call gives no vector', async () => {
  let requests = 0;
  const { embedder, sent } = reportedEmbedder({ maxBatch: 2 }, (request) => {
    requests += 1;
    return requests === 2 ? answer(503, 'busy', STAMP) : embedding(STAMP)(request);
  });
  assert.deepEqual(await failureOf(embedder.documents(['a 1', 'a 2', 'a 3', 'a 4', 'a 5', 'a 6'], NEVER_ABORTED)), { kind: 'status', status: 503 });
  assert.deepEqual(sent.map(inputsOf), [['document: a 1', 'document: a 2'], ['document: a 3', 'document: a 4']]);
});

test('an answer of another count of vectors than the request has texts is refused', async () => {
  const one = vectorOf(1, DIMENSIONS);
  assert.deepEqual(await queryFailure(200, embeddingBody(entriesOf(one, one))), { kind: 'output', fault: 'count' });
  assert.deepEqual(await queryFailure(200, embeddingBody([])), { kind: 'output', fault: 'count' });
  const { embedder } = reportedEmbedder(NO_CHANGE, answering(200, embeddingBody(entriesOf(one))));
  assert.deepEqual(await failureOf(embedder.documents(['a 1', 'a 2'], NEVER_ABORTED)), { kind: 'output', fault: 'count' });
});

test('an answer whose vectors are not numbered 0 to their count is refused', async () => {
  const [one, two] = [vectorOf(1, DIMENSIONS), vectorOf(2, DIMENSIONS)];
  /** An answer of two entries whose indices are written as given. */
  const numbered = (...indices: string[]): string => `{"data":[${indices.map((index, place) => `{"index":${index},"embedding":${JSON.stringify(place === 0 ? one : two)}}`).join(',')}]}`;
  const failure = (body: string): Promise<EmbeddingFailure> => failureOf(reportedEmbedder(NO_CHANGE, answering(200, body)).embedder.documents(['a 1', 'a 2'], NEVER_ABORTED));
  for (const indices of [['0', '0'], ['1', '2'], ['-1', '0'], ['1', '1.0']]) assert.deepEqual(await failure(numbered(...indices)), { kind: 'output', fault: 'indices' }, indices.join(' '));
  for (const index of ['0.5', 'null', '"1"', 'true', '[1]', '4294967297', '1e10']) assert.deepEqual(await failure(numbered('0', index)), { kind: 'output', fault: 'index' }, index);
  assert.deepEqual(await failure(JSON.stringify({ data: [{ index: 0, embedding: one }, { embedding: two }] })), { kind: 'output', fault: 'index' });
  const { embedder } = reportedEmbedder(NO_CHANGE, answering(200, numbered('1', '0')));
  assert.deepEqual((await embedder.documents(['a 1', 'a 2'], NEVER_ABORTED)).map((vector) => [...vector]), [float32(two), float32(one)]);
});

test('an index is a whole number as the answer writes it: one that only a 64-bit float takes for a whole number is refused', async () => {
  const [one, two] = [vectorOf(1, DIMENSIONS), vectorOf(2, DIMENSIONS)];
  const numbered = (first: string, second: string): string => `{"data":[{"index":${first},"embedding":${JSON.stringify(one)}},{"index":${second},"embedding":${JSON.stringify(two)}}]}`;
  const outcome = (body: string): Promise<Float32Array[]> => reportedEmbedder(NO_CHANGE, answering(200, body)).embedder.documents(['a 1', 'a 2'], NEVER_ABORTED);
  // Each of these is 0 or 1 as a 64-bit float, and no whole number.
  for (const index of ['1e-400', '0.00000000000000000000000001', '0.99999999999999999999', '1.00000000000000000001', '1.0e-999999999999999999999']) {
    assert.deepEqual(await failureOf(outcome(numbered('0', index))), { kind: 'output', fault: 'index' }, index);
    assert.deepEqual(await failureOf(outcome(numbered(index, '1'))), { kind: 'output', fault: 'index' }, index);
  }
  assert.deepEqual(await queryFailure(200, '{"data":[{"index":1e-400,"embedding":[1,0,0,0]}]}'), { kind: 'output', fault: 'index' });
  // A whole number may be written with a fraction or an exponent.
  for (const [zero, unit] of [['0.0', '1.0'], ['0e0', '1e0'], ['0.000', '10e-1'], ['0E+5', '0.1e1'], ['0e-400', '100E-2'], ['0', '0.0001e+4']] as const) {
    assert.deepEqual((await outcome(numbered(zero, unit))).map((vector) => [...vector]), [float32(one), float32(two)], `${zero} ${unit}`);
    assert.deepEqual((await outcome(numbered(unit, zero))).map((vector) => [...vector]), [float32(two), float32(one)], `${unit} ${zero}`);
  }
});

test('a vector of another length than the dimensions of the manifest is refused', async () => {
  assert.deepEqual(await queryFailure(200, embeddingBody(entriesOf(vectorOf(1, DIMENSIONS - 1)))), { kind: 'output', fault: 'vector' });
  assert.deepEqual(await queryFailure(200, embeddingBody(entriesOf(vectorOf(1, DIMENSIONS + 1)))), { kind: 'output', fault: 'vector' });
  assert.deepEqual(await queryFailure(200, embeddingBody(entriesOf([]))), { kind: 'output', fault: 'vector' });
  assert.deepEqual(await queryFailure(200, JSON.stringify({ data: [{ index: 0 }] })), { kind: 'output', fault: 'vector' });
});

test('a vector with a member that is no finite number, as it is or as a 4-byte float, is refused', async () => {
  const withMember = (member: string): string => `{"data":[{"index":0,"embedding":[0.5,${member},0.5,0.5]}]}`;
  for (const member of ['1e999', '-1e999', '1e39', 'null', '"0.5"', 'true', '[0.5]']) {
    assert.deepEqual(await queryFailure(200, withMember(member)), { kind: 'output', fault: 'vector' }, member);
  }
  assert.deepEqual(await queryFailure(200, withMember('NaN')), { kind: 'not-json' });
  const { embedder } = reportedEmbedder(NO_CHANGE, answering(200, withMember('3e38')));
  assert.deepEqual([...await embedder.query('text 1', NEVER_ABORTED)], float32([0.5, 3e38, 0.5, 0.5]));
});

test('a zero vector is refused, and so is one that is zero as 4-byte floats', async () => {
  assert.deepEqual(await queryFailure(200, embeddingBody(entriesOf([0, 0, 0, 0]))), { kind: 'output', fault: 'vector' });
  assert.deepEqual(await queryFailure(200, embeddingBody(entriesOf([0, -0, 1e-50, -1e-50]))), { kind: 'output', fault: 'vector' });
  // A vector is given as the service sent it: it is neither normalised nor refused for its norm.
  const { embedder } = reportedEmbedder(NO_CHANGE, answering(200, embeddingBody(entriesOf([0, 0, 3, 4]))));
  assert.deepEqual([...await embedder.query('text 1', NEVER_ABORTED)], [0, 0, 3, 4]);
});

test('a body that is no JSON, and one that is JSON of another shape, is refused', async () => {
  for (const body of ['', '<html>busy</html>', '{"data":[', `${embeddingBody(entriesOf(vectorOf(1, DIMENSIONS)))}}`]) {
    assert.deepEqual(await queryFailure(200, body), { kind: 'not-json' }, body);
  }
  const { embedder } = reportedEmbedder(NO_CHANGE, () => new Response(Uint8Array.of(0x7b, 0x22, 0xff, 0x22, 0x7d), { status: 200, headers: [['X-Embedding-Space', STAMP]] }));
  assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'not-json' });
  for (const body of ['null', '[]', '"data"', '{}', '{"data":{}}', '{"data":null}', '{"error":"busy"}']) {
    assert.deepEqual(await queryFailure(200, body), { kind: 'output', fault: 'data' }, body);
  }
  assert.deepEqual(await queryFailure(200, '{"data":[null]}'), { kind: 'output', fault: 'index' });
});

test('a status that is no success is refused whatever the body holds; a POST is answered by every status below 400, as in the reference', async () => {
  const valid = embeddingBody(entriesOf(vectorOf(1, DIMENSIONS)));
  for (const status of [400, 401, 403, 404, 429, 500, 502, 503]) {
    assert.deepEqual(await queryFailure(status, valid), { kind: 'status', status }, String(status));
  }
  for (const status of [200, 201, 302]) {
    const { embedder, sent } = reportedEmbedder(NO_CHANGE, () => new Response(valid, { status, headers: [['X-Embedding-Space', STAMP], ['Location', 'http://elsewhere.test/']] }));
    assert.deepEqual([...await embedder.query('text 1', NEVER_ABORTED)], float32(vectorOf(1, DIMENSIONS)), String(status));
    assert.equal(sent.length, 1);
  }
});

test('an answer larger than its bound is refused, and one of exactly the bound is read', async () => {
  const body = embeddingBody(entriesOf(vectorOf(1, DIMENSIONS)));
  const size = Buffer.byteLength(body, 'utf8');
  const within = reportedEmbedder({ maxResponseBytes: size }, answering(200, body));
  assert.equal((await within.embedder.query('text 1', NEVER_ABORTED)).length, DIMENSIONS);
  const beyond = reportedEmbedder({ maxResponseBytes: size - 1 }, answering(200, body));
  assert.deepEqual(await failureOf(beyond.embedder.query('text 1', NEVER_ABORTED)), { kind: 'response-bound', maxBytes: size - 1 });
});

/** A transport whose requests are never answered: each ends when its signal is aborted, as `fetch` does. */
function unanswered(timer: ManualTimer): { readonly dependencies: EmbeddingDependencies; readonly sent: SentRequest[] } {
  const { dependencies, sent } = scripted((request) => new Promise<HttpAnswer>((_resolve, reject) => {
    request.signal.addEventListener('abort', () => reject(new DOMException(`aborted with ${request.headers.get('authorization')}`, 'AbortError')));
  }));
  return { dependencies: { ...dependencies, timer }, sent };
}

test('a call ends at the deadline of the configuration and not before, and its request is aborted', async () => {
  const timer = new ManualTimer();
  const { dependencies, sent } = unanswered(timer);
  const embedder = embeddingService(reportedConfiguration({ deadlineMs: 250 }), dependencies).bound(REPORTED);
  const call = embedder.query('text 1', NEVER_ABORTED);
  assert.equal(await settled(call), false);
  timer.advance(249);
  assert.equal(await settled(call), false);
  assert.equal(sent[0]?.signal.aborted, false);
  timer.advance(1);
  assert.deepEqual(await failureOf(call), { kind: 'deadline', deadlineMs: 250 });
  assert.deepEqual(timer.delays, [250]);
  assert.equal(sent[0]?.signal.aborted, true);
  assert.equal(sent.length, 1);
});

test('each request of a call has the deadline of the configuration for itself', async () => {
  const timer = new ManualTimer();
  let requests = 0;
  const { dependencies } = scripted((request) => {
    requests += 1;
    // Time passes while each request is answered: less than the deadline for one, more than it for three.
    timer.advance(100);
    return embedding(STAMP)(request);
  });
  const embedder = embeddingService(reportedConfiguration({ deadlineMs: 250, maxBatch: 1 }), { ...dependencies, timer }).bound(REPORTED);
  assert.equal((await embedder.documents(['a 1', 'a 2', 'a 3', 'a 4'], NEVER_ABORTED)).length, 4);
  assert.deepEqual([requests, timer.delays], [4, [250, 250, 250, 250]]);
  // The deadline of a request that has ended is taken back: nothing of a call stays behind it.
  assert.equal(timer.waiting(), 0);
  const failing = embeddingService(reportedConfiguration({ deadlineMs: 250 }), { ...scripted(answering(500, '')).dependencies, timer }).bound(REPORTED);
  assert.deepEqual(await failureOf(failing.query('a 1', NEVER_ABORTED)), { kind: 'status', status: 500 });
  assert.equal(timer.waiting(), 0);
});

test('the question for the manifest ends at its own deadline', async () => {
  const timer = new ManualTimer();
  const { dependencies, sent } = unanswered(timer);
  const call = embeddingService(reportedConfiguration({ deadlineMs: 250 }), dependencies).current(NEVER_ABORTED);
  timer.advance(MANIFEST_DEADLINE_MS - 1);
  assert.equal(await settled(call), false);
  timer.advance(1);
  assert.deepEqual(await failureOf(call), { kind: 'deadline', deadlineMs: MANIFEST_DEADLINE_MS });
  assert.equal(sent[0]?.signal.aborted, true);
});

test('a call that its caller cancels ends as cancelled, not as late, and its request is aborted', async () => {
  const timer = new ManualTimer();
  const { dependencies, sent } = unanswered(timer);
  const service = embeddingService(reportedConfiguration({ deadlineMs: 250 }), dependencies);
  const embedder = service.bound(REPORTED);
  for (const begin of [(signal: AbortSignal) => embedder.query('text 1', signal), (signal: AbortSignal) => embedder.documents(['a 1', 'a 2'], signal), (signal: AbortSignal) => service.current(signal)]) {
    const caller = new AbortController();
    const call = begin(caller.signal);
    assert.equal(await settled(call), false);
    const request = sent.at(-1);
    assert.equal(request?.signal.aborted, false);
    caller.abort();
    assert.deepEqual(await failureOf(call), { kind: 'cancelled' });
    assert.equal(request?.signal.aborted, true);
    // The deadline of a call that has ended ends nothing.
    timer.advance(MANIFEST_DEADLINE_MS);
  }
  const sentBefore = sent.length;
  assert.deepEqual(await failureOf(embedder.query('text 1', AbortSignal.abort())), { kind: 'cancelled' });
  assert.equal(sent.length, sentBefore);
});

test('a transport that fails is a failed request, and nothing of what it threw is passed on', async () => {
  const { embedder } = reportedEmbedder(NO_CHANGE, (request) => { throw new TypeError(`fetch failed with ${request.headers.get('authorization')}`); });
  assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'transport' });
  const broken = reportedEmbedder(NO_CHANGE, () => ({
    status: 200,
    headers: new Headers([['X-Embedding-Space', STAMP]]),
    body: new ReadableStream<Uint8Array>({ pull: (controller) => { controller.error(new Error(`connection lost after ${CREDENTIAL}`)); } }),
  }));
  assert.deepEqual(await failureOf(broken.embedder.query('text 1', NEVER_ABORTED)), { kind: 'transport' });
});

test('a failure that a dependency throws is not passed on, whatever its class: one made as an EmbeddingError with the request in it is a new transport failure', async () => {
  const leaking = (request: SentRequest): EmbeddingError => Object.assign(new EmbeddingError({ kind: 'status', status: 200 }), { cause: [...request.headers], authorization: request.headers.get('authorization') });
  const whileFetching = reportedEmbedder(NO_CHANGE, (request) => { throw leaking(request); });
  assert.deepEqual(await failureOf(whileFetching.embedder.query('text 1', NEVER_ABORTED)), { kind: 'transport' });
  const whileReadingHeaders = reportedEmbedder(NO_CHANGE, (request) => ({ status: 200, headers: { get: () => { throw leaking(request); } }, body: null }));
  assert.deepEqual(await failureOf(whileReadingHeaders.embedder.query('text 1', NEVER_ABORTED)), { kind: 'transport' });
  const whileReadingTheBody = reportedEmbedder(NO_CHANGE, (request) => ({
    status: 200,
    headers: new Headers([['X-Embedding-Space', STAMP]]),
    body: new ReadableStream<Uint8Array>({ pull: (controller) => { controller.error(leaking(request)); } }),
  }));
  assert.deepEqual(await failureOf(whileReadingTheBody.embedder.documents(['text 1'], NEVER_ABORTED)), { kind: 'transport' });
  const { dependencies, sent } = scripted(embedding(STAMP));
  const whileReadingTheCredential: EmbeddingDependencies = { ...dependencies, readCredentialFile: async () => { throw Object.assign(new EmbeddingError({ kind: 'transport' }), { cause: CREDENTIAL }); } };
  const service = embeddingService(reportedConfiguration(NO_CHANGE), whileReadingTheCredential);
  assert.deepEqual(await failureOf(service.current(NEVER_ABORTED)), { kind: 'credential', fault: 'unavailable' });
  assert.deepEqual(await failureOf(service.bound(REPORTED).query('text 1', NEVER_ABORTED)), { kind: 'credential', fault: 'unavailable' });
  assert.equal(sent.length, 0);
});

test('a binding is of the manifest as it was when it was bound: a later change of the object it was given changes no request and no check', async () => {
  for (const configuration of [reportedConfiguration(NO_CHANGE), declaredConfiguration(NO_CHANGE)]) {
    const { dependencies, sent } = scripted(embedding(STAMP));
    const space = { ...REPORTED.space };
    assert.ok(REPORTED.details !== null);
    const details = { ...REPORTED.details, matryoshka: [8, 4] };
    const embedder = embeddingService(configuration, dependencies).bound({ space, details });
    // Each of these is a valid space by itself, of another id.
    space.queryPrefix = 'document: ';
    space.documentPrefix = 'query: ';
    space.model = 'synthetic/other';
    space.dimensions = 8;
    space.sendDimensions = true;
    details.matryoshka.push(2);
    assert.deepEqual([...await embedder.query('text 1', NEVER_ABORTED)], float32(vectorOf(1, DIMENSIONS)));
    assert.equal((await embedder.documents(['text 2'], NEVER_ABORTED)).length, 1);
    assert.deepEqual(sent.map((request) => request.body), [
      JSON.stringify({ model: 'synthetic/model', input: ['query: text 1'], encoding_format: 'float' }),
      JSON.stringify({ model: 'synthetic/model', input: ['document: text 2'], encoding_format: 'float' }),
    ]);
    assert.deepEqual(embedder.manifest, REPORTED);
    assert.equal(manifestId(embedder.manifest), STAMP);
  }
});

test('the manifest of a declared service and the manifest of a binding cannot be changed by who holds them', async () => {
  const { dependencies } = scripted(embedding(null));
  const service = embeddingService(declaredConfiguration(NO_CHANGE), dependencies);
  const given = await service.current(NEVER_ABORTED);
  const held = service.bound(REPORTED).manifest;
  for (const manifest of [given, held]) {
    const space: { revision: string } = manifest.space;
    assert.throws(() => { space.revision = 'r2'; }, TypeError);
    assert.ok(Object.isFrozen(manifest) && Object.isFrozen(manifest.space) && (manifest.details === null || (Object.isFrozen(manifest.details) && Object.isFrozen(manifest.details.matryoshka))));
  }
  assert.deepEqual(await service.current(NEVER_ABORTED), DECLARED);
  assert.deepEqual(thrownBy(() => service.bound(OTHER)), { kind: 'manifest', fault: 'not-the-declared' });
});

test('a call whose signal is aborted when it is made ends as cancelled before anything else: no input is examined and no dependency is called', async () => {
  const called: string[] = [];
  const untouched: EmbeddingDependencies = {
    fetch: async () => { called.push('fetch'); return answer(200, '', null); },
    readCredentialFile: async () => { called.push('readCredentialFile'); return new Uint8Array(0); },
    timer: { schedule: () => { called.push('schedule'); return () => undefined; } },
  };
  const aborted = AbortSignal.abort();
  for (const configuration of [reportedConfiguration(NO_CHANGE), declaredConfiguration(NO_CHANGE)]) {
    const service = embeddingService(configuration, untouched);
    const embedder = service.bound(REPORTED);
    assert.deepEqual(await failureOf(service.current(aborted)), { kind: 'cancelled' });
    assert.deepEqual(await failureOf(embedder.query('text 1', aborted)), { kind: 'cancelled' });
    assert.deepEqual(await failureOf(embedder.query('\ud800', aborted)), { kind: 'cancelled' });
    assert.deepEqual(await failureOf(embedder.documents(['text 1'], aborted)), { kind: 'cancelled' });
    assert.deepEqual(await failureOf(embedder.documents([], aborted)), { kind: 'cancelled' });
  }
  assert.deepEqual(called, []);
});

test('the manifest of a binding has no setter: an assignment to it throws, and what is sent stays that of the bound manifest', async () => {
  const { dependencies, sent } = scripted(embedding(STAMP));
  const embedder = embeddingService(reportedConfiguration(NO_CHANGE), dependencies).bound(REPORTED);
  const writable: { manifest: EmbeddingManifest } = embedder;
  assert.throws(() => { writable.manifest = { space: { ...REPORTED.space, queryPrefix: 'document: ' }, details: REPORTED.details }; }, TypeError);
  assert.deepEqual([...await embedder.query('text 1', NEVER_ABORTED)], float32(vectorOf(1, DIMENSIONS)));
  assert.equal(sent[0]?.body, JSON.stringify({ model: 'synthetic/model', input: ['query: text 1'], encoding_format: 'float' }));
  assert.deepEqual(embedder.manifest, REPORTED);
});

test('a body beyond its bound ends the call at once as beyond the bound: nothing waits for the cleanup of the body, and nothing of it is the outcome', async () => {
  let cleanedUp = false;
  const { embedder } = reportedEmbedder({ maxResponseBytes: 16 }, (request) => {
    // The cleanup of this body ends only when the request is aborted, and fails then.
    const aborted = new Promise<void>((resolve) => { request.signal.addEventListener('abort', () => resolve()); });
    const chunks: AsyncIterator<Uint8Array> = {
      next: async () => ({ done: false, value: new Uint8Array(17) }),
      return: async () => {
        await aborted;
        cleanedUp = true;
        throw new Error(`the cleanup failed with ${request.headers.get('authorization')}`);
      },
    };
    return { status: 200, headers: new Headers([['X-Embedding-Space', STAMP]]), body: { [Symbol.asyncIterator]: () => chunks } };
  });
  // A call that waited for the cleanup would never end: the guard makes that a failure of this test.
  let guard: NodeJS.Timeout | undefined;
  const neverEnded = new Promise<never>((_resolve, reject) => { guard = setTimeout(() => reject(new Error('the call did not end')), END_GUARD_MS); });
  try {
    assert.deepEqual(await failureOf(Promise.race([embedder.query('text 1', NEVER_ABORTED), neverEnded])), { kind: 'response-bound', maxBytes: 16 });
  } finally {
    clearTimeout(guard);
  }
  await new Promise<void>((resolve) => { setImmediate(resolve); });
  assert.equal(cleanedUp, true);
});

test('the checks of an answer have their order: a wrong stamp is the refusal though the body throws when it is touched', async () => {
  const { embedder } = reportedEmbedder(NO_CHANGE, (request) => ({
    status: 200,
    headers: new Headers([['X-Embedding-Space', manifestId(OTHER)]]),
    get body(): never { throw new Error(`the body was touched with ${request.headers.get('authorization')}`); },
  }));
  assert.deepEqual(await failureOf(embedder.query('text 1', NEVER_ABORTED)), { kind: 'stamp', stamp: 'other' });
});

/** The `Authorization` that reaches the service when the credential file holds `content`, or the failure. */
async function authorizationOf(content: Uint8Array | string): Promise<string | null | EmbeddingFailure> {
  const { dependencies, sent } = scripted(embedding(STAMP));
  const reading: EmbeddingDependencies = { ...dependencies, readCredentialFile: async () => (typeof content === 'string' ? new TextEncoder().encode(content) : content) };
  const embedder = embeddingService(reportedConfiguration(NO_CHANGE), reading).bound(REPORTED);
  const call = embedder.query('text 1', NEVER_ABORTED);
  const failed = await call.then(() => false, () => true);
  if (!failed) return sent[0]?.headers.get('authorization') ?? null;
  assert.equal(sent.length, 0);
  // The failure that is read is the one of the call that was made.
  return failureOf(call);
}

test('the credential is the text of its file without the white space at its end; an empty one sends no Authorization', async () => {
  assert.equal(await authorizationOf(`${CREDENTIAL}`), `Bearer ${CREDENTIAL}`);
  assert.equal(await authorizationOf(`${CREDENTIAL}\r\n \t\u2028\u3000`), `Bearer ${CREDENTIAL}`);
  assert.equal(await authorizationOf('two words\n'), 'Bearer two words');
  // A no-break space is no white space of the reference, so it stays.
  assert.equal(await authorizationOf('key\u00a0\n'), 'Bearer key\u00a0');
  assert.equal(await authorizationOf(''), null);
  assert.equal(await authorizationOf('\n'), null);
  assert.equal(await authorizationOf(' \r\n\t'), null);
});

test('a credential that cannot be read, is no UTF-8 or holds a control character is a credential failure, and nothing is sent', async () => {
  assert.deepEqual(await authorizationOf(Uint8Array.of(0x6b, 0xff, 0x0a)), { kind: 'credential', fault: 'unavailable' });
  for (const content of [`${CREDENTIAL}\nsecond line`, `\t${CREDENTIAL}`, `${CREDENTIAL}\u0000x`, `${CREDENTIAL}\u007fx`, `${CREDENTIAL}\u0100`]) {
    assert.deepEqual(await authorizationOf(content), { kind: 'credential', fault: 'invalid' }, JSON.stringify(content));
  }
  const { dependencies, sent } = scripted(embedding(STAMP));
  const unreadable: EmbeddingDependencies = { ...dependencies, readCredentialFile: async (path) => { throw new Error(`cannot read ${path}: it would have held ${CREDENTIAL}`); } };
  const service = embeddingService(reportedConfiguration(NO_CHANGE), unreadable);
  assert.deepEqual(await failureOf(service.current(NEVER_ABORTED)), { kind: 'credential', fault: 'unavailable' });
  assert.deepEqual(await failureOf(service.bound(REPORTED).documents(['a 1'], NEVER_ABORTED)), { kind: 'credential', fault: 'unavailable' });
  assert.equal(sent.length, 0);
});

test('the credential file is read again for every request, with the bound of a credential', async () => {
  const { dependencies } = scripted(embedding(STAMP));
  const reads: [string, number][] = [];
  const counting: EmbeddingDependencies = { ...dependencies, readCredentialFile: async (path, maxBytes) => { reads.push([path, maxBytes]); return new Uint8Array(0); } };
  await embeddingService(reportedConfiguration({ maxBatch: 1 }), counting).bound(REPORTED).documents(['a 1', 'a 2', 'a 3'], NEVER_ABORTED);
  assert.deepEqual(reads, [[CREDENTIAL_FILE, 16384], [CREDENTIAL_FILE, 16384], [CREDENTIAL_FILE, 16384]]);
});
