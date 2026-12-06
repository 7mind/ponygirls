/**
 * What the dashboard's own bundle takes of the shared Models view (`shared/models-web/models-client.js`, which the
 * page also loads as the view's module). The build loads that file under this name (`vite.config.ts`,
 * `MODELS_CLIENT`) and fails where the file exports no such name; this declaration gives the type alone.
 */
declare module "models-web/models-client.js" {
  /** The view's own deadline for a request, in milliseconds. */
  export const MODELS_REQUEST_TIMEOUT_MS: number;
}
