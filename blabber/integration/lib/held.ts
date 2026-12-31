/**
 * Answers of the server held back from the page (U17's and U18's late answers against the real server): each request of
 * the page whose DTO satisfies `where` is sent to the server at once, and its answer is handed to the page unchanged
 * only at `release`. `arrived` resolves with the first held answer (in memory only: a body holds message text and is never
 * printed); the scenario judges it before it takes the authority back. Requests that do not match pass through.
 */
import type { Page } from "playwright-core";
import { decodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { MAX_RESPONSE_BYTES } from "../../contract-suite/src/http.ts";
import { OPERATIONS, type RequestOf, type ResultOf } from "../../contract-suite/src/operations.ts";
import { handOver } from "../../web/tests-browser/scenes.ts";
import { pageBytes } from "./browser.ts";

export interface HeldAnswer<T> { status: number; body: T | undefined }
export interface Held<T> { arrived: Promise<HeldAnswer<T>>; release(): Promise<void> }

export async function holdAnswers<K extends "history" | "search">(page: Page, operation: K, where: (body: RequestOf<K>) => boolean): Promise<Held<ResultOf<K>>> {
  const { path, request, result } = OPERATIONS[operation];
  if (request === null) throw new Error("a held operation must have a body");
  const held: Array<() => Promise<void>> = [];
  let arrive: (answer: HeldAnswer<ResultOf<K>>) => void = () => undefined;
  const arrived = new Promise<HeldAnswer<ResultOf<K>>>((resolve) => { arrive = resolve; });
  let releasing = false;
  await page.route(`**${path}`, async (route) => {
    const bytes = route.request().postDataBuffer();
    if (bytes === null || bytes.length > MAX_RESPONSE_BYTES || route.request().headers()["content-type"]?.toLowerCase() !== UEBA_MEDIA_TYPE) {
      throw new Error(`expected a binary request of ${path}`);
    }
    if (releasing || !where(decodeUeba(request, bytes))) { await handOver(route, () => route.continue()); return; }
    const response = await route.fetch();
    const answer = await pageBytes(response);
    const handing = () => handOver(route, () => route.fulfill({ response, body: answer }));
    if (releasing) { await handing(); return; }
    held.push(handing);
    arrive({ status: response.status(), body: response.status() === 200 ? decodeUeba(result, answer) : undefined });
  });
  return {
    arrived,
    async release() {
      releasing = true;
      for (const handing of held.splice(0)) await handing();
      await page.unroute(`**${path}`);
    },
  };
}
