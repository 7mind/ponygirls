/** A synthetic collector and what the tests share about it. Nothing here comes from a real collector or session. */
import type { Collector, ControlsAnswer, SummaryAnswer, TextAnswer, Unanswered } from "../src/collector.ts";
import type { CollectorControls, CollectorSummary, ScanCounters } from "../src/contract.ts";
import type { Reading } from "../src/readings.ts";

export const HOME = "/home/u";
export const PROJECT = "/home/u/work/example-project";
/** 5 December 2026, noon UTC. */
export const NOW = Date.UTC(2026, 11, 5, 12, 0, 0);
export const SECOND = 1000;
export const MINUTE = 60 * SECOND;
export const HOUR = 60 * MINUTE;

/** What the collector knows apart from its controls and the directory it is asked about. */
export type CollectorState = Omit<CollectorSummary, "controls" | "path">;

export const COUNTERS: ScanCounters = {
  discovered: 12819, scanned: 25, scannedBytes: 12_700_000, waiting: 20, excluded: 0, unchanged: 12768, enqueued: 7, uploaded: 7,
  uploadFailures: 0, quarantined: 24, pending: 2, stopped: 0, conflicts: 0, deferred: 0, replacements: 1,
};

/** A daemon that scanned twelve seconds ago, with two uploads still queued. */
export const HEALTHY: CollectorState = {
  daemon: "running",
  uploadProtocol: "parts",
  server: { endpoint: "https://chronicle.example/api", probe: { outcome: "supported", code: null, at: NOW - 5 * MINUTE } },
  lastRun: { at: NOW - 12 * SECOND, counters: COUNTERS },
  queue: { pending: 2, stopped: 0, conflicts: 0, held: 0 },
  diagnostics: 24,
  reporting: { acceptedAt: NOW - 9 * SECOND, error: null, cause: null },
};

const NO_CONTROLS: CollectorControls = { paused: false, exclusions: [] };

/** Whether `directory` is `path` or lies above it. */
function covers(directory: string, path: string): boolean {
  return path === directory || path.startsWith(`${directory}/`);
}

/** The summary a collector with this state, these controls and this configuration gives for `path`. */
export function summaryFor(state: CollectorState, controls: CollectorControls, configured: readonly string[], path: string): CollectorSummary {
  const excludedBy = controls.exclusions.find((exclusion) => covers(exclusion, path));
  return {
    ...state,
    controls: { paused: controls.paused, exclusions: [...controls.exclusions] },
    path: { path, excludedBy: excludedBy === undefined ? null : excludedBy, excludedByConfiguration: configured.some((directory) => covers(directory, path)) },
  };
}

/** A reading of `PROJECT` taken at `NOW`: the healthy collector with `state` changed and these controls. */
export function reading(state: Partial<CollectorState>, controls: Partial<CollectorControls>, configured: readonly string[]): Reading {
  return { kind: "summary", summary: summaryFor({ ...HEALTHY, ...state }, { ...NO_CONTROLS, ...controls }, configured, PROJECT), project: PROJECT, at: NOW };
}

export const COLLECTING: Reading = reading({}, {}, []);

export type Mode = "summary" | "absent" | "unconfigured" | "disabled" | "uninitialized" | "failed";

/**
 * The port answered from memory: a collector whose state, controls and configuration a test sets, with the
 * controls' semantics of the real one. `asked` lists what was asked, in order.
 */
export class MemoryCollector implements Collector {
  mode: Mode = "summary";
  /** What a failed collector answers every question with. */
  reason = "spool-busy";
  state: CollectorState = HEALTHY;
  controls: CollectorControls = NO_CONTROLS;
  /** Directories the collector's configuration excludes. */
  configured: readonly string[] = [];
  status = "Chronicle collector status\nQueue: 2 pending\n";
  readonly asked: string[] = [];
  /** How often a session ended. */
  abandoned = 0;
  /** While not null, answers wait here until `release`. */
  private waiting: (() => void)[] | null = null;
  /** Whether only the complete status waits. */
  private statusOnly = false;

  /** From now on every answer waits for `release`. */
  hold(): void {
    this.waiting = [];
    this.statusOnly = false;
  }

  /** From now on the complete status waits for `release`; everything else answers. */
  holdStatus(): void {
    this.waiting = [];
    this.statusOnly = true;
  }

  release(): void {
    const waiting = this.waiting === null ? [] : this.waiting;
    this.waiting = null;
    for (const answer of waiting) answer();
  }

  private answered(asked: "status" | "other"): Promise<void> {
    const waiting = this.waiting;
    return waiting === null || (this.statusOnly && asked !== "status") ? Promise.resolve() : new Promise((resolve) => { waiting.push(resolve); });
  }

  private unanswered(): Unanswered | null {
    if (this.mode === "absent") return { kind: "absent" };
    if (this.mode === "failed") return { kind: "failed", reason: this.reason };
    return null;
  }

  /** Without its configuration the collector answers the summary alone. */
  private unconfigured(): Unanswered | null {
    return this.mode === "unconfigured" ? { kind: "failed", reason: "config-read-failed" } : null;
  }

  async summary(path: string): Promise<SummaryAnswer> {
    this.asked.push(`summary ${path}`);
    await this.answered("other");
    const unanswered = this.unanswered();
    if (unanswered !== null) return unanswered;
    if (this.mode === "disabled" || this.mode === "uninitialized" || this.mode === "unconfigured") return { kind: this.mode };
    return { kind: "summary", summary: summaryFor(this.state, this.controls, this.configured, path) };
  }

  private async control(asked: string, change: (controls: CollectorControls) => CollectorControls): Promise<ControlsAnswer> {
    this.asked.push(asked);
    await this.answered("other");
    const unanswered = this.unanswered() ?? this.unconfigured();
    if (unanswered !== null) return unanswered;
    if (this.mode === "disabled") return { kind: "failed", reason: "collector-disabled" };
    this.controls = change(this.controls);
    return { kind: "controls", controls: { paused: this.controls.paused, exclusions: [...this.controls.exclusions] } };
  }

  pause(): Promise<ControlsAnswer> { return this.control("pause", (controls) => ({ ...controls, paused: true })); }
  resume(): Promise<ControlsAnswer> { return this.control("resume", (controls) => ({ ...controls, paused: false })); }

  exclude(path: string): Promise<ControlsAnswer> {
    return this.control(`exclude ${path}`, (controls) => controls.exclusions.includes(path) ? controls : { ...controls, exclusions: [...controls.exclusions, path] });
  }

  include(path: string): Promise<ControlsAnswer> {
    return this.control(`include ${path}`, (controls) => ({ ...controls, exclusions: controls.exclusions.filter((exclusion) => exclusion !== path) }));
  }

  abandon(): void {
    this.abandoned += 1;
  }

  async statusText(): Promise<TextAnswer> {
    this.asked.push("status");
    await this.answered("status");
    const unanswered = this.unanswered() ?? this.unconfigured();
    return unanswered === null ? { kind: "text", text: this.mode === "disabled" ? "Chronicle collector: disabled\n" : this.status } : unanswered;
  }
}

/** Lets what was started settle: answers from memory arrive within the microtasks of a few turns. */
export async function settled(): Promise<void> {
  for (let turn = 0; turn < 5; turn += 1) await new Promise((resolve) => { setImmediate(resolve); });
}
