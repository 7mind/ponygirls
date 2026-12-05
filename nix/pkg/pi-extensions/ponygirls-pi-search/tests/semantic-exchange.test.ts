// The semantic search over the embedding client itself and a scripted transport: what reaches the service, request
// by request, whatever the bounds of the client's configuration are, and what is never sent once an object holds.
import assert from 'node:assert/strict';
import test from 'node:test';
import {
  embeddingService, manifestDocument, manifestId, openSearchIndex, openSemanticSearch, vectorSpaces,
  type EmbeddingConfiguration, type EmbeddingDependencies, type HttpAnswer, type SearchIndex, type SemanticSearch,
} from '../src/index.ts';
import { EVERYWHERE } from './support.ts';
import { CREDENTIAL, REPORTED, answer, embeddingBody, inputsOf, reportedConfiguration, scripted, type SentRequest } from './embedding-support.ts';
import { NEVER_ABORTED, START_TIME, STOPPED, WHOLE, ManualClock, Texts, putNumbered, refusalOf, stepsToTheEnd } from './semantic-support.ts';

const STAMP = manifestId(REPORTED);
const OTHER_STAMP = manifestId({ space: { ...REPORTED.space, revision: 'r2' }, details: REPORTED.details });
const DIMENSIONS = REPORTED.space.dimensions;
const TEN = { limit: 10, offset: 0 };
const IDLE = { embedded: 0, superseded: 0, cancelled: false, more: false, nextAttemptAt: null };

/** A vector for a text, of the manifest's four dimensions. */
function vectorOf(text: string): number[] {
  const vector = [1, 1, 1, 1];
  for (let unit = 0; unit < text.length; unit++) vector[unit % DIMENSIONS] = (vector[unit % DIMENSIONS] as number) + text.charCodeAt(unit) % 7;
  return vector;
}

/** A request for vectors that reached the service, and the answering of it. */
interface Post {
  readonly inputs: readonly string[];
  /** Answers the request under `stamp`, with a vector for each of its texts. */
  answer(stamp: string): void;
}

/** A service behind the transport of the client: it serves `REPORTED`, and answers a request for vectors at once
 *  under its stamp, or when a test answers it. */
class Service {
  readonly posts: Post[] = [];
  /** Every request that reached the transport: the manifest's and those for vectors. */
  readonly requests: SentRequest[] = [];
  answering: 'at once' | 'when told' = 'at once';
  readonly dependencies: EmbeddingDependencies;
  /** Where set, the next reading of the credential file waits until it is called. */
  private credentialGate: Promise<void> | null = null;

  constructor() {
    const { dependencies, sent } = scripted((request) => this.answered(request));
    this.requests = sent;
    this.dependencies = {
      ...dependencies,
      readCredentialFile: async (path, maxBytes) => {
        const gate = this.credentialGate;
        this.credentialGate = null;
        if (gate !== null) await gate;
        return dependencies.readCredentialFile(path, maxBytes);
      },
    };
  }

  /** Makes the next reading of the credential file wait, and gives what lets it go on. */
  holdNextCredential(): () => void {
    let release: () => void = () => undefined;
    this.credentialGate = new Promise<void>((resolve) => { release = resolve; });
    return release;
  }

  private answered(request: SentRequest): HttpAnswer | Promise<HttpAnswer> {
    assert.equal(request.headers.get('authorization'), `Bearer ${CREDENTIAL}`);
    if (request.method === 'GET') return answer(200, manifestDocument(REPORTED), null);
    const inputs = inputsOf(request);
    const body = embeddingBody(inputs.map((text, index) => ({ index, embedding: vectorOf(text) })));
    if (this.answering === 'at once') {
      this.posts.push({ inputs, answer: () => undefined });
      return answer(200, body, STAMP);
    }
    return new Promise<HttpAnswer>((resolve) => { this.posts.push({ inputs, answer: (stamp) => resolve(answer(200, body, stamp)) }); });
  }
}

interface Setting { readonly search: SemanticSearch; readonly service: Service; readonly texts: Texts; readonly keys: readonly string[] }

