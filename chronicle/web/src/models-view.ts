// Whether the server has the dashboards' shared Models view (shared/models-web), which the section "Models" of
// Activity mounts above its live table. The page learns it from the view's own resource: it has one answered question
// for the user that it shows (App, `useModelsView`); the view itself is the shared module's, which reads that resource
// again with its own client.
import { decodeModelsResponse } from 'models-web/models-ueba.js';
import { acceptUeba, boundedBytes, isUeba } from './transport/http.ts';
export const MODELS_VIEW_PATH = '/api/models/v1';
const NO_SUCH_PATH = 404;
/** What a question takes of its page: the request and the timer of its deadline. A window is one. */
export interface QuestionPage {
  fetch(url: string, init: RequestInit): Promise<Response>;
  setTimeout(run: () => void, delay: number): number;
  clearTimeout(id: number): void;
}
/** A question under way: `answer` never rejects; `cancel` gives the question up (its answer is then nobody's). */
export interface ModelsViewQuestion { readonly answer: Promise<boolean>; cancel(): void }

/** Whether an answer's body is the server's `Failure` ({code, message}); a body that cannot be read rejects. */
async function hasFailure(response: Response): Promise<boolean> {
  // A bare 404 must finish, not look like the page aborted its question.
  const bytes = await boundedBytes(response);
  if (!isUeba(response)) return false;
  let body: unknown;
  try { body = decodeModelsResponse(MODELS_VIEW_PATH, response.status, bytes); } catch { return false; }
  if (body === null || typeof body !== 'object') return false;
  const { code, message } = body as { code?: unknown; message?: unknown };
  return typeof code === 'string' && typeof message === 'string';
}

/**
 * Asks the server whether it has the Models view: one GET of the view's resource with the session's cookie and no
 * credential of its own. The answer is false, "no view", for one outcome alone: 404 without a `Failure` body, which
 * is what this server answers for a path it does not have, and so for the view's resource where its wiring mounts no
 * view. Everything else is true, and the section then shows the view, which says itself what it could read: the
 * view's answer; any other status; a 404 with a `Failure`, which is the view's own plane refusing; a request that
 * fails or whose body cannot be read; and a request that nothing has ended `deadlineMs` after it was sent, which the
 * question then ends itself (its head or its body, whichever is still to come). Without that deadline a server that
 * takes the request and never answers would hold it for as long as the page stays open.
 */
export function askModelsView(page: QuestionPage, deadlineMs: number): ModelsViewQuestion {
  const request = new AbortController();
  const deadline = page.setTimeout(() => request.abort(), deadlineMs);
  const answer = (async () => {
    try {
      const response = await page.fetch(MODELS_VIEW_PATH, { method: 'GET', credentials: 'same-origin', cache: 'no-store', redirect: 'error', headers: acceptUeba, signal: request.signal });
      return response.status !== NO_SUCH_PATH || await hasFailure(response);
    } catch { return true; } finally { page.clearTimeout(deadline); }
  })();
  return { answer, cancel: () => { page.clearTimeout(deadline); request.abort(); } };
}
