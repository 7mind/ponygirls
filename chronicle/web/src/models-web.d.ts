/**
 * What the dashboard's own bundle takes of the shared Models view (`shared/models-web/models-client.js`, which the page
 * also loads as the view's module). The build loads that file under this name (`vite.config.ts`, `MODELS_CLIENT`) and
 * fails where the file exports no such name; this declaration gives the type alone.
 */
declare module 'models-web/models-client.js' {
  /** The view's own deadline for a request, in milliseconds. */
  export const MODELS_REQUEST_TIMEOUT_MS: number;
}
declare module 'models-web/models-ueba.js' {
  export function decodeModelsResponse(path: string, status: number, bytes: Uint8Array): unknown;
  export function encodeModelsResponse(path: string, status: number, value: unknown): Uint8Array<ArrayBuffer>;
}
declare module 'account-web/account-ueba.js' {
  export function decodeAccountResponse(method: string, path: string, status: number, bytes: Uint8Array): unknown;
}
