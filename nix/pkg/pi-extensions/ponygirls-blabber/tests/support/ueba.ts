/** HTTP fixtures start from the generated projection but send and observe only compact bytes. */
import { type BaboonBinCodec, BaboonCodecContext, type BaboonJsonCodec, decodeUeba, encodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";

interface Message<T> {
  binCodec(): BaboonBinCodec<T>;
  jsonCodec(): BaboonJsonCodec<T>;
}

export function fields<T>(type: Message<T>, bytes: Uint8Array): unknown {
  return type.jsonCodec().encode(BaboonCodecContext.Default, decodeUeba(type.binCodec(), bytes));
}

export function encoded<T>(type: Message<T>, value: unknown): Uint8Array<ArrayBuffer> {
  return encodeUeba(type.binCodec(), type.jsonCodec().decode(BaboonCodecContext.Default, value));
}

export function binary(status: number, body: BodyInit, headers: Record<string, string> = {}): Response {
  return new Response(body, { status, headers: { "Content-Type": UEBA_MEDIA_TYPE, ...headers } });
}

export function success<T>(type: Message<T>, value: unknown): Response {
  return binary(200, encoded(type, value));
}

export function refusal(status: number, value: { code: string; message: string; reason?: string | null }, headers?: Record<string, string>): Response {
  return binary(status, encoded(Failure, value), headers);
}
