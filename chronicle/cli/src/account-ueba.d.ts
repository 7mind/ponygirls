// The shared ESM copied beside the compiled CLI by scripts/copy-account.mjs.
import type { Json } from './json.js';
export function encodeAccountRequest(method: string, path: string, value: unknown): Uint8Array<ArrayBuffer>;
export function decodeAccountRequest(method: string, path: string, bytes: Uint8Array): Json;
export function encodeAccountResponse(method: string, path: string, status: number, value: unknown): Uint8Array<ArrayBuffer>;
export function decodeAccountResponse(method: string, path: string, status: number, bytes: Uint8Array): Json;
