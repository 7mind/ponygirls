// The read transaction of a consumer: one state of the index for its body, no waiting between connections, and
// no writing inside it.
import assert from 'node:assert/strict';
import { mkdtempSync, realpathSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { MAX_PAGE_LIMIT, ReadBodyNotSynchronous, SearchRefusal, WriteInsideRead, dropVectorSpace, openSearchIndex, openVectors, vectorSpaces, type Page, type SearchIndex } from '../src/index.ts';
import { EVERYWHERE, places, withIndex } from './support.ts';

const FIRST: Page = { limit: MAX_PAGE_LIMIT, offset: 0 };
const SPACE = { id: 'space', dimensions: 3 };

/** Everything the reading members tell of an index. */
function observed(index: SearchIndex): unknown {
  return {
    counts: index.counts(),
    digests: ['one', 'two', 'three', 'new'].map((key) => index.digestOf(key)),
    every: index.words('gateway restart', EVERYWHERE, FIRST),
    any: index.anyWords('gateway lighthouse', EVERYWHERE, FIRST),
    literal: index.literalCandidates('lighthouse', EVERYWHERE),
  };
}

function putThree(index: SearchIndex): void {
  index.put({ key: 'one', digest: 'first', text: 'the gateway did restart' });
  index.put({ key: 'two', digest: 'first', text: 'a gateway timeout' });
  index.put({ key: 'three', digest: 'first', text: 'nothing of the kind' });
}

/** Runs `body` with three connections to one index in a directory. */
async function withConnections(body: (first: SearchIndex, second: SearchIndex, third: SearchIndex) => void | Promise<void>): Promise<void> {
  const base = realpathSync(mkdtempSync(join(tmpdir(), 'pi-search-read-')));
  const connections: SearchIndex[] = [];
  try {
    for (let number = 0; number < 3; number++) connections.push(openSearchIndex({ directory: join(base, 'index') }));
    const [first, second, third] = connections as [SearchIndex, SearchIndex, SearchIndex];
    await body(first, second, third);
  } finally {
    for (const connection of connections) connection.close();
    rmSync(base, { recursive: true, force: true });
  }
}

test('read: while one connection is inside it, a second reads and a third writes and commits, and the first still reads the state it began with', () => withConnections((first, second, third) => {
  putThree(first);
  const before = observed(first);
  let inside = false;
  const answer = first.read(() => {
    inside = true;
    assert.deepEqual(observed(first), before);
    // A second connection reads while the first is inside, by itself and in a read transaction of its own.
    assert.deepEqual(observed(second), before);
    assert.deepEqual(second.read(() => observed(second)), before);
    // A third writes and commits while the first is still inside.
    third.put({ key: 'new', digest: 'first', text: 'a lighthouse beside the gateway' });
    third.remove('three');
    const after = observed(third);
    assert.notDeepEqual(after, before);
    // The second, which holds no transaction, reads what was committed; the first reads its own state.
    assert.deepEqual(observed(second), after);
    assert.deepEqual(observed(first), before);
    assert.deepEqual([first.digestOf('new'), first.digestOf('three'), first.anyWords('lighthouse', EVERYWHERE, FIRST).total], [null, 'first', 0]);
    assert.equal(inside, true);
    return after;
  });
  // The read has ended: the first reads what the third wrote.
  assert.deepEqual(observed(first), answer);
  assert.deepEqual([first.digestOf('new'), first.digestOf('three'), first.anyWords('lighthouse', EVERYWHERE, FIRST).total], ['first', null, 1]);
}));

test('read: two connections inside read at the same time hold each its own state', () => withConnections((first, second, third) => {
  putThree(first);
  first.read(() => {
    const old = observed(first);
    third.put({ key: 'new', digest: 'first', text: 'a lighthouse beside the gateway' });
    second.read(() => {
      const newer = observed(second);
      third.remove('one');
      assert.deepEqual([observed(first), observed(second)], [old, newer]);
      assert.notDeepEqual(old, newer);
      assert.notDeepEqual(observed(third), newer);
    });
  });
  assert.deepEqual(observed(first), observed(third));
}));

test('read: a body that returns a promise is refused, by the type and when it is run: the read ends when its body returns', async () => withConnections(async (first, second) => {
  first.put({ key: 'doc', digest: 'v1', text: 'the first text' });
  let letGo: () => void = () => undefined;
  const gate = new Promise<void>((resolve) => { letGo = resolve; });
  const seen: (string | null)[] = [];
  let later: Promise<void> = Promise.resolve();
  // An asynchronous body is no body of a read: the compiler refuses it, and so does the call.
  assert.throws(() => {
    // @ts-expect-error a body that returns a promise is not accepted
    first.read(async () => {
      seen.push(first.digestOf('doc'));
      later = gate.then(() => { seen.push(first.digestOf('doc')); });
      await later;
    });
  }, ReadBodyNotSynchronous);
  // The read has ended with the refusal: the connection writes again, and what the body does later is outside it.
  second.put({ key: 'doc', digest: 'v2', text: 'the second text' });
  first.put({ key: 'new', digest: 'd', text: 'word' });
  letGo();
  await later;
  assert.deepEqual(seen, ['v1', 'v2']);
  // A promise that fails later, and a thing that is no promise but can be awaited, are refused alike.
  assert.throws(() => {
    // @ts-expect-error a body that returns a promise is not accepted
    first.read(async () => { throw new RangeError('the body failed after its read was refused'); });
  }, ReadBodyNotSynchronous);
  // (The type knows a promise by its shape; a thing with a `then` of another shape is refused when it is run.)
  assert.throws(() => first.read(() => ({ then: (resolve: (value: number) => void) => resolve(1) })), ReadBodyNotSynchronous);
  await new Promise<void>((resolve) => { setImmediate(resolve); });
  // What is no promise is returned as it is, a function and an object with a member `then` that is none included.
  const plain = { then: 'a text' };
  assert.equal(first.read(() => plain), plain);
  assert.equal(first.read(() => first.counts().documents), 2);
}));

for (const place of places()) {
  test(`${place.name}: a call that writes inside read is refused and writes nothing, and the read goes on`, () => withIndex(place, (index) => {
    putThree(index);
    const vectors = openVectors(index, SPACE);
    vectors.put([{ chunk: { key: 'one', digest: 'first', start: 0, length: 'the gateway did restart'.length }, vector: Float32Array.of(1, 2, 3) }]);
    const before = observed(index);
    const [chunk] = vectors.missing(1);
    assert.ok(chunk !== undefined);
    const writes: [string, () => unknown][] = [
      ['put', () => index.put({ key: 'new', digest: 'first', text: 'a lighthouse' })],
      ['put of another text', () => index.put({ key: 'one', digest: 'second', text: 'another text' })],
      ['remove', () => index.remove('two')],
      ['transaction', () => index.transaction(() => index.counts())],
      ['a vector', () => vectors.put([{ chunk, vector: Float32Array.of(3, 2, 1) }])],
      ['the removal of a space', () => dropVectorSpace(index, SPACE.id)],
    ];
    index.read(() => {
      for (const [name, write] of writes) {
        assert.throws(write, WriteInsideRead, name);
        assert.deepEqual(observed(index), before, name);
      }
      // Also in a read inside a read, and after it has ended.
      index.read(() => assert.throws(() => index.remove('one'), WriteInsideRead));
      assert.throws(() => index.remove('one'), WriteInsideRead);
      // A member that writes is refused before it looks at what it was given: also a call that would have
      // written nothing, or would have been refused for its key.
      for (const key of ['\u0000', 'unpaired \ud800', 'not indexed', 'k'.repeat(2000)]) {
        assert.throws(() => index.remove(key), WriteInsideRead, JSON.stringify(key.slice(0, 20)));
        assert.throws(() => index.put({ key, digest: 'first', text: 'a text' }), WriteInsideRead, JSON.stringify(key.slice(0, 20)));
      }
      assert.throws(() => index.put({ key: 'one', digest: 'first', text: 'the digest that is held' }), WriteInsideRead);
    });
    // Outside a read those calls are what they were: nothing is removed, and a key that cannot be stored is refused.
    for (const key of ['\u0000', 'unpaired \ud800', 'not indexed', 'k'.repeat(2000)]) assert.equal(index.remove(key), false);
    assert.throws(() => index.put({ key: '\u0000', digest: 'first', text: 'a text' }), SearchRefusal);
    assert.deepEqual(observed(index), before);
    assert.deepEqual(vectorSpaces(index), [{ space: SPACE, vectors: 1 }]);
    // Outside a read every one of them writes.
    for (const [, write] of writes) write();
    assert.notDeepEqual(observed(index), before);
    assert.deepEqual(vectorSpaces(index), []);
  }));

  test(`${place.name}: read inside read and inside a transaction runs in the one that is open; a body that throws ends its read`, () => withIndex(place, (index) => {
    putThree(index);
    // Inside a transaction a read sees what the transaction wrote, and refuses a write while it runs.
    index.transaction(() => {
      index.put({ key: 'new', digest: 'first', text: 'a lighthouse beside the gateway' });
      index.read(() => {
        assert.equal(index.digestOf('new'), 'first');
        assert.throws(() => index.remove('new'), WriteInsideRead);
      });
      // The read has ended: the transaction writes on.
      assert.equal(index.remove('three'), true);
    });
    assert.deepEqual([index.digestOf('new'), index.digestOf('three')], ['first', null]);
    // What a body returns is returned, and what it throws is thrown; a read that ended so refuses nothing after it.
    assert.equal(index.read(() => index.read(() => index.counts().documents)), 3);
    assert.throws(() => index.read(() => { throw new RangeError('the body failed'); }), RangeError);
    assert.throws(() => index.read(() => index.read(() => { throw new RangeError('the inner body failed'); })), RangeError);
    assert.equal(index.remove('one'), true);
    assert.equal(index.read(() => index.counts().documents), 2);
  }));
}
