/**
 * The port to the local Chronicle collector: what the extension asks of it. `ProgramCollector` answers by running
 * the collector's command-line program; the extension's tests use one that answers from memory.
 *
 * No method rejects. What went wrong is an answer: the program is absent, or it failed with a reason.
 */
import type { CollectorControls, SummaryReply } from "./contract.ts";

/** Why there is no answer: the program cannot be started because it is not there, or the question failed. */
export type Unanswered =
  | { readonly kind: "absent" }
  /** `reason`: the program's failure code, or one sentence part that says what happened. */
  | { readonly kind: "failed"; readonly reason: string };

export type SummaryAnswer = SummaryReply | Unanswered;
export type ControlsAnswer = { readonly kind: "controls"; readonly controls: CollectorControls } | Unanswered;
export type TextAnswer = { readonly kind: "text"; readonly text: string } | Unanswered;

export interface Collector {
  /**
   * The collector's state and how it treats the directory `path` (absolute), or that there is no collector to
   * speak of: none configured, a disabled one, one without visible state. Changes nothing.
   */
  summary(path: string): Promise<SummaryAnswer>;
  /** Hold collection and uploads back; queued uploads are kept. */
  pause(): Promise<ControlsAnswer>;
  resume(): Promise<ControlsAnswer>;
  /** Stop collecting sessions recorded in or under `path`. */
  exclude(path: string): Promise<ControlsAnswer>;
  /** Remove the exclusion of `path`; an exclusion of a directory above it stays and still covers it. */
  include(path: string): Promise<ControlsAnswer>;
  /** The collector's complete status as text for people. Changes nothing. */
  statusText(): Promise<TextAnswer>;
  /**
   * The session that asked is over: every question under way or waiting its turn answers as failed now, and
   * nothing started for it is left behind. Later questions are answered as before.
   */
  abandon(): void;
}
