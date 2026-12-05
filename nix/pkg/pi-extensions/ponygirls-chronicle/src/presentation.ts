/**
 * What a reading of the collector looks like: the state and the facts of the `/pony` row, its actions, the
 * groups of the status pane, and the same as text. Everything here is formatted from one reading and a clock.
 */
import { PONY_ENTER, formatAgo, formatBytes, formatCount, homeRelative, operatorDisplay, type Fact, type FactGroup, type FactSegment, type FactsState, type PonyAction, type PonySummary } from "@ponygirls/pi-ui";
import type { ControlsAnswer, TextAnswer, Unanswered } from "./collector.ts";
import type { CollectorSummary, PathCoverage, ScanCounters } from "./contract.ts";
import type { Reading } from "./readings.ts";

export const COMMAND = "chronicle";
export const TITLE = "Chronicle";

/** When a reading is shown, and for whom. */
export interface Shown {
  /** Milliseconds since the epoch. */
  readonly now: number;
  readonly home: string;
}

const STATUS: PonyAction = { key: PONY_ENTER, label: "status", command: COMMAND };
/** What the row offers whatever the collector's state: the pane. */
export const ENTRY_ACTIONS: readonly PonyAction[] = [STATUS];
const PAUSE: PonyAction = { key: "p", label: "pause uploads", command: `${COMMAND} pause` };
const RESUME: PonyAction = { key: "p", label: "resume uploads", command: `${COMMAND} resume` };
const EXCLUDE: PonyAction = { key: "x", label: "exclude this project", command: `${COMMAND} exclude` };
const INCLUDE: PonyAction = { key: "x", label: "include this project", command: `${COMMAND} include` };

const CONTROL_CHARACTERS = /[\u0000-\u001f\u007f-\u009f\u2028\u2029]+/g;
/** Control characters a text of several lines keeps: the line break and the tab. */
const UNPRINTABLE = /[\u0000-\u0008\u000b-\u001f\u007f-\u009f\u2028\u2029]/g;

/** A text of the collector as one line of a pane: it cannot move the cursor or restyle anything. */
function printed(value: string): string {
  return value.replace(CONTROL_CHARACTERS, " ").trim();
}

/** What the kit's display of text from outside leaves as it is: printable ASCII. */
const PLAIN = /^[\x20-\x7e]*$/;

/**
 * Text that names something of the file system, as a pane or a notice may show it: as it is when it is printable
 * ASCII, else in the kit's escaped form. A directory may be named anything, an escape sequence included.
 */
export function outsideText(text: string): string {
  return PLAIN.test(text) ? text : operatorDisplay(text);
}

/** A path as the pane and the notices show it: relative to the home directory, and safe to print. */
function shownPath(path: string, home: string): string {
  return outsideText(homeRelative(path, home));
}

function counted(count: number, one: string, several: string): string {
  return `${formatCount(count)} ${count === 1 ? one : several}`;
}

/** How the collector treats the project. */
export type Coverage =
  | { readonly kind: "collected" }
  /** The stored exclusion is the project itself or an alias of it: including the project lifts it. */
  | { readonly kind: "project"; readonly exclusion: string }
  | { readonly kind: "above"; readonly directory: string }
  | { readonly kind: "configuration" };

/** Whether `directory` lies above `path`; both are absolute and normalised. */
function above(directory: string, path: string): boolean {
  return directory !== path && path.startsWith(directory.endsWith("/") ? directory : `${directory}/`);
}

export function coverage(path: PathCoverage): Coverage {
  if (path.excludedByConfiguration) return { kind: "configuration" };
  if (path.excludedBy === null) return { kind: "collected" };
  return above(path.excludedBy, path.path) ? { kind: "above", directory: path.excludedBy } : { kind: "project", exclusion: path.excludedBy };
}

function lastScan(summary: CollectorSummary, now: number): string | null {
  return summary.lastRun === null ? null : `last scan ${formatAgo(summary.lastRun.at, now)}`;
}

/** The first failure that applies, in the order in which a user has to act on them. */
function failing(summary: CollectorSummary): string | null {
  const { queue, reporting, lastRun, server } = summary;
  if (queue.stopped > 0) return `${counted(queue.stopped, "upload", "uploads")} stopped`;
  if (queue.conflicts > 0) return counted(queue.conflicts, "conflict", "conflicts");
  if (reporting.error !== null) return "reports not accepted";
  if (lastRun !== null && lastRun.counters.uploadFailures > 0) return `${counted(lastRun.counters.uploadFailures, "upload", "uploads")} failed`;
  if (server.probe !== null && server.probe.outcome === "failed") return "server not reached";
  return null;
}

/** The server cannot take the uploads the collector is configured to send. */
function serverTooOld(summary: CollectorSummary): boolean {
  return summary.uploadProtocol === "parts" && summary.server.probe !== null && summary.server.probe.outcome === "unsupported";
}

