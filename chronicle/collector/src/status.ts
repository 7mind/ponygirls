import { COLLECTION_PAUSED_TEXT, queueAdmission, uploadsPausedText, type Collector, type SourceLocation } from './collector.ts';
import { EVIDENCE_LIMITS } from './passes.ts';
import type { EntryStatus, IdentifierRefusal, RecordOverLimit, Spool, UploadProbe } from './spool.ts';
import type { Config, UploadProtocol } from './config.ts';
import { coveringExclusion, type Controls } from './controls.ts';
import { excludedPath } from './discovery.ts';
import { IDENTIFIER_UNICODE } from './unicode.ts';
import { holdReason } from './admission.ts';
import { SERVER_PAYLOAD_TOO_LARGE } from './ingest.ts';
import type { CollectorReport, Diagnostic, UploadsPaused } from './domain.ts';

export type CollectorStatus = ReturnType<Collector['status']>;
/** `files` and `unidentifiedFiles` are present when the sources were located (the dry run). */
export interface TombstoneReport {
  applied: boolean;
  policyChanged: { sourceKey: string; revision: number; acknowledged: boolean; files?: SourceLocation[] }[];
  unidentifiedFiles?: number;
  otherReasons: { sourceKey: string; reasons: string[] }[];
  unattributed: string[];
}
const BYTE_BASE = 1024;
const BYTE_UNITS = ['B', 'KiB', 'MiB', 'GiB', 'TiB', 'PiB'] as const;
const PATH_ID_DISPLAY_LENGTH = 12;

export function literal(value: string): string {
  return value.replace(/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/gu, character => `\\u${character.codePointAt(0)!.toString(16).padStart(4, '0')}`);
}
function count(value: number): string { return value.toLocaleString('en-US'); }
function bytes(value: number): string {
  let amount = value, unit = 0;
  while (amount >= BYTE_BASE && unit < BYTE_UNITS.length - 1) { amount /= BYTE_BASE; unit++; }
  return `${amount.toLocaleString('en-US', { maximumFractionDigits: 2 })} ${BYTE_UNITS[unit]}`;
}
function size(value: number): string { return `${bytes(value)} (${count(value)} bytes)`; }
function rootLabel(rootId: string, pathId: string): string { return `${literal(rootId)} [${literal(pathId.slice(0, PATH_ID_DISPLAY_LENGTH))}]`; }
const LIMIT_DESCRIPTIONS: Record<string, (measured: number, limit: number) => string> = {
  'snapshot-too-large': (measured, limit) => `file ${size(measured)} over maxFileBytes ${size(limit)}`,
  'message-limit': (measured, limit) => `${count(measured)} messages over maxMessages ${count(limit)}`,
  'payload-too-large': (measured, limit) => `encoded payload ${size(measured)} over maxPayloadBytes ${size(limit)}`,
  'admission-evidence-limit': (measured, limit) => `${size(measured)} of admission evidence over ${size(limit)}, or a path over ${count(EVIDENCE_LIMITS.valueBytes)} bytes`,
};
function identifierRefusalText(refusal: IdentifierRefusal): string {
  return `${literal(refusal.format)} session ${literal(refusal.pathId.slice(0, PATH_ID_DISPLAY_LENGTH))}: an identifier holds an unpaired UTF-16 surrogate (${IDENTIFIER_UNICODE}). This session is not uploaded; it is read again when the file changes.`;
}
/** The text of a source in `record-over-limit`, until its stat or a limit changes. */
export function recordOverLimitText(row: RecordOverLimit): string {
  return `${literal(row.format)} session ${literal(row.pathId.slice(0, PATH_ID_DISPLAY_LENGTH))}: record ${count(row.recordIndex)} is ${count(Number(row.size))} bytes, above the record limit of ${count(row.limit)} bytes (${row.limitSource} maxRecordBytes). This session is not uploaded. Raise maxRecordBytes on the collector and on the server (both, at most 134,217,728) and it is uploaded at the next scan.`;
}
const REPORT_CAUSES: Record<string, string> = { 'connection-reset': 'connection closed by the server before an answer', 'connection-refused': 'connection refused',
  'ack-too-large': 'acknowledgement over 64 KiB', 'invalid-ack': 'invalid acknowledgement', 'not-accepted': 'not accepted by the server',
  'request-too-large': 'report over 64 KiB', 'token-unavailable': 'token file unavailable', network: 'network failure' };
