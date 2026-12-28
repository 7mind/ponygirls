import { sanitizeDisplay } from "./display.ts";
import type { GateCheckResult } from "./gate.ts";

const HOOK_OUTPUT_MAX = 2_000;
const DETAIL_PREVIEW_MAX = 256;

export interface OnPassedResult {
  status: "succeeded" | "failed" | "timed_out" | "not_started" | "uncertain" | "interrupted";
  exitCode: number | null;
  signal: string | null;
  timedOut: boolean;
  output: string;
}

export function noExit(status: "not_started" | "uncertain" | "interrupted", reason: string): OnPassedResult {
  return { status, exitCode: null, signal: null, timedOut: false, output: reason.slice(0, HOOK_OUTPUT_MAX) };
}

export function hookResult(result: GateCheckResult): OnPassedResult {
  const { exitCode } = result;
  const signal = result.streamed?.signal ?? result.signal ?? null;
  const timedOut = result.streamed?.timedOut ?? result.timedOut ?? false;
  const status = result.unconfirmed ? "uncertain" : result.cancelled ? "interrupted" : timedOut ? "timed_out"
    : exitCode === null && signal === null ? "not_started" : exitCode === 0 && !signal ? "succeeded" : "failed";
  return { status, exitCode, signal, timedOut, output: result.output.slice(0, HOOK_OUTPUT_MAX) };
}

/** Steering notices must not turn a command's output into controller instructions. */
export function hookNotice({ status, exitCode, signal }: Pick<OnPassedResult, "status" | "exitCode" | "signal">): string {
  const outcome = status === "succeeded" || status === "failed" ? status : `failed (${status.replace("_", " ")})`;
  return `onPassed ${outcome}, exit=${exitCode}${signal ? ` signal=${signal}` : ""}`;
}

export function hookDetail(candidateId: string, result: OnPassedResult): string {
  const preview = sanitizeDisplay(result.output.replace(/\s+/g, " ").trim(), DETAIL_PREVIEW_MAX);
  return `approved candidate ${candidateId}; ${hookNotice(result)}${preview ? `: ${preview}` : ""}`;
}
