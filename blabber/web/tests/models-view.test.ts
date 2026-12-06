/** The page's one question of whether the server has a Models view (`models-view.ts`), with a fetch the case gives. */
import assert from "node:assert/strict";
import { test } from "node:test";
import { MODELS_PATH, readModelsView } from "../src/models-view.ts";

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
  assert.equal(await readModelsView(answering(404).fetcher), false);
  for (const status of [200, 400, 401, 403, 429, 500, 503]) assert.equal(await readModelsView(answering(status).fetcher), true, `status ${status}`);
  assert.equal(await readModelsView(answering(null).fetcher), true, "no answer");
});

test("the question is one GET of the view's own resource at the page's origin, with the session's cookie and Accept and nothing that names an account", async () => {
  const { fetcher, asked } = answering(200);
  await readModelsView(fetcher);
  assert.equal(asked.length, 1);
  assert.equal(MODELS_PATH, "/api/models/v1");
  assert.deepEqual([asked[0]!.input, asked[0]!.init], [MODELS_PATH, { headers: { Accept: "application/json" }, credentials: "same-origin", cache: "no-store" }]);
});