/** The text of a progress-report failure class (progress.ts `ReportError`). */
export function reportCause(cause: string): string {
  const timeout = /^timeout:(\d+)$/.exec(cause); if (timeout !== null) return `timed out after ${count(Number(timeout[1]))} ms`;
  const http = /^http:(\d{3})$/.exec(cause); if (http !== null) return `HTTP ${http[1]!}`;
  const network = /^network:(.+)$/.exec(cause); if (network !== null) return `network failure ${literal(network[1]!)}`;
  return Object.hasOwn(REPORT_CAUSES, cause) ? REPORT_CAUSES[cause]! : literal(cause);
}
function diagnosticLine(diagnostic: Diagnostic): string {
  const line = `  ${diagnostic.code === 'root-missing' ? 'root missing (root-missing)' : literal(diagnostic.code)}: ${rootLabel(diagnostic.rootId, diagnostic.pathId)}`;
  const limit = Object.hasOwn(LIMIT_DESCRIPTIONS, diagnostic.code) ? LIMIT_DESCRIPTIONS[diagnostic.code] : undefined;
  if (diagnostic.cause !== undefined) return `${line} · ${reportCause(diagnostic.cause)}`;
  const values = diagnostic.values === undefined ? '' : ` · ${count(diagnostic.values)} distinct paths (limit ${count(EVIDENCE_LIMITS.values)})`;
  return limit === undefined || diagnostic.measured === undefined || diagnostic.limit === undefined ? line : `${line} · ${limit(diagnostic.measured, diagnostic.limit)}${values}`;
}

export function formatTombstones(report: TombstoneReport): string {
  const plural = (value: number, noun: string): string => `${count(value)} ${noun}${value === 1 ? '' : 's'}`;
  const cleared = report.policyChanged.length;
  const lines = [report.applied
    ? cleared === 0 ? 'Cleared: none, no tombstone of a privacy or destination change is left' : `Cleared: ${plural(cleared, 'source')}, collected again at the next scan`
    : `Not collected since a privacy or destination change: ${cleared === 0 ? 'none' : plural(cleared, 'source')}`];
  for (const source of report.policyChanged) {
    lines.push(`  ${literal(source.sourceKey)} · ${source.acknowledged ? `last acknowledged revision ${count(source.revision)}` : 'never acknowledged'}`);
    if (source.files?.length === 0) lines.push('    no discovered file has this source');
    for (const file of source.files ?? []) lines.push(`    ${literal(file.path)} · ${size(file.bytes)}`);
  }
  if (cleared > 0 && report.unidentifiedFiles !== undefined && report.unidentifiedFiles > 0) lines.push(`${plural(report.unidentifiedFiles, 'discovered file')} could not be identified (over maxFileBytes, unreadable or incomplete); a source without a file may be among them.`);
  const others = report.otherReasons.length + report.unattributed.length;
  if (others > 0) lines.push(`Other tombstones, not cleared: ${count(others)}`);
  const byReasons = new Map<string, number>();
  for (const { reasons } of report.otherReasons) { const key = reasons.join(', '); byReasons.set(key, (byReasons.get(key) ?? 0) + 1); }
  for (const [reasons, number] of byReasons) lines.push(`  dropped for another reason (${literal(reasons)}): ${count(number)}`);
  if (report.unattributed.length > 0) lines.push(`  no recorded drop, reason unknown: ${count(report.unattributed.length)}`, ...report.unattributed.map(key => `    ${literal(key)}`));
  if (!report.applied && cleared > 0) lines.push('Dry run, nothing changed. --apply collects these sources again at the next scan.');
  return lines.join('\n') + '\n';
}

