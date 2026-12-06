/**
 * Whether the server has a Models view (the dashboard's page "Models", `shared/models-web`). Its store decides: a
 * server whose store keeps no readings of its models has none. The page learns it from the view's own resource, which
 * is no route of the contract and so is not asked through `Api`: only "no such operation" means no view. Any other
 * outcome, a refusal or a request without an answer among them, offers the view, which then shows its own state. The
 * request is the one the shared module makes: the session's cookie and `Accept`, and nothing that names an account.
 */
export const MODELS_PATH = "/api/models/v1";
const NO_SUCH_OPERATION = 404;

export async function readModelsView(fetcher: typeof fetch): Promise<boolean> {
  let response: Response;
  try { response = await fetcher(MODELS_PATH, { headers: { Accept: "application/json" }, credentials: "same-origin", cache: "no-store" }); } catch { return true; }
  return response.status !== NO_SUCH_OPERATION;
}
