// Asset copied unchanged from shared/account-web by scripts/build.mjs.
declare module '*/account/account-ueba.js' {
  export const ACCOUNT_RESPONSE_LIMIT: number;
  export function decodeAccountResponse(method: string, path: string, status: number, bytes: Uint8Array): Record<string, unknown>;
}