/** While uploads stay paused, the daemon repeats its journal line at most this often. */
export const PAUSE_NOTICE_INTERVAL_MS = 3_600_000;
/** The text of each state that holds every upload back, as `--status` and `--pause` show it. */
const PAUSE_TEXTS: Record<UploadsPaused, (endpoint: string) => string> = { 'server-upload-unsupported': endpoint => uploadsPausedText(literal(endpoint)), 'collection-paused': () => COLLECTION_PAUSED_TEXT };
/** The daemon's journal lines about a state that holds every upload back without counting a failure: one when it
 * begins, one per interval while it lasts, one when it ends. They name the server, never a path, token or session. */
export class PauseNotices {
  private current: { code: UploadsPaused; since: number; noticedAt: number } | null = null;
  constructor(private readonly endpoint: string) {}
  /** The line to write after a cycle that ended at `now` in the state `paused`, or null. */
  next(paused: UploadsPaused | null, now: number): string | null {
    const current = this.current;
    if (paused === null) {
      this.current = null;
      return current === null ? null : `Uploads are no longer paused: ${current.code} ended (since ${new Date(current.since).toISOString()}).`;
    }
    if (current?.code !== paused) { this.current = { code: paused, since: now, noticedAt: now }; return `${paused}: ${PAUSE_TEXTS[paused](this.endpoint)}`; }
    if (now - current.noticedAt < PAUSE_NOTICE_INTERVAL_MS) return null;
    current.noticedAt = now;
    return `${paused} since ${new Date(current.since).toISOString()}: ${PAUSE_TEXTS[paused](this.endpoint)}`;
  }
}

// Refused records and identifiers are shown on lines of their own while they last, not only in the scan that found them.
const listedDiagnostics = (diagnostics: Diagnostic[]): Diagnostic[] => diagnostics.filter(diagnostic => diagnostic.code !== 'record-over-limit' && diagnostic.code !== IDENTIFIER_UNICODE);
const probeText = (probe: UploadProbe): string => probe.outcome === 'failed' ? `not reached (${literal(probe.code ?? 'unknown')})` : probe.outcome === 'supported' ? 'has the part-upload API' : 'has no part-upload API';

const COMPACT_LIST_THRESHOLD = 5;
function formatDiagnosticGroups(diagnostics: Diagnostic[]): string[] {
  const groups = new Map<string, { count: number; min?: number; max?: number; limit?: number }>();
  for (const d of diagnostics) {
    const g = groups.get(d.code) ?? { count: 0 };
    g.count++;
    if (d.measured !== undefined) {
      g.min = g.min === undefined ? d.measured : Math.min(g.min, d.measured);
      g.max = g.max === undefined ? d.measured : Math.max(g.max, d.measured);
    }
    if (d.limit !== undefined) g.limit = d.limit;
    groups.set(d.code, g);
  }
  const out: string[] = [];
  for (const [code, g] of [...groups.entries()].sort((a, b) => b[1].count - a[1].count)) {
    const isBytes = code === 'snapshot-too-large' || code === 'payload-too-large' || code === 'admission-evidence-limit';
    const range = g.min === undefined || g.max === undefined ? ''
      : g.min === g.max ? ` (${isBytes ? bytes(g.min) : count(g.min)})`
      : ` (${isBytes ? `${bytes(g.min)} – ${bytes(g.max)}` : `${count(g.min)} – ${count(g.max)}`})`;
    const limit = g.limit === undefined ? '' : `, limit ${isBytes ? bytes(g.limit) : count(g.limit)}`;
    out.push(`  ${literal(code)}: ${count(g.count)}${range}${limit}`);
  }
  out.push('  (pass --verbose for individual diagnostic entries)');
  return out;
}