function summaryState(summary: CollectorSummary, now: number): FactsState {
  const scan = lastScan(summary, now);
  if (summary.daemon === "stopped") return { text: scan === null ? "not running" : `not running · ${scan}`, state: "error" };
  const failure = failing(summary);
  if (failure !== null) return { text: `failing · ${failure}`, state: "error" };
  if (serverTooOld(summary)) return { text: "uploads held · server too old", state: "attention" };
  if (summary.controls.paused) {
    return { text: summary.queue.pending > 0 ? `paused · ${counted(summary.queue.pending, "upload", "uploads")} queued` : "paused", state: "settled" };
  }
  const tail = coverage(summary.path).kind !== "collected" ? "this project excluded" : scan === null ? "no scan yet" : scan;
  return { text: `collecting · ${tail}`, state: "ok" };
}

/** The state on the row and on the pane's title: the worst that applies. */
export function chronicleState(reading: Reading, now: number): FactsState {
  switch (reading.kind) {
    case "none": return { text: "reading the collector's status", state: "settled" };
    case "absent":
    case "unconfigured": return { text: "not installed", state: "settled" };
    case "disabled": return { text: "disabled", state: "settled" };
    case "uninitialized": return { text: "no collector state here", state: "settled" };
    case "failed": return { text: "status unreadable", state: "error" };
    case "summary": return summaryState(reading.summary, now);
  }
}

function daemonFact(summary: CollectorSummary, now: number): Fact {
  const scan = lastScan(summary, now);
  return { label: "Daemon", value: [
    summary.daemon === "running" ? { text: "running", state: "ok" } : { text: "not running", state: "error" },
    { text: scan === null ? "no scan yet" : scan },
  ] };
}

function coverageText(covered: Coverage, home: string): string {
  switch (covered.kind) {
    case "collected": return "this project is collected";
    case "project": return "this project is excluded";
    case "above": return `this project is excluded with ${shownPath(covered.directory, home)}`;
    case "configuration": return "this project is excluded by the collector's configuration";
  }
}

function uploadsFact(summary: CollectorSummary, home: string): Fact {
  return { label: "Uploads", value: [{ text: summary.controls.paused ? "paused" : "on" }, { text: coverageText(coverage(summary.path), home) }] };
}

/** The segments whose count is not zero. */
function nonZero(segments: readonly (FactSegment & { readonly count: number })[]): FactSegment[] {
  return segments.filter((segment) => segment.count > 0).map(({ text, state }) => state === undefined ? { text } : { text, state });
}

/** The sessions the scan discovered lead the segments: a scan with none of them discovered nothing. */
function scanFact(segments: FactSegment[]): Fact {
  return { label: "Last scan", value: segments.length > 0 ? segments : [{ text: "no sessions found" }] };
}

/** A counter that the scan did not have counts as nothing to show. */
function known(count: number | null): number {
  return count === null ? 0 : count;
}

function rowScanFact(counters: ScanCounters): Fact {
  return scanFact(nonZero([
    { count: counters.discovered, text: counted(counters.discovered, "session", "sessions") },
    { count: counters.scanned, text: `${formatCount(counters.scanned)} read` },
    { count: counters.uploaded, text: `${formatCount(counters.uploaded)} uploaded` },
    { count: counters.uploadFailures, text: `${counted(counters.uploadFailures, "upload", "uploads")} failed`, state: "error" },
    { count: counters.quarantined, text: `${formatCount(counters.quarantined)} quarantined`, state: "attention" },
    { count: known(counters.deferred), text: `${formatCount(known(counters.deferred))} deferred` },
  ]));
}

function paneScanFact(counters: ScanCounters): Fact {
  return scanFact(nonZero([
    { count: counters.discovered, text: counted(counters.discovered, "session", "sessions") },
    { count: counters.scanned, text: `${formatCount(counters.scanned)} read (${formatBytes(counters.scannedBytes)})` },
    { count: counters.unchanged, text: `${formatCount(counters.unchanged)} unchanged` },
    { count: counters.waiting, text: `${formatCount(counters.waiting)} waiting` },
    { count: counters.excluded, text: `${formatCount(counters.excluded)} excluded` },
    { count: known(counters.deferred), text: `${formatCount(known(counters.deferred))} deferred` },
    { count: counters.quarantined, text: `${formatCount(counters.quarantined)} quarantined`, state: "attention" },
  ]));
}

function uploadedFact(counters: ScanCounters): Fact {
  const segments = nonZero([
    { count: counters.uploaded, text: formatCount(counters.uploaded) },
    { count: known(counters.replacements), text: counted(known(counters.replacements), "replacement", "replacements") },
    { count: counters.uploadFailures, text: `${formatCount(counters.uploadFailures)} failed`, state: "error" },
  ]);
  return { label: "Uploaded", value: segments.length > 0 ? segments : [{ text: "nothing" }] };
}

