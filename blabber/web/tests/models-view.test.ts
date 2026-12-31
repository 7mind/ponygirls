/** The page's one question of whether the server has a Models view (`models-view.ts`), with a fetch the case gives and
 * the page's timers on a clock the case moves. */
import assert from "node:assert/strict";
import { test } from "node:test";
import { MODELS_REQUEST_TIMEOUT_MS } from "../../../shared/models-web/models-client.js";
import { MODELS_PATH, readModelsView } from "../src/models-view.ts";
import { PageClock } from "./support.ts";

const START = 1_000;

interface Asked { input: string; init: RequestInit | undefined }
/** A fetch that records what it was asked and answers `status`, or fails as a request without an answer does. */
function answering(status: number | null): { fetcher: typeof fetch; asked: Asked[] } {
  const asked: Asked[] = [];
  const fetcher: typeof fetch = async (input, init) => {
    asked.push({ input: String(input), init });
    if (status === null) throw new TypeError("Failed to fetch");
    return new Response(status === 200 ? '{"version":1}' : '{"code":"refused","message":"refused","reason":null}', { status });
  };
  return { fetcher, asked };
}

test("only \"no such operation\" means that the server has no Models view: 404 is no view; an answer, every other refusal and a request without an answer offer it", async () => {
  const clock = new PageClock(START);
  assert.equal(await readModelsView(answering(404).fetcher, clock), false);
  for (const status of [200, 400, 401, 403, 429, 500, 503]) assert.equal(await readModelsView(answering(status).fetcher, clock), true, `status ${status}`);
  assert.equal(await readModelsView(answering(null).fetcher, clock), true, "no answer");
  assert.equal(clock.pending(), 0, "an answered question leaves no timer");
});

test("a question that is never answered ends at the view's own deadline for a request, on the page's clock, and offers the view: not before the deadline, and the request is ended", async () => {
  const clock = new PageClock(START);
  const seen: { signal: AbortSignal | null; has: boolean | null } = { signal: null, has: null };
  // A server that accepts the request and never answers it: the request ends only when the page ends it.
  const silent: typeof fetch = (_input, init) => new Promise<Response>((_resolve, reject) => {
    if (init === undefined || init.signal === undefined || init.signal === null) throw new Error("the question carries no signal");
    const signal = init.signal;
    seen.signal = signal;
    signal.addEventListener("abort", () => reject(signal.reason));
  });
  void readModelsView(silent, clock).then((has) => { seen.has = has; });
  /** What the question's settlement runs has run: it is a chain of promises, which a turn of the event loop ends. */
  const settled = () => new Promise<void>((resolve) => setImmediate(resolve));
  await clock.advance(MODELS_REQUEST_TIMEOUT_MS - 1);
  await settled();
  assert.deepEqual([seen.has, seen.signal?.aborted], [null, false], "a millisecond before the deadline nothing is decided");
  await clock.advance(1);
  await settled();
  assert.deepEqual([seen.has, seen.signal?.aborted, clock.pending()], [true, true, 0], "at the deadline the request is ended and the view is offered");
});

test("the question is one GET of the view's own resource at the page's origin, with the session's cookie and Accept and nothing that names an account", async () => {
  const { fetcher, asked } = answering(200);
  await readModelsView(fetcher, new PageClock(START));
  assert.equal(asked.length, 1);
  assert.equal(MODELS_PATH, "/api/models/v1");
  const init = asked[0]!.init;
  if (init === undefined) throw new Error("the question carries no options");
  const { signal, ...sent } = init;
  assert.deepEqual([asked[0]!.input, sent, signal instanceof AbortSignal], [MODELS_PATH, { headers: { Accept: "application/x-baboon-ueba" }, credentials: "same-origin", cache: "no-store" }, true]);
});
