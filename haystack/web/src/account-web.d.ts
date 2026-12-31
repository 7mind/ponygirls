declare module "account-web/account-ueba.js" {
  export const UEBA_MEDIA_TYPE: string;
  export function decodeAccountResponse(method: string, path: string, status: number, bytes: Uint8Array): object;
}