export function formatCollectorStatus(status: CollectorStatus, options: { verbose?: boolean } = {}): string {
  const verbose = options.verbose === true;
  const paused = status.uploadProtocol === 'parts' && status.server.probe?.outcome === 'unsupported';
  const lines = [...(paused ? [uploadsPausedText(literal(status.server.endpoint))] : []), 'Chronicle collector: enabled (configuration)', `Namespace: ${literal(status.namespace)}`,
    `Upload protocol: ${status.uploadProtocol}${status.uploadProtocol === 'parts' && status.server.probe !== null ? ` · server ${probeText(status.server.probe)}` : ''}`];
  lines.push(`Collection control: ${status.controls.paused ? 'paused' : 'resumed'} (durable; not daemon liveness)`, `Dynamic exclusions: ${count(status.controls.exclusions.length)}`);
  for (const path of status.controls.exclusions) lines.push(`  ${literal(path)}`);
  if (status.heldRequests.length > 0) lines.push(`Durable admission: ${count(status.heldRequests.length)} queued requests held (exact payloads retained)`);
  const report = status.lastRun;
  if (report === null) lines.push('No saved scan recorded.');
  else {
    const c = report.counters;
    lines.push(`Last saved scan started: ${new Date(report.at).toISOString()}`,
      `  Discovered: ${count(c.discovered)} · Scanned: ${count(c.scanned)} · Unchanged: ${count(c.unchanged)}`,
      `  Read: ${bytes(c.scannedBytes)}${verbose ? ` (${count(c.scannedBytes)} bytes)` : ''} · Waiting: ${count(c.waiting)} · Excluded: ${count(c.excluded)}${c.deferred === undefined ? '' : ` · Deferred by scan budget: ${count(c.deferred)}`}`,
      `  Enqueued: ${count(c.enqueued)} · Uploaded: ${count(c.uploaded)} · Upload failures: ${count(c.uploadFailures)}`,
      `  Quarantined: ${count(c.quarantined)} · Pending: ${count(c.pending)} · Stopped: ${count(c.stopped)} · Conflicts: ${count(c.conflicts)}${c.replacements === undefined ? '' : ` · Replacements: ${count(c.replacements)}`}`);
    if (report.roots.length > 0) {
      const activeRoots = verbose ? report.roots : report.roots.filter(r => r.discovered > 0 || r.scanned > 0 || r.waiting > 0 || r.excluded > 0 || r.quarantined > 0 || (r.deferred ?? 0) > 0);
      const hiddenRoots = report.roots.length - activeRoots.length;
      lines.push(`Roots in last saved scan (${count(activeRoots.length)}${hiddenRoots > 0 ? ` active of ${count(report.roots.length)}` : ''}):`);
      for (const root of activeRoots) lines.push(`  ${literal(root.format)} / ${rootLabel(root.rootId, root.pathId)}: discovered ${count(root.discovered)}, scanned ${count(root.scanned)}, read ${bytes(root.bytes)}, waiting ${count(root.waiting)}, excluded ${count(root.excluded)}, quarantined ${count(root.quarantined)}${root.deferred === undefined ? '' : `, deferred ${count(root.deferred)}`}`);
      if (hiddenRoots > 0) lines.push(`  (${count(hiddenRoots)} empty ${hiddenRoots === 1 ? 'root' : 'roots'} omitted; pass --verbose to list all)`);
    }
  }
  if (status.sources.length > 0) {
    const full = status.sources.filter(source => source.lastPass.kind === 'full'); const reasons = new Map<string, number>();
    for (const { lastPass } of full) reasons.set(lastPass.reason ?? 'unknown', (reasons.get(lastPass.reason ?? 'unknown') ?? 0) + 1);
    lines.push(`Pass 1, latest per file: ${count(status.sources.length - full.length)} incremental · ${count(full.length)} full${reasons.size === 0 ? '' : ` (${[...reasons].map(([reason, number]) => `${literal(reason)} ${count(number)}`).join(', ')})`}`);
  }
  const holds = new Map(status.diagnostics.flatMap(value => { const reason = holdReason(value); return reason === null ? [] : [[value.pathId, reason] as const]; }));
  const held = status.queue.filter(entry => holds.has(entry.sourceKey)).length;
  lines.push(status.queue.length === 0 ? 'Queue: empty' : `Queue: ${count(status.queue.length)} entries`);
  if (held > 0) lines.push(`Profile admission: ${count(held)} queued requests held (not eligible; payloads retained)`);
  for (const entry of status.queue) {
    const due = entry.status === 'pending' ? ` · next attempt: ${entry.nextAt === 0 ? 'due' : new Date(entry.nextAt).toISOString()}` : '';
    lines.push(`  ${literal(entry.requestId)}: ${literal(entry.status)} · attempts: ${count(entry.attempts)}${due} · source: ${literal(entry.sourceKey)}`);
    if (holds.has(entry.sourceKey)) lines.push(`    Admission: held · ${holds.get(entry.sourceKey)!}`);
    if (entry.error === SERVER_PAYLOAD_TOO_LARGE) lines.push(`    Error: refused by the server as too large (${SERVER_PAYLOAD_TOO_LARGE}) · payload ${size(entry.payloadBytes)}`);
    else if (entry.error !== null) lines.push(`    Error: ${literal(entry.error)}`);
  }
  if (status.uploads.length > 0) {
    const stoppedUploads = status.uploads.filter(u => u.status === 'stopped').length;
    lines.push(`Part uploads: ${count(status.uploads.length)}${stoppedUploads > 0 ? ` (${count(stoppedUploads)} stopped; run --retry-stopped while daemon is stopped)` : ''}`);
  }
  for (const upload of status.uploads) {
    const due = upload.status === 'pending' ? ` · next attempt: ${upload.nextAt === 0 ? 'due' : new Date(upload.nextAt).toISOString()}` : '';
    const sz = verbose
      ? `${size(Number(upload.newRawBytes))} new of ${size(Number(upload.rawBytes))}`
      : `${bytes(Number(upload.newRawBytes))} new of ${bytes(Number(upload.rawBytes))}`;
    const src = verbose ? ` · source: ${literal(upload.sourceKey)}` : '';
    lines.push(`  ${literal(upload.requestId)}: ${literal(upload.status)} · ${upload.append ? 'append' : 'replacement'} · ${sz} · parts acked: ${count(upload.partsAcked)} · attempts: ${count(upload.attempts)}${due}${src}`);
    if (upload.refused !== undefined) lines.push(`    Error: refused by the server as too large (upload-too-large) · ${upload.refused.unit === 'bytes' ? `${size(Number(upload.refused.measured))} over the server's maxRawBytes ${size(Number(upload.refused.limit))}` : `${count(Number(upload.refused.measured))} messages over the server's maxMessages ${count(Number(upload.refused.limit))}`}`);
    else if (upload.error !== null) lines.push(`    Error: ${literal(upload.error)}`);
  }
  if (status.unicodeRepairs.length > 0) lines.push(`Unicode repaired (unpaired UTF-16 surrogates replaced with U+FFFD in message text or metadata; raw unchanged): ${count(status.unicodeRepairs.length)} sources`);
  for (const repair of status.unicodeRepairs) lines.push(`  ${literal(repair.sourceKey)} · revision ${count(repair.revision)} · ${count(repair.replaced)} code units`);
  if (status.identifierRefusals.length > 0) lines.push(`Identifiers refused: ${count(status.identifierRefusals.length)}`);
  for (const refusal of status.identifierRefusals) lines.push(`  ${identifierRefusalText(refusal)}`);
  if (status.recordsOverLimit.length > 0) lines.push(`Records over the record limit: ${count(status.recordsOverLimit.length)}`);
  for (const row of status.recordsOverLimit) lines.push(`  ${recordOverLimitText(row)}`);
  const diagnostics = listedDiagnostics(status.diagnostics);
  lines.push(`Diagnostics: ${count(diagnostics.length)}`);
  if (!verbose && diagnostics.length > COMPACT_LIST_THRESHOLD) lines.push(...formatDiagnosticGroups(diagnostics));
  else for (const diagnostic of diagnostics) lines.push(diagnosticLine(diagnostic));
  lines.push(`Dropped: ${count(status.dropped.length)}`);
  if (!verbose && status.dropped.length > COMPACT_LIST_THRESHOLD) {
    const byReason = new Map<string, number>();
    for (const entry of status.dropped) byReason.set(entry.reason, (byReason.get(entry.reason) ?? 0) + 1);
    for (const [reason, n] of [...byReason.entries()].sort((a, b) => b[1] - a[1])) lines.push(`  ${literal(reason)}: ${count(n)}`);
    lines.push('  (pass --verbose for individual dropped request IDs)');
  } else {
    for (const entry of status.dropped) lines.push(`  ${literal(entry.requestId)}: ${literal(entry.reason)} · source: ${literal(entry.sourceKey)}`);
  }
  const reporting = status.reporting;
  lines.push(`Reporting: sequence ${literal(reporting.sequence)}, acknowledged ${reporting.acceptedSequence === null ? 'never' : literal(reporting.acceptedSequence)}`);
  if (reporting.acceptedAt !== null) lines.push(`  Last acknowledged: ${new Date(reporting.acceptedAt).toISOString()}`);
  if (reporting.error !== null) lines.push(`  Error: ${literal(reporting.error)}${reporting.cause === undefined || reporting.cause === null ? '' : ` · ${reportCause(reporting.cause)}`}`);
  lines.push('Saved local collection status; uploads do not imply completed server indexing.');
  return lines.join('\n') + '\n';
}