function queueFact(summary: CollectorSummary): Fact {
  const { queue } = summary;
  const segments = nonZero([
    { count: queue.pending, text: `${counted(queue.pending, "upload", "uploads")} pending` },
    { count: queue.stopped, text: `${formatCount(queue.stopped)} stopped`, state: "error" },
    { count: queue.conflicts, text: counted(queue.conflicts, "conflict", "conflicts"), state: "error" },
    { count: queue.held, text: `${formatCount(queue.held)} held` },
  ]);
  return { label: "Queue", value: segments.length > 0 ? segments : [{ text: "empty" }] };
}

/** The server's host where the endpoint is a URL with one, else the endpoint as the collector names it. */
function serverName(endpoint: string): string {
  const host = URL.canParse(endpoint) ? new URL(endpoint).host : "";
  return host === "" ? printed(endpoint) : host;
}

function serverFact(summary: CollectorSummary, now: number): Fact {
  const { server, reporting, uploadProtocol } = summary;
  const value: FactSegment[] = [{ text: serverName(server.endpoint) }, { text: uploadProtocol === "parts" ? "part uploads" : "whole uploads" }];
  if (server.probe !== null && server.probe.outcome === "unsupported") {
    value.push(uploadProtocol === "parts" ? { text: "no part-upload API", state: "attention" } : { text: "no part-upload API" });
  }
  if (server.probe !== null && server.probe.outcome === "failed") {
    value.push({ text: server.probe.code === null ? "not reached" : `not reached (${printed(server.probe.code)})`, state: "error" });
  }
  if (reporting.error !== null) {
    const cause = reporting.cause === null ? "" : ` (${printed(reporting.cause)})`;
    value.push({ text: `reports not accepted: ${printed(reporting.error)}${cause}`, state: "error" });
  }
  if (reporting.acceptedAt !== null) value.push({ text: `last report acknowledged ${formatAgo(reporting.acceptedAt, now)}` });
  return { label: "Server", value };
}

/** What a reading without a summary has to say: why there is nothing more. */
function withoutSummary(reading: Exclude<Reading, { kind: "summary" }>): Fact[] {
  switch (reading.kind) {
    case "none": return [];
    case "absent": return [{ label: "Collector", value: [{ text: "its command was not found in this session's environment" }] }];
    case "unconfigured": return [{ label: "Collector", value: [{ text: "no collector configuration in this session's environment" }] }];
    case "disabled": return [{ label: "Collector", value: [{ text: "disabled in its configuration" }] }];
    case "uninitialized": return [{ label: "Collector", value: [{ text: "no state is visible here: it has not run yet, or a sandbox hides its state" }] }];
    case "failed": return [{ label: "Error", value: [{ text: printed(reading.reason), state: "error" }] }];
  }
}

function actions(summary: CollectorSummary): PonyAction[] {
  const covered = coverage(summary.path);
  return [
    STATUS,
    summary.controls.paused ? RESUME : PAUSE,
    ...(covered.kind === "collected" ? [EXCLUDE] : covered.kind === "project" ? [INCLUDE] : []),
  ];
}

/** The `/pony` row: its state, at most four facts, and the actions that apply to this reading. */
export function chronicleOverview(reading: Reading, shown: Shown): PonySummary {
  const state = chronicleState(reading, shown.now);
  if (reading.kind !== "summary") return { state, facts: [withoutSummary(reading)], actions: ENTRY_ACTIONS };
  const { summary } = reading;
  return {
    state,
    facts: [[
      daemonFact(summary, shown.now),
      uploadsFact(summary, shown.home),
      ...(summary.lastRun === null ? [] : [rowScanFact(summary.lastRun.counters)]),
      queueFact(summary),
    ]],
    actions: actions(summary),
  };
}

/** The groups of the status pane. */
export function chronicleFacts(reading: Reading, shown: Shown): FactGroup[] {
  if (reading.kind !== "summary") return [withoutSummary(reading)];
  const { summary } = reading;
  const exclusions = summary.controls.exclusions.map((exclusion) => ({ text: shownPath(exclusion, shown.home) }));
  return [
    [daemonFact(summary, shown.now), uploadsFact(summary, shown.home), serverFact(summary, shown.now)],
    summary.lastRun === null
      ? [{ label: "Last scan", value: [{ text: "none yet" }] }, queueFact(summary)]
      : [paneScanFact(summary.lastRun.counters), uploadedFact(summary.lastRun.counters), queueFact(summary)],
    [
      { label: "Project", value: [{ text: shownPath(reading.project, shown.home) }] },
      { label: "Excluded", value: exclusions.length > 0 ? exclusions : [{ text: "nothing" }] },
    ],
  ];
}