/** A semantic search over `index` with the embedding client of `changes` over a scripted transport, and `documents`
 *  documents of one chunk each. */
function setting(index: SearchIndex, changes: Partial<EmbeddingConfiguration>, documents: number): Setting {
  const service = new Service();
  const texts = new Texts();
  const keys = putNumbered(index, texts, 'series', documents);
  const client = embeddingService(reportedConfiguration(changes), service.dependencies);
  const search = openSemanticSearch({ index, service: client, texts, dependencies: { clock: new ManualClock(START_TIME), graph: { clock: STOPPED } } });
  return { search, service, texts, keys };
}

async function withMemoryIndex(body: (index: SearchIndex) => Promise<void>): Promise<void> {
  const index = openSearchIndex({ directory: null });
  try { await body(index); } finally { index.close(); }
}

/** How long a test waits for a call that must end without anything more being answered; a call that ends takes
 *  none of it. A call that waited for an answer that never comes would otherwise keep its test from ending. */
const END_GUARD_MS = 10_000;

/** What `call` comes to, or a failure where it does not end. */
async function ending<T>(call: Promise<T>): Promise<T> {
  let guard: NodeJS.Timeout | undefined;
  const never = new Promise<never>((_resolve, reject) => { guard = setTimeout(() => reject(new Error('the call did not end')), END_GUARD_MS); });
  try {
    return await Promise.race([call, never]);
  } finally {
    clearTimeout(guard);
  }
}

/** What happens at once when a test has let something go on: the promises that are due, and the timers of now. */
const settled = (): Promise<void> => new Promise<void>((resolve) => { setImmediate(resolve); });

test('a step makes at most one request to the service, whatever the bounds of the client: a client that one request holds one or two texts of sends one request a step', async () => withMemoryIndex(async (index) => {
  const frame = JSON.stringify({ model: REPORTED.space.model, input: [], encoding_format: 'float' }).length;
  const oneInput = JSON.stringify(`${REPORTED.space.documentPrefix}document series-000 of the series series tells of item series-000`).length;
  const bounds: [Partial<EmbeddingConfiguration>, number[]][] = [
    [{ maxBatch: 1 }, [1, 1, 1, 1, 1]],
    [{ maxBatch: 2 }, [2, 2, 1]],
    // Two texts and the comma between them are one byte more than this bound of a request.
    [{ maxBatch: 16, maxRequestBytes: frame + 2 * oneInput }, [1, 1, 1, 1, 1]],
    [{ maxBatch: 16, maxRequestBytes: frame + 2 * oneInput + 1 }, [2, 2, 1]],
    [{ maxBatch: 16 }, [5]],
  ];
  for (const [changes, expected] of bounds) {
    const { search, service, keys } = setting(index, changes, 5);
    let report = await search.step(WHOLE, NEVER_ABORTED);
    assert.deepEqual(service.requests.map((request) => request.method), ['GET']);
    for (let steps = 0; report.more; steps++) {
      const before = service.requests.length;
      report = await search.step(WHOLE, NEVER_ABORTED);
      assert.ok(service.requests.length - before <= 1, `a step made ${service.requests.length - before} requests under ${JSON.stringify(changes)}`);
      assert.equal(report.embedded, service.requests.length > before ? inputsOf(service.requests.at(-1) as SentRequest).length : 0);
      assert.ok(steps < 20);
    }
    assert.deepEqual(service.posts.map((post) => post.inputs.length), expected, JSON.stringify(changes));
    assert.deepEqual(search.status().withVector, 5);
    search.close();
    assert.deepEqual(vectorSpaces(index).map((held) => held.vectors), [5]);
    for (const key of keys) index.remove(key);
  }
}));

