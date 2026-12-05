/**
 * The last answer to "what is the collector doing, and does it collect this project", and the schedule that
 * keeps it fresh: once at the start, then once a minute, every few seconds while the status pane is open, and
 * whenever something asks for a fresh one. What the overview and the pane show is formatted from this.
 */
import type { Collector, SummaryAnswer, TextAnswer } from "./collector.ts";
import type { CollectorSummary } from "./contract.ts";

/** How often the collector is asked while nothing of the extension is on screen. */
export const BACKGROUND_INTERVAL_MS = 60_000;
/** How often it is asked while the status pane is open. */
export const PANE_INTERVAL_MS = 5_000;

/** `at`: when the answer arrived, in milliseconds since the epoch. */
export type Reading =
  | { readonly kind: "none" }
  | { readonly kind: "absent"; readonly at: number }
  | { readonly kind: "unconfigured"; readonly at: number }
  | { readonly kind: "disabled"; readonly at: number }
  | { readonly kind: "uninitialized"; readonly at: number }
  | { readonly kind: "failed"; readonly reason: string; readonly at: number }
  /** `project`: the directory the summary's `path` answers for. */
  | { readonly kind: "summary"; readonly summary: CollectorSummary; readonly project: string; readonly at: number };

/** The session's project directory, or why it could not be determined. */
export type Project = { readonly kind: "resolved"; readonly path: string } | { readonly kind: "unresolved"; readonly reason: string };

/** What a question answers that came to its turn after the session ended. */
const ENDED: TextAnswer = { kind: "failed", reason: "the Pi session ended" };

/**
 * One question, asked one at a time. While an answer is under way at most one more question waits behind it,
 * and whoever asks meanwhile joins that one: a slow collector is never owed more than two answers. An answer
 * always comes from a question that started after it was asked for, so it shows what was changed before.
 */
class Fresh<Answer> {
  private readonly ask: () => Promise<Answer>;
  private underWay: Promise<Answer> | null = null;
  private waiting: Promise<Answer> | null = null;

  constructor(ask: () => Promise<Answer>) {
    this.ask = ask;
  }

  get busy(): boolean {
    return this.underWay !== null;
  }

  answer(): Promise<Answer> {
    // The waiting question is joined whether or not one is under way: in the instant the one under way has
    // settled and the waiting one has not begun, whoever asks would otherwise begin a second beside it.
    if (this.waiting !== null) return this.waiting;
    if (this.underWay === null) return this.begin();
    const waiting = this.underWay.then(() => {
      this.waiting = null;
      return this.begin();
    });
    this.waiting = waiting;
    return waiting;
  }

  private begin(): Promise<Answer> {
    const asked = this.ask();
    this.underWay = asked;
    void asked.then(() => { if (this.underWay === asked) this.underWay = null; });
    return asked;
  }
}

export interface ReadingsDeps {
  readonly collector: Collector;
  readonly project: Project;
  /** Milliseconds since the epoch. */
  readonly clock: () => number;
}

export class Readings {
  private readonly deps: ReadingsDeps;
  private reading: Reading = { kind: "none" };
  private readonly listeners = new Set<() => void>();
  /** Open panes: while there is one, the short interval applies. */
  private watchers = 0;
  private timer: ReturnType<typeof setInterval> | null = null;
  private readonly summaries = new Fresh(() => this.read());
  private readonly statuses = new Fresh(() => this.readStatus());
  private stopped = false;

  constructor(deps: ReadingsDeps) {
    this.deps = deps;
  }

  /** The last reading. A reading that failed replaced the one before it whole. */
  get last(): Reading {
    return this.reading;
  }

  /** Reads once and from then on at the interval that applies. */
  start(): void {
    this.arm();
    void this.refresh();
  }

  /** Ends the schedule: from now on nothing asks the collector, and a reading under way is dropped when it arrives. */
  stop(): void {
    this.stopped = true;
    this.disarm();
    this.listeners.clear();
  }

  /**
   * A pane opened: reads at once and at the short interval until the returned function is called; `changed`
   * runs after every reading until then.
   */
  watch(changed: () => void): () => void {
    this.listeners.add(changed);
    this.watchers += 1;
    this.arm();
    void this.refresh();
    let watching = true;
    return () => {
      if (!watching) return;
      watching = false;
      this.listeners.delete(changed);
      this.watchers -= 1;
      if (!this.stopped) this.arm();
    };
  }

  /**
   * A reading that starts now, or after the one under way: it shows what was changed before this call. Those who
   * ask while one already waits get that one.
   */
  refresh(): Promise<Reading> {
    return this.summaries.answer();
  }

  /** The collector's complete status as text, asked for with the bound of the readings. It is not held. */
  statusText(): Promise<TextAnswer> {
    return this.statuses.answer();
  }

  private arm(): void {
    this.disarm();
    this.timer = setInterval(() => {
      // A reading that takes longer than the interval is not joined by a second one.
      if (!this.summaries.busy) void this.refresh();
    }, this.watchers > 0 ? PANE_INTERVAL_MS : BACKGROUND_INTERVAL_MS);
    // Reading the collector's state is no reason to keep the process alive.
    this.timer.unref();
  }

  private disarm(): void {
    if (this.timer !== null) clearInterval(this.timer);
    this.timer = null;
  }

  private async ask(): Promise<Reading> {
    const { collector, project, clock } = this.deps;
    if (project.kind === "unresolved") return { kind: "failed", reason: project.reason, at: clock() };
    let answer: SummaryAnswer;
    try {
      answer = await collector.summary(project.path);
    } catch (error) {
      // The port answers instead of rejecting. One that rejects after all is a failed reading, not a silent gap.
      answer = { kind: "failed", reason: error instanceof Error ? error.message : String(error) };
    }
    const at = clock();
    switch (answer.kind) {
      case "summary": return { kind: "summary", summary: answer.summary, project: project.path, at };
      case "failed": return { kind: "failed", reason: answer.reason, at };
      case "absent":
      case "unconfigured":
      case "disabled":
      case "uninitialized": return { kind: answer.kind, at };
    }
  }

  private async readStatus(): Promise<TextAnswer> {
    if (this.stopped) return ENDED;
    try {
      return await this.deps.collector.statusText();
    } catch (error) {
      return { kind: "failed", reason: error instanceof Error ? error.message : String(error) };
    }
  }

  private async read(): Promise<Reading> {
    // A reading can come to its turn after the session ended: it waited behind one, or it follows a control.
    if (this.stopped) return this.reading;
    const reading = await this.ask();
    if (this.stopped) return this.reading;
    this.reading = reading;
    for (const changed of [...this.listeners]) changed();
    return reading;
  }
}