/** The pane's state and facts as text, for a session without the terminal UI. */
export function chronicleText(reading: Reading, shown: Shown): string {
  const lines = [`${TITLE}: ${chronicleState(reading, shown.now).text}`];
  for (const group of chronicleFacts(reading, shown)) {
    for (const fact of group) lines.push(`${fact.label}: ${fact.value.map((segment) => segment.text).join(" · ")}`);
  }
  return lines.join("\n");
}

/**
 * What the pane shows behind `d`: the collector's complete status once it was fetched, and until then why it is
 * not there. It is asked for only over a reading with a summary, so `reading` says why there is none.
 */
export function chronicleDetails(status: TextAnswer | null, reading: Reading): string {
  if (status !== null) {
    switch (status.kind) {
      case "text": return status.text.replace(UNPRINTABLE, " ").trimEnd();
      case "absent": return "The collector's complete status was not read: the collector is not installed.";
      case "failed": return `The collector's complete status was not read: ${printed(status.reason)}.`;
    }
  }
  switch (reading.kind) {
    case "none":
    case "summary": return "The collector's complete status is being read.";
    case "absent":
    case "unconfigured": return "No complete status: the collector is not installed.";
    case "disabled": return "No complete status: the collector is disabled.";
    case "uninitialized": return "No complete status: no collector state is visible here.";
    case "failed": return `No complete status: the collector's status is unreadable (${printed(reading.reason)}).`;
  }
}

/** The controls of the uploads as a whole, and those of this project. */
export type UploadsControl = "pause" | "resume";
export type ProjectControl = "exclude" | "include";
export type Control = UploadsControl | ProjectControl;

/** One sentence for the user after a control, and how loud it is. */
export interface Notice {
  readonly text: string;
  readonly level: "info" | "warning" | "error";
}

function why(unanswered: Unanswered): string {
  return unanswered.kind === "absent" ? "the collector is not installed" : printed(unanswered.reason);
}

/** Why a reading holds no summary, as the end of a sentence. */
function unread(reading: Exclude<Reading, { kind: "summary" }>): string {
  switch (reading.kind) {
    case "none": return "no answer yet";
    case "absent":
    case "unconfigured": return "the collector is not installed";
    case "disabled": return "the collector is disabled";
    case "uninitialized": return "no collector state is visible here";
    case "failed": return printed(reading.reason);
  }
}

/** What a pause or a resume did, in the words of the extension's own commands. */
export function uploadsNotice(control: UploadsControl, answer: ControlsAnswer): Notice {
  if (answer.kind !== "controls") return { text: `Chronicle uploads were not ${control === "pause" ? "paused" : "resumed"}: ${why(answer)}.`, level: "error" };
  return control === "pause"
    ? { text: `Chronicle uploads paused; queued uploads are kept. /${COMMAND} resume continues them.`, level: "info" }
    : { text: "Chronicle uploads resumed.", level: "info" };
}

/**
 * What excluding or including `project` did. `after` is the reading taken after it, and the notice claims no
 * more than the two say: what else excludes the project, so that the other command would not change it, comes
 * from the reading, and without a summary in it the notice says what the control answered and that the state
 * could not be read.
 */
export function projectNotice(control: ProjectControl, answer: ControlsAnswer, after: Reading, project: string, home: string): Notice {
  const name = shownPath(project, home);
  if (answer.kind !== "controls") {
    return { text: `${name} was not ${control === "exclude" ? "excluded from Chronicle" : "included in Chronicle again"}: ${why(answer)}.`, level: "error" };
  }
  if (after.kind !== "summary") {
    return { text: `The exclusion of ${name} is ${control === "exclude" ? "stored" : "removed"}. The collector's state could not be read afterwards: ${unread(after)}.`, level: "warning" };
  }
  const covered = coverage(after.summary.path);
  if (control === "exclude") {
    const excluded = `Chronicle no longer collects ${name}.`;
    switch (covered.kind) {
      case "configuration": return { text: `${excluded} The collector's configuration excludes it as well, and no command lifts that.`, level: "info" };
      case "above": return { text: `${excluded} ${shownPath(covered.directory, home)} is excluded as well and covers it; /${COMMAND} include does not lift that.`, level: "info" };
      case "project":
      case "collected": return { text: `${excluded} /${COMMAND} include collects it again.`, level: "info" };
    }
  }
  switch (covered.kind) {
    case "collected": return { text: `Chronicle collects ${name} again.`, level: "info" };
    case "above": return { text: `${name} is still excluded from Chronicle: ${shownPath(covered.directory, home)} is excluded and covers it.`, level: "warning" };
    case "project": return { text: `${name} is still excluded from Chronicle: the exclusion ${shownPath(covered.exclusion, home)} remains.`, level: "warning" };
    case "configuration": return { text: `${name} is still excluded from Chronicle by the collector's configuration.`, level: "warning" };
  }
}
