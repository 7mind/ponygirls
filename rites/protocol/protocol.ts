import { type BaboonBinCodec, decodeUeba, encodeUeba } from "../generated/typescript/BaboonSharedRuntime.js";
import { RunRequest } from "../generated/typescript/rites/worker/RunRequest.js";
import { RunResult } from "../generated/typescript/rites/worker/RunResult.js";
import { RunOutcome } from "../generated/typescript/rites/worker/RunOutcome.js";
import { VersionInfo } from "../generated/typescript/rites/worker/VersionInfo.js";

export const MAX_FRAME_BYTES = 1024 * 1024;
export const MAX_PROMPT_BYTES = 256 * 1024;
const MAX_IDENTIFIER_BYTES = 512;
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const FAILURE_CODE_PATTERN = /^[a-z][a-z0-9-]{0,63}$/;
const THINKING_LEVELS = ["off", "minimal", "low", "medium", "high", "xhigh", "max"] as const;

export class ProtocolError extends Error {
  constructor(readonly code: "invalid-frame" | "unsupported-version") {
    super(code);
    this.name = "ProtocolError";
  }
}

export function versionInfo(): VersionInfo {
  const current = RunRequest.BaboonDomainVersion;
  return new VersionInfo(current, current, [current]);
}

function invalid(): never {
  throw new ProtocolError("invalid-frame");
}

function text(value: string, maxBytes: number): void {
  if (typeof value !== "string" || !value.isWellFormed() || value.trim().length === 0) invalid();
  if (new TextEncoder().encode(value).byteLength > maxBytes) invalid();
}

function envelope(value: RunRequest | RunResult): void {
  if (typeof value?.protocolVersion !== "string") invalid();
  if (value.protocolVersion !== RunRequest.BaboonDomainVersion) throw new ProtocolError("unsupported-version");
  if (typeof value.runId !== "string" || !UUID_PATTERN.test(value.runId)) invalid();
}

function request(value: RunRequest): RunRequest {
  envelope(value);
  text(value.prompt, MAX_PROMPT_BYTES);
  for (const identifier of [value.model?.provider, value.model?.model]) {
    text(identifier, MAX_IDENTIFIER_BYTES);
    if (identifier.trim() !== identifier || /[\u0000-\u001f\u007f]/.test(identifier)) invalid();
  }
  if (!THINKING_LEVELS.some(level => level === value.model.thinkingLevel)) invalid();
  return value;
}

function result(value: RunResult): RunResult {
  envelope(value);
  if (value.outcome === RunOutcome.Completed) {
    if (value.failureCode !== undefined) invalid();
  } else if (value.outcome === RunOutcome.Failed || value.outcome === RunOutcome.Cancelled) {
    if (typeof value.failureCode !== "string" || !FAILURE_CODE_PATTERN.test(value.failureCode)) invalid();
  } else invalid();
  return value;
}

// One uint32 big-endian payload length and one compact UEBA value. The cap
// includes the prefix. The supervisor needs to recognize completion before
// EOF to arm the child-tree drain deadline, even when the pipe stays open.
export function frameComplete(frame: Uint8Array, maxBytes = MAX_FRAME_BYTES): boolean {
  return frame.byteLength > 4 && frame.byteLength <= maxBytes &&
    new DataView(frame.buffer, frame.byteOffset, 4).getUint32(0) === frame.byteLength - 4;
}

export function decodeFrame<T>(codec: BaboonBinCodec<T>, frame: Uint8Array, maxBytes: number): T {
  if (!frameComplete(frame, maxBytes)) invalid();
  try {
    return decodeUeba(codec, frame.subarray(4));
  } catch {
    return invalid();
  }
}

export class FrameTooLarge extends ProtocolError {
  constructor() { super("invalid-frame"); }
}

export function encodeFrame<T>(codec: BaboonBinCodec<T>, value: T, maxBytes: number): Uint8Array {
  const bytes = encodeUeba(codec, value);
  if (bytes.byteLength + 4 > maxBytes) throw new FrameTooLarge();
  const frame = new Uint8Array(bytes.byteLength + 4);
  new DataView(frame.buffer).setUint32(0, bytes.byteLength);
  frame.set(bytes, 4);
  return frame;
}

export function decodeRunRequest(frame: Uint8Array): RunRequest {
  return request(decodeFrame(RunRequest.binCodec(), frame, MAX_FRAME_BYTES));
}

export function encodeRunRequest(value: RunRequest): Uint8Array {
  return encodeFrame(RunRequest.binCodec(), request(value), MAX_FRAME_BYTES);
}

export function decodeRunResult(frame: Uint8Array): RunResult {
  return result(decodeFrame(RunResult.binCodec(), frame, MAX_FRAME_BYTES));
}

export function encodeRunResult(value: RunResult): Uint8Array {
  return encodeFrame(RunResult.binCodec(), result(value), MAX_FRAME_BYTES);
}