/** What `--summary PATH` reports; every field is always present. */
export interface CollectorSummary {
  /** Whether a process holds the daemon lock of the state directory: the daemon, or `--once`, `--retry` or `--drop` while it runs. */
  daemon: 'running' | 'stopped';
  controls: Controls;
  /** `excludedBy`: the dynamic exclusion that covers `path` or what it links to. `excludedByConfiguration`: the
   * configuration's `exclusions.projects` cover it, compared as the scan compares a recorded working directory. */
  path: { path: string; excludedBy: string | null; excludedByConfiguration: boolean };
  uploadProtocol: UploadProtocol;
  server: { endpoint: string; probe: UploadProbe | null };
  lastRun: Pick<CollectorReport, 'at' | 'counters'> | null;
  /** Whole payloads and part uploads together; `held` are those among them that `--status` lists in `heldRequests`. */
  queue: { pending: number; stopped: number; conflicts: number; held: number };
  /** The number of the `Diagnostics:` line of `--status`. */
  diagnostics: number;
  reporting: { acceptedAt: number | null; error: string | null; cause: string | null };
}
/** Reads the queue, the diagnostics, the controls and four saved records: not the sources, the dropped requests or the
 * refusals that `--status` lists. `path` is absolute. */
export function collectorSummary(config: Config, spool: Spool, daemonLockHeld: boolean, path: string): CollectorSummary {
  const { queued, uploads, diagnostics, controls, heldRequests } = queueAdmission(config, spool);
  const statuses = [...queued.map(({ entry }) => entry.status), ...uploads.map(entry => entry.status)];
  const entries = (status: EntryStatus): number => statuses.filter(value => value === status).length;
  const report = spool.report(); const reporting = spool.reporting();
  return {
    daemon: daemonLockHeld ? 'running' : 'stopped', controls,
    path: { path, excludedBy: coveringExclusion(path, controls.exclusions) ?? null, excludedByConfiguration: excludedPath(path, config.exclusions.projects) },
    uploadProtocol: config.uploadProtocol, server: { endpoint: config.endpoint, probe: spool.probe() },
    lastRun: report === null ? null : { at: report.at, counters: report.counters },
    queue: { pending: entries('pending'), stopped: entries('stopped'), conflicts: entries('conflict'), held: heldRequests.length },
    diagnostics: listedDiagnostics(diagnostics).length,
    reporting: { acceptedAt: reporting.acceptedAt, error: reporting.error, cause: reporting.cause ?? null },
  };
}
const SUMMARY_COUNTERS: [string, (counters: CollectorReport['counters']) => number | undefined, (value: number) => string][] = [
  ['Discovered', c => c.discovered, count], ['Scanned', c => c.scanned, count], ['Unchanged', c => c.unchanged, count], ['Read', c => c.scannedBytes, bytes],
  ['Waiting', c => c.waiting, count], ['Excluded', c => c.excluded, count], ['Deferred by scan budget', c => c.deferred, count],
  ['Enqueued', c => c.enqueued, count], ['Uploaded', c => c.uploaded, count], ['Upload failures', c => c.uploadFailures, count],
  ['Quarantined', c => c.quarantined, count], ['Pending', c => c.pending, count], ['Stopped', c => c.stopped, count], ['Conflicts', c => c.conflicts, count],
  ['Replacements', c => c.replacements, count]];