test('no text is sent once an object holds: a request for documents that is out when a query is answered under another identity is the last one', async () => withMemoryIndex(async (index) => {
  const { search, service, keys } = setting(index, { maxBatch: 1 }, 2);
  await search.step(WHOLE, NEVER_ABORTED);
  service.answering = 'when told';
  // The step's request for the first document is out, and is not answered.
  const step = search.step(WHOLE, NEVER_ABORTED);
  await settled();
  assert.deepEqual(service.posts.map((post) => post.inputs), [[`document: document ${keys[0]} of the series series tells of item ${keys[0]}`]]);
  // A query is sent, and is answered under another identity: the object holds.
  const asked = refusalOf(search.semantic('the series', EVERYWHERE, TEN, NEVER_ABORTED));
  await settled();
  assert.deepEqual(service.posts.map((post) => post.inputs.length), [1, 1]);
  assert.deepEqual(service.posts[1]?.inputs, ['query: the series']);
  service.posts[1]?.answer(OTHER_STAMP);
  const hold = { kind: 'another-identity', stamp: 'other' } as const;
  assert.deepEqual(await ending(asked), { kind: 'held', hold });
  // The request that was out is answered under the adopted identity after all. Its vector is not stored, and
  // the second document is never sent: not by this step, and not by a later one.
  service.posts[0]?.answer(STAMP);
  assert.deepEqual(await ending(step), IDLE);
  await settled();
  for (let steps = 0; steps < 3; steps++) assert.deepEqual(await search.step(WHOLE, NEVER_ABORTED), IDLE);
  assert.deepEqual(await refusalOf(search.hybrid('the series', EVERYWHERE, TEN, NEVER_ABORTED)), { kind: 'held', hold });
  assert.deepEqual(service.posts.map((post) => post.inputs.length), [1, 1]);
  assert.deepEqual(service.requests.map((request) => request.method), ['GET', 'POST', 'POST']);
  assert.deepEqual(vectorSpaces(index), []);
  assert.deepEqual([search.status().hold, search.status().withVector], [hold, 0]);
  search.close();
}));

test('no text is sent once an object holds: a request that has not left the client when the hold is learnt never leaves it', async () => withMemoryIndex(async (index) => {
  const { search, service } = setting(index, { maxBatch: 16 }, 3);
  await search.step(WHOLE, NEVER_ABORTED);
  service.answering = 'when told';
  // The step's request waits for the reading of the credential file: nothing of it has been sent.
  const letCredentialBeRead = service.holdNextCredential();
  const step = search.step(WHOLE, NEVER_ABORTED);
  await settled();
  assert.equal(service.posts.length, 0);
  const asked = refusalOf(search.semantic('the series', EVERYWHERE, TEN, NEVER_ABORTED));
  await settled();
  assert.deepEqual(service.posts.map((post) => post.inputs), [['query: the series']]);
  service.posts[0]?.answer(OTHER_STAMP);
  assert.deepEqual((await ending(asked)).kind, 'held');
  assert.deepEqual(await ending(step), IDLE);
  // The credential is read now: the request it was read for is not sent.
  letCredentialBeRead();
  await settled();
  assert.deepEqual(service.posts.map((post) => post.inputs), [['query: the series']]);
  assert.deepEqual(service.requests.map((request) => request.method), ['GET', 'POST']);
  search.close();
}));

test('a query that has not left the client when a step learns the hold never leaves it', async () => withMemoryIndex(async (index) => {
  const { search, service } = setting(index, { maxBatch: 16 }, 3);
  await search.step(WHOLE, NEVER_ABORTED);
  service.answering = 'when told';
  const letCredentialBeRead = service.holdNextCredential();
  const asked = refusalOf(search.semantic('the series', EVERYWHERE, TEN, NEVER_ABORTED));
  await settled();
  const step = search.step(WHOLE, NEVER_ABORTED);
  await settled();
  assert.deepEqual(service.posts.map((post) => post.inputs.length), [3]);
  service.posts[0]?.answer(OTHER_STAMP);
  assert.deepEqual(await ending(step), IDLE);
  assert.deepEqual(await ending(asked), { kind: 'held', hold: { kind: 'another-identity', stamp: 'other' } });
  letCredentialBeRead();
  await settled();
  assert.deepEqual(service.posts.map((post) => post.inputs.length), [3]);
  search.close();
}));
