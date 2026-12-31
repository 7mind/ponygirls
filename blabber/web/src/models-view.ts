/**
 * Whether the server has a Models view (the dashboard's page "Models", `shared/models-web`). Its store decides: a
 * server whose store keeps no readings of its models has none. The page learns it from the view's own resource, which
 * is no route of the contract and so is not asked through `Api`: only "no such operation" means no view. Any other
 * outcome, a refusal or a request without an answer among them, offers the view, which then shows its own state. The
 * request is the one the shared module makes: the session's cookie and `Accept`, and nothing that names an account.
 *
 * The question has the view's own deadline for a request (`MODELS_REQUEST_TIMEOUT_MS` of the shared module), on the
 * page's clock: a request that no answer has ended by then is ended by the page, and that too is an outcome which is
 * not "no such operation". Without it a server that takes the request and never answers would leave the page without
 * the entry and the outlet for as long as it stays open.
 */
import { UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { MODELS_REQUEST_TIMEOUT_MS } from "../../../shared/models-web/models-client.js";
import type { Clock } from "./workspace.ts";

export const MODELS_PATH = "/api/models/v1";
const NO_SUCH_OPERATION = 404;

export async function readModelsView(fetcher: typeof fetch, clock: Clock): Promise<boolean> {
  const deadline = new AbortController();
  const timer = clock.setTimeout(() => deadline.abort(), MODELS_REQUEST_TIMEOUT_MS);
  try {
    const response = await fetcher(MODELS_PATH, { headers: { Accept: UEBA_MEDIA_TYPE }, credentials: "same-origin", cache: "no-store", signal: deadline.signal });
    return response.status !== NO_SUCH_OPERATION;
  } catch { return true; } finally { clock.clearTimeout(timer); }
}
