// The standalone build copies the shared, self-contained account codec beside client.js.
export function encodeAccountRequest(method: string, path: string, value: unknown): Uint8Array<ArrayBuffer>;
export function decodeAccountResponse(method: string, path: string, status: number, bytes: Uint8Array): object;
