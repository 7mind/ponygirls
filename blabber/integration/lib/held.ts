/**
 * Answers of the server held back from the page (U17's and U18's late answers against the real server): each request of
 * the page to `path` whose body satisfies `where` is sent to the server at once, and its answer is kept and handed to
 * the page only at `release`. `arrived` resolves with the first held answer (its status and body, in memory only: a body
 * holds message text and is never printed); the scenario judges it before it takes the authority back. Requests that do
 * not match pass through.
 */
import type { Page } from "playwright-core";
import { handOver } from "../../web/tests-browser/scenes.ts";

export interface HeldAnswer { status: number; body: string }
export interface Held { arrived: Promise<HeldAnswer>; release(): Promise<void> }

export async function holdAnswers(page: Page, path: string, where: (body: string) => boolean): Promise<Held> {
  const held: Array<() => Promise<void>> = [];
  let arrive: (answer: HeldAnswer) => void = () => undefined;
  const arrived = new Promise<HeldAnswer>((resolve) => { arrive = resolve; });
  let releasing = false;
  await page.route(`**${path}`, async (route) => {
    if (releasing || !where(route.request().postData() ?? "")) { await handOver(route, () => route.continue()); return; }
    const response = await route.fetch();
    const body = await response.text();
    held.push(() => handOver(route, () => route.fulfill({ response, body })));
    arrive({ status: response.status(), body });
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
