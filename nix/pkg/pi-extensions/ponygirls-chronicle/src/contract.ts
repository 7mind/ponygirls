/**
 * What the collector's command-line program prints, as named types, and the checks that turn its output into
 * them. An answer that does not fit is refused whole with what is wrong in it: nothing is filled in.
 */

/** The collector's durable controls, as `--pause`, `--resume`, `--exclude` and `--unexclude` print them. */
export interface CollectorControls {
  readonly paused: boolean;
  /** Excluded directories, absolute. */
  readonly exclusions: readonly string[];
}

/** How the stored exclusions and the configuration treat the directory the summary was asked about. */
export interface PathCoverage {
  /** The directory as the collector normalised it. */
  readonly path: string;
  /** The stored exclusion that covers it: the directory itself, an alias of it or a directory above it. */
  readonly excludedBy: string | null;
  /** The collector's configuration excludes the sessions that worked there; no control lifts that. */
  readonly excludedByConfiguration: boolean;
}

export type UploadProtocol = "parts" | "whole";
export type ProbeOutcome = "supported" | "unsupported" | "failed";

/** The last time the collector asked the server whether it takes part uploads. */
export interface ServerProbe {
  readonly outcome: ProbeOutcome;
  readonly code: string | null;
  /** Milliseconds since the epoch. */
  readonly at: number;
}

/** What one scan counted. `deferred` and `replacements` are null in a scan saved before they were counted. */
export interface ScanCounters {
  readonly discovered: number;
  readonly scanned: number;
  readonly scannedBytes: number;
  readonly waiting: number;
  readonly excluded: number;
  readonly unchanged: number;
  readonly enqueued: number;
  readonly uploaded: number;
  readonly uploadFailures: number;
  readonly quarantined: number;
  readonly pending: number;
  readonly stopped: number;
  readonly conflicts: number;
  readonly deferred: number | null;
  readonly replacements: number | null;
}

export interface LastRun {
  /** Milliseconds since the epoch. */
  readonly at: number;
  readonly counters: ScanCounters;
}

export interface UploadQueue {
  readonly pending: number;
  readonly stopped: number;
  readonly conflicts: number;
  readonly held: number;
}

export interface Reporting {
  /** When the server last accepted a progress report, in milliseconds since the epoch. */
  readonly acceptedAt: number | null;
  readonly error: string | null;
  readonly cause: string | null;
}

export interface CollectorSummary {
  /** `running` while a process holds the collector's daemon lock. */
  readonly daemon: "running" | "stopped";
  readonly controls: CollectorControls;
  readonly path: PathCoverage;
  readonly uploadProtocol: UploadProtocol;
  readonly server: { readonly endpoint: string; readonly probe: ServerProbe | null };
  readonly lastRun: LastRun | null;
  readonly queue: UploadQueue;
  readonly diagnostics: number;
  readonly reporting: Reporting;
}

/** What `--summary PATH --json` prints with exit status 0. */
export type SummaryReply =
  /** The collector's configuration file does not exist: a host or a sandbox without the collector. */
  | { readonly kind: "unconfigured" }
  | { readonly kind: "disabled" }
  | { readonly kind: "uninitialized" }
  | { readonly kind: "summary"; readonly summary: CollectorSummary };

type Fields = Readonly<Record<string, unknown>>;

function fields(value: unknown, what: string): Fields {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error(`${what} is not an object`);
  return value as Fields;
}

function text(value: unknown, what: string): string {
  if (typeof value !== "string") throw new Error(`${what} is not a string`);
  return value;
}

function textOrNull(value: unknown, what: string): string | null {
  return value === null ? null : text(value, what);
}

function flag(value: unknown, what: string): boolean {
  if (typeof value !== "boolean") throw new Error(`${what} is not a boolean`);
  return value;
}

/** A count: a whole number that is not negative. */
function whole(value: unknown, what: string): number {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < 0) throw new Error(`${what} is not a whole number`);
  return value;
}

/** Milliseconds since the epoch. */
function instant(value: unknown, what: string): number {
  if (typeof value !== "number" || !Number.isFinite(value) || value < 0) throw new Error(`${what} is not an instant`);
  return value;
}

function oneOf<const Choice extends string>(value: unknown, choices: readonly Choice[], what: string): Choice {
  const found = choices.find((choice) => choice === value);
  if (found === undefined) throw new Error(`${what} is none of ${choices.join(", ")}`);
  return found;
}

