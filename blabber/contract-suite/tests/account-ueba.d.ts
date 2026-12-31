/** Self-contained JS bridge, needed by the real-server leg only. */
declare module "*/account-web/account-ueba.js" {
  export function encodeAccountRequest(method: string, path: string, value: unknown): Uint8Array<ArrayBuffer>;
  export function decodeAccountResponse(method: string, path: string, status: number, bytes: Uint8Array): Record<string, unknown>;
}