export function formatCollectorSummary(summary: CollectorSummary): string {
  const { path, queue, server, reporting } = summary;
  const exclusions = [...(path.excludedBy === null ? [] : [`excluded by ${literal(path.excludedBy)} (--exclude)`]), ...(path.excludedByConfiguration ? ['excluded by the configuration (exclusions.projects)'] : [])];
  const lines = [`Daemon: ${summary.daemon}`, `Collection control: ${summary.controls.paused ? 'paused' : 'resumed'}`,
    `Path: ${literal(path.path)} · ${exclusions.length === 0 ? 'not excluded' : exclusions.join(' · ')}`];
  if (summary.lastRun === null) lines.push('No saved scan recorded.');
  else {
    const counters = summary.lastRun.counters;
    const shown = SUMMARY_COUNTERS.flatMap(([label, read, format]) => { const value = read(counters); return value === undefined || value === 0 ? [] : [`${label}: ${format(value)}`]; });
    lines.push(`Last saved scan started: ${new Date(summary.lastRun.at).toISOString()}`, ...(shown.length === 0 ? [] : [`  ${shown.join(' · ')}`]));
  }
  const total = queue.pending + queue.stopped + queue.conflicts;
  const parts = [['Pending', queue.pending], ['Stopped', queue.stopped], ['Conflicts', queue.conflicts], ['Held among them', queue.held]] as const;
  lines.push(total === 0 ? 'Queue: empty' : `Queue: ${[`${count(total)} ${total === 1 ? 'entry' : 'entries'}`, ...parts.flatMap(([label, value]) => value === 0 ? [] : [`${label}: ${count(value)}`])].join(' · ')}`);
  if (summary.diagnostics > 0) lines.push(`Diagnostics: ${count(summary.diagnostics)}`);
  const probe = summary.uploadProtocol === 'parts' ? server.probe : null;
  lines.push(`Server: ${literal(server.endpoint)} · upload protocol ${summary.uploadProtocol}${probe === null ? '' : ` · ${probeText(probe)} · probed ${new Date(probe.at).toISOString()}`}`);
  if (reporting.error !== null) lines.push(`Reporting error: ${literal(reporting.error)}${reporting.cause === null ? '' : ` · ${reportCause(reporting.cause)}`}`);
  return lines.join('\n') + '\n';
}