function controls(value: unknown, what: string): CollectorControls {
  const offered = fields(value, what);
  const exclusions = offered.exclusions;
  if (!Array.isArray(exclusions)) throw new Error(`${what}.exclusions is not a list`);
  return {
    paused: flag(offered.paused, `${what}.paused`),
    exclusions: exclusions.map((item, index) => text(item, `${what}.exclusions[${index}]`)),
  };
}

function probe(value: unknown, what: string): ServerProbe {
  const offered = fields(value, what);
  return {
    outcome: oneOf(offered.outcome, ["supported", "unsupported", "failed"], `${what}.outcome`),
    code: textOrNull(offered.code, `${what}.code`),
    at: instant(offered.at, `${what}.at`),
  };
}

function counters(value: unknown, what: string): ScanCounters {
  const offered = fields(value, what);
  const count = (name: string): number => whole(offered[name], `${what}.${name}`);
  /** A counter that older scans did not have. */
  const later = (name: string): number | null => offered[name] === undefined ? null : count(name);
  return {
    discovered: count("discovered"), scanned: count("scanned"), scannedBytes: count("scannedBytes"), waiting: count("waiting"),
    excluded: count("excluded"), unchanged: count("unchanged"), enqueued: count("enqueued"), uploaded: count("uploaded"),
    uploadFailures: count("uploadFailures"), quarantined: count("quarantined"), pending: count("pending"), stopped: count("stopped"),
    conflicts: count("conflicts"), deferred: later("deferred"), replacements: later("replacements"),
  };
}

function lastRun(value: unknown, what: string): LastRun {
  const offered = fields(value, what);
  return { at: instant(offered.at, `${what}.at`), counters: counters(offered.counters, `${what}.counters`) };
}

function summary(offered: Fields): CollectorSummary {
  const path = fields(offered.path, "path");
  const server = fields(offered.server, "server");
  const queue = fields(offered.queue, "queue");
  const reporting = fields(offered.reporting, "reporting");
  return {
    daemon: oneOf(offered.daemon, ["running", "stopped"], "daemon"),
    controls: controls(offered.controls, "controls"),
    path: {
      path: text(path.path, "path.path"),
      excludedBy: textOrNull(path.excludedBy, "path.excludedBy"),
      excludedByConfiguration: flag(path.excludedByConfiguration, "path.excludedByConfiguration"),
    },
    uploadProtocol: oneOf(offered.uploadProtocol, ["parts", "whole"], "uploadProtocol"),
    server: { endpoint: text(server.endpoint, "server.endpoint"), probe: server.probe === null ? null : probe(server.probe, "server.probe") },
    lastRun: offered.lastRun === null ? null : lastRun(offered.lastRun, "lastRun"),
    queue: {
      pending: whole(queue.pending, "queue.pending"), stopped: whole(queue.stopped, "queue.stopped"),
      conflicts: whole(queue.conflicts, "queue.conflicts"), held: whole(queue.held, "queue.held"),
    },
    diagnostics: whole(offered.diagnostics, "diagnostics"),
    reporting: {
      acceptedAt: reporting.acceptedAt === null ? null : instant(reporting.acceptedAt, "reporting.acceptedAt"),
      error: textOrNull(reporting.error, "reporting.error"),
      cause: textOrNull(reporting.cause, "reporting.cause"),
    },
  };
}

function json(output: string): unknown {
  try {
    return JSON.parse(output);
  } catch {
    throw new Error("it is not JSON");
  }
}

/** The answer to `--summary PATH --json`, or an Error that names what does not fit. */
export function decodeSummaryReply(output: string): SummaryReply {
  const offered = fields(json(output), "the answer");
  if (offered.configured === false) return { kind: "unconfigured" };
  if (offered.enabled === false) return { kind: "disabled" };
  if (offered.initialized === false) return { kind: "uninitialized" };
  return { kind: "summary", summary: summary(offered) };
}

/** The control state a control command prints with `--json`, or an Error that names what does not fit. */
export function decodeControls(output: string): CollectorControls {
  return controls(json(output), "the answer");
}

/** The code of a failure as the program prints it on stderr, `{"code":"…"}`; null when stderr holds something else. */
export function decodeFailureCode(stderr: string): string | null {
  try {
    const offered: unknown = JSON.parse(stderr);
    if (typeof offered !== "object" || offered === null) return null;
    const code = (offered as Fields).code;
    return typeof code === "string" && code !== "" ? code : null;
  } catch {
    return null;
  }
}
