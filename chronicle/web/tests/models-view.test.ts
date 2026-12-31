// Specified contract of the page's one question whether the server has the Models view (src/models-view.ts).
// Behavioral-Active Blackbox / Atomic; the page that asks it, and the deadline it gives it, are checked in
// tests-browser/activity-models.mjs.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { MODELS_VIEW_PATH, askModelsView, type QuestionPage } from '../src/models-view.ts';
import { Clock } from './fakes.ts';
import { encodeModelsResponse } from 'models-web/models-ueba.js';
import { UEBA_MEDIA_TYPE } from '../src/api.ts';

const DEADLINE_MS = 700;
const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
const plain = (status: number, body: string | null) => new Response(body, { status, headers: body === null ? {} : { 'Content-Type': 'text/plain' } });
const ueba = (status: number, body: unknown) => new Response(encodeModelsResponse(MODELS_VIEW_PATH, status, body), { status, headers: { 'Content-Type': UEBA_MEDIA_TYPE } });
const failure = (status: number, code: string) => ueba(status, { code, message: `${code} in words` });
const summary = () => ueba(200, { version: 1, at: '2026-10-26T00:01:00Z', embedding: null, index: null });
interface Asked { readonly url: string; readonly init: RequestInit }
/** A page whose clock a case moves, and which answers a request with `answer`. */
function page(answer: (init: RequestInit) => Promise<Response>) {
  const clock = new Clock(), asked: Asked[] = [];
  const questionPage: QuestionPage = {
    fetch(url, init) { asked.push({ url, init }); return answer(init); },
    setTimeout: (run, delay) => clock.setTimeout(run, delay),
    clearTimeout: id => clock.clearTimeout(id),
  };
  return { clock, asked, questionPage };
}
/** An answer that never comes: the request ends only when its signal is aborted, as a browser ends it. */
function never(init: RequestInit): Promise<Response> {
  return new Promise((_, reject) => {
    const signal = init.signal;
    if (signal === undefined || signal === null) throw new Error('the question has no signal');
    signal.addEventListener('abort', () => reject(new DOMException('The operation was aborted.', 'AbortError')));
  });
}
const PENDING = Symbol('pending');
/** What a promise has settled with by now, or PENDING. */
async function settled<T>(promise: Promise<T>): Promise<T | typeof PENDING> {
  return Promise.race([promise, new Promise<typeof PENDING>(resolve => setImmediate(() => resolve(PENDING)))]);
}

test('BA: only the answer of a server that has no such path means that it has no Models view', async () => {
  const outcomes: [string, () => Promise<Response>, boolean][] = [
    ['the view\'s answer', async () => summary(), true],
    // What this server answers for a path it does not have, and so for the view's resource where no view is mounted.
    ['404 without a body', async () => plain(404, null), false],
    ['404 with a text', async () => plain(404, 'Not found'), false],
    ['404 with JSON that is no Failure', async () => json(404, { error: 'Not found' }), false],
    ['404 with a JSON text', async () => json(404, 'Not found'), false],
    ['404 declared JSON that is none', async () => new Response('<html>Not found</html>', { status: 404, headers: { 'Content-Type': 'application/json' } }), false],
    ['404 with a legacy error', async () => json(404, { code: 'not-found', message: 'old' }), false],
    ['404 declared UEBA that is none', async () => new Response('<html>Not found</html>', { status: 404, headers: { 'Content-Type': UEBA_MEDIA_TYPE } }), false],
    // The view's own plane refuses: the server has the view.
    ['404 with a Failure', async () => failure(404, 'not-found'), true],
    ['401', async () => failure(401, 'unauthorized'), true],
    ['403', async () => failure(403, 'forbidden'), true],
    ['400', async () => failure(400, 'invalid'), true],
    ['500', async () => failure(500, 'unavailable'), true],
    ['503', async () => failure(503, 'unavailable'), true],
    ['502 of something between', async () => new Response('<html>Bad gateway</html>', { status: 502, headers: { 'Content-Type': 'text/html' } }), true],
    ['a request that fails', () => Promise.reject(new TypeError('Failed to fetch')), true],
    ['a 404 whose body cannot be read', async () => new Response(new ReadableStream({ start(controller) { controller.error(new TypeError('network error')); } }), { status: 404, headers: { 'Content-Type': UEBA_MEDIA_TYPE } }), true],
  ];
  for (const [name, answer, view] of outcomes) {
    const { clock, questionPage } = page(answer);
    assert.equal(await askModelsView(questionPage, DEADLINE_MS).answer, view, name);
    assert.equal(clock.timers.size, 0, `${name}: the deadline's timer is cleared when the question is answered`);
  }
});

test('BA: the question is one request for the view\'s own resource, with the session\'s cookie and no credential of its own', async () => {
  const { asked, questionPage } = page(async () => summary());
  await askModelsView(questionPage, DEADLINE_MS).answer;
  assert.equal(asked.length, 1);
  const [{ url, init }] = asked as [Asked];
  assert.equal(MODELS_VIEW_PATH, '/api/models/v1');
  assert.equal(url, MODELS_VIEW_PATH);
  assert.deepEqual({ method: init.method, credentials: init.credentials, cache: init.cache, redirect: init.redirect, headers: init.headers, body: init.body },
    { method: 'GET', credentials: 'same-origin', cache: 'no-store', redirect: 'error', headers: { Accept: UEBA_MEDIA_TYPE }, body: undefined });
  assert.ok(init.signal instanceof AbortSignal && !init.signal.aborted);
});

test('BA: a question that nobody answers is ended at its deadline and not before, and is then no "no view"', async () => {
  const { clock, asked, questionPage } = page(never);
  const question = askModelsView(questionPage, DEADLINE_MS);
  const [{ init }] = asked as [Asked];
  clock.advance(DEADLINE_MS - 1);
  assert.equal(init.signal!.aborted, false, 'a millisecond before the deadline the request is not ended');
  assert.equal(await settled(question.answer), PENDING);
  clock.advance(1);
  assert.equal(init.signal!.aborted, true, 'at the deadline the page ends the request');
  assert.equal(await question.answer, true);
});

test('BA: a 404 whose body does not end is ended at the deadline too, and is then no "no view"', async () => {
  // The answer's head came; its body is still to come when the deadline passes.
  const { clock, questionPage } = page(async init => new Response(new ReadableStream({ start(controller) { init.signal!.addEventListener('abort', () => controller.error(new DOMException('The operation was aborted.', 'AbortError'))); } }), { status: 404, headers: { 'Content-Type': UEBA_MEDIA_TYPE } }));
  const question = askModelsView(questionPage, DEADLINE_MS);
  await new Promise<void>(resolve => setImmediate(resolve));
  clock.advance(DEADLINE_MS - 1);
  assert.equal(await settled(question.answer), PENDING);
  clock.advance(1);
  assert.equal(await question.answer, true);
});

test('BA: a question that is given up ends its request and its timer', async () => {
  const { clock, asked, questionPage } = page(never);
  const question = askModelsView(questionPage, DEADLINE_MS);
  const [{ init }] = asked as [Asked];
  question.cancel();
  assert.equal(init.signal!.aborted, true);
  assert.equal(clock.timers.size, 0);
  assert.equal(await question.answer, true, 'whoever gave it up does not read the answer; it is no "no view"');
});
