import { dirname, join } from 'node:path';
import { existsSync, realpathSync } from 'node:fs';
import { performance } from 'node:perf_hooks';
import type { ExtensionAPI, ExtensionContext } from '@earendil-works/pi-coding-agent';
import { resolveProject } from '../../ponygirls-inbox/src/project.ts';
import { digest, evidenceFromEntry } from './evidence.ts';
import { HISTORY_CHANNEL, type HistoryFeed } from './feed.ts';
import { MAX_BATCH_EVENTS, MAX_PENDING_EVENTS, type Evidence, type SourceCursor } from './model.ts';
import { randomUUID } from 'node:crypto';
import type { PreferenceStore } from './preferences.ts';
import type { ScopedConfiguration } from './project-config.ts';
import { journalOf, type ScopedSettingsScope } from '@ponygirls/pi-settings';
import type { HistorianSettingsSnapshot } from './scoped-values.ts';
import { ProjectSettings, type ProjectApplyResult, type ScopedApplyResult } from './project-settings.ts';
import { ConfigurationFence, type ConfigurationObservation } from './configuration-fence.ts';
import { acquireSessionLock, JournalStore, LockHeld, type JournalBrowser, type JournalReader } from './store.ts';
import { JournalEntries } from './journal-entries.ts';
import { HistorianWorker, OBJECTIVE_VERSION } from './worker.ts';
import { MAX_RESPONSE_FAILURES, WorkerFailure, type AttemptFinish, type AttemptSummary, type FailureCode } from './attempt.ts';
import { formatDuration } from './duration.ts';
import { ChroniclePreferences, type ChroniclePreferencesValue } from './chronicle-preferences.ts';
import { chronicleTarget, type ChronicleBinding, type ChronicleStatus } from './chronicle-model.ts';
import { bindChronicleDestination, completeChronicleBinding, effectiveUpload, enabledChronicleBinding, configuredChronicleBinding, deliverChronicle, HttpChronicleTransport,
  CHRONICLE_TIMEOUT_MS, UPLOAD_BINDING_REQUIRED, type EffectiveUpload } from './chronicle-upload.ts';

export const RECONCILE_INTERVAL_MS = 10000;
const MAX_BASELINE_PAGES = 1000;
const PAGE_RECORDS = 128;
const RECENT_EPISODES = 12;
const RETRY_BASE_MS = 10000;
/** Failures in a row that are retried after the short, doubling wait; every later one waits STEADY_RETRY_MS. */
const QUICK_RETRIES = 2;
export const STEADY_RETRY_MS = 600000;
/** With more than one event in the batch, these failures mean that the batch does not fit: the next one is smaller. */
const OVERSIZED_BATCH_FAILURES: ReadonlySet<FailureCode> = new Set(['output-truncated', 'output-limit', 'context-capacity']);
const UPLOAD_SETTINGS_UNAVAILABLE = 'upload-settings-unavailable';
const UPLOAD_STORAGE_UNAVAILABLE = 'upload-storage-unavailable';
const UPLOADER_LOCK_UNAVAILABLE = 'uploader-lock-unavailable';
const CHRONICLE_STATUS_UNAVAILABLE = 'Chronicle upload: unavailable (invalid settings; no new upload authority)\n';

/** Summary uploads as the status pane shows them; `queue` is null while no journal is open. */
export type HistorianChronicleStatus =
  | { kind: 'unavailable' }
  | { kind: 'ready'; enabled: boolean; source: EffectiveUpload['source']; endpoint: string; uploading: boolean; queue: Omit<ChronicleStatus, 'error'> | null; error: string | null };
/** The values behind `status()`, for a structured view; `status()` stays the complete text. */
export type HistorianStatus =
  | { kind: 'fault'; message: string }
  | {
    kind: 'ready';
    enabled: boolean; enabledSource: ScopedConfiguration['enabledSource']; model: ScopedConfiguration['model'];
    project: string; journal: string; projectDigest: string;
    capturing: boolean; coverageNotices: number;
    activity: 'idle' | 'journaling' | 'draining'; pendingEvents: number; lastCommit: string | null;
    failures: number; nextAttemptInMs: number | null;
    chronicle: HistorianChronicleStatus; attempts: AttemptSummary | null;
    error: string | null; projectionError: string | null;
  };

export class HistorianController {
  private readonly pi: ExtensionAPI;
  private readonly preferences: PreferenceStore;
  private readonly ctx: ExtensionContext;
  /** The session that this controller journals for: what it commits is recorded as this session's. */
  readonly owner: string;
  readonly directory: string;
  private readonly project: string;
  private readonly changed: () => void;
  private readonly worker: HistorianWorker;
  private store: JournalStore | null = null;
  private release: (() => void) | null = null;
  private feed: HistoryFeed | null = null;
  private unsubscribe: (() => void) | null = null;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private timerAt = Number.POSITIVE_INFINITY;
  private request: AbortController | null = null;
  private working: Promise<void> | null = null;
  private capture: Promise<void> | null = null;
  private disposed = false;
  private attachmentBaseline = true;
  private failures = 0;
  private failureMessage: string | null = null;
  /**
   * The storage error of an attempt whose receipt could not be finished. That receipt stays `running` in the journal,
   * which admits one running attempt per session: nothing can be admitted until a restarted session reopens the journal.
   */
  private receiptFault: string | null = null;
  private retryAt = 0;
  private batchLimit = MAX_BATCH_EVENTS;
  private error: string | null = null;
  private projectionError: string | null = null;
  private lastCommit: string | null = null;
  private activeConfiguration: string | null = null;
  private readonly configurationFence = new ConfigurationFence();
  private readonly projectSettings: ProjectSettings;
  private readonly journalEntries = new JournalEntries();
  private readonly chroniclePreferences: ChroniclePreferences;
  private uploading: Promise<void> | null = null;
  private uploadRequest: AbortController | null = null;
  private uploadTarget: string | null = null;
  private uploadRetryAt = 0;
  private uploadError: string | null = null;

  constructor(pi: ExtensionAPI, preferences: PreferenceStore, ctx: ExtensionContext, changed: () => void) {
    this.pi = pi; this.preferences = preferences; this.ctx = ctx; this.owner = ctx.sessionManager.getSessionId();
    this.project = resolveProject(ctx.cwd); this.directory = join(preferences.journalRoot(), 'projects', digest(this.project)); this.changed = changed;
    this.chroniclePreferences = new ChroniclePreferences(join(dirname(preferences.path), 'historian-chronicle.json'));
    this.projectSettings = new ProjectSettings(pi, preferences, this.project,
      candidate => !this.disposed && candidate === this.ctx && candidate.sessionManager.getSessionId() === this.owner, { token: randomUUID }, this.chroniclePreferences);
    this.worker = new HistorianWorker(ctx.modelRegistry);
  }
  private observeConfiguration(config: ScopedConfiguration): { config: ScopedConfiguration; observation: ConfigurationObservation } {
    const observation = this.configurationFence.observe(config.boundaryKey);
    if (observation.changed) { this.activeConfiguration = null; this.request?.abort(); }
    return { config, observation };
  }
  private configurationFault(): void {
    this.configurationFence.invalidate(); this.attachmentBaseline = true;
    this.activeConfiguration = null; this.request?.abort();
  }
  private configuration(): { config: ScopedConfiguration; observation: ConfigurationObservation } {
    try { return this.observeConfiguration(this.projectSettings.read(this.ctx, null)); }
    catch (error) { this.configurationFault(); throw error; }
  }
  effective(): ScopedConfiguration { return this.configuration().config; }
  private withAuthorization<T>(key: string, use: (config: ScopedConfiguration) => T): T | undefined {
    try {
      return this.projectSettings.withSnapshot(this.ctx, config => {
        const current = this.observeConfiguration(config);
        if (this.disposed || !config.enabled || current.observation.key !== key) {
          this.schedule(0); return undefined;
        }
        return use(config);
      });
    } catch (error) { this.configurationFault(); throw error; }
  }
  private open(): JournalStore {
    if (this.store === null) {
      const stableDirectory = join(dirname(this.preferences.path), 'historian', 'projects', digest(this.project));
      const releaseStable = acquireSessionLock(stableDirectory, this.owner);
      let releaseJournal: (() => void) | null = null;
      const release = () => { try { if (releaseJournal !== null) releaseJournal(); } finally { releaseStable(); } };
      try {
        if (!existsSync(this.directory) || realpathSync(this.directory) !== realpathSync(stableDirectory)) {
          releaseJournal = acquireSessionLock(this.directory, this.owner);
        }
        const store = new JournalStore(join(this.directory, 'journal.sqlite'), this.project);
        try { store.interruptAttempts(this.owner); } catch (error) { store.close(); throw error; }
        this.store = store; this.release = release;
      }
      catch (error) { release(); throw error; }
    }
    return this.store;
  }
  private discoverFeed(): void {
    if (this.feed !== null) return;
    this.pi.events.emit(HISTORY_CHANNEL, { rootSessionId: this.owner, respond: (feed: HistoryFeed) => {
      if (this.disposed) return;
      if (this.feed !== null) throw new Error('Duplicate Historian history service');
      this.feed = feed; this.unsubscribe = feed.subscribe(() => this.schedule(100));
    } });
  }
  schedule(delay: number): void {
    if (this.disposed) return;
    const at = performance.now() + delay;
    if (this.timer !== null) {
      if (this.timerAt <= at) return;
      clearTimeout(this.timer);
    }
    this.timerAt = at;
    this.timer = setTimeout(() => { this.timer = null; void this.reconcile(); }, delay);
    this.timer.unref();
  }
  async reconcile(): Promise<void> {
    if (this.disposed) return;
    if (this.capture !== null) return this.capture;
    this.capture = this.collect().catch(error => this.fault(error, true)).finally(() => {
      this.capture = null;
      if (!this.disposed) { this.changed(); this.schedule(RECONCILE_INTERVAL_MS); }
    });
    return this.capture;
  }
  private async collect(): Promise<void> {
    let current: { config: ScopedConfiguration; observation: ConfigurationObservation };
    try { current = this.configuration(); }
    catch (error) { this.reconcileChronicle(null); throw error; }
    const config = current.config;
    this.reconcileChronicle(config);
    if (!config.enabled) {
      this.request?.abort(); this.activeConfiguration = null;
      if (this.store === null && existsSync(join(this.directory, 'journal.sqlite'))) this.open();
      if (this.store !== null) {
        const prior = this.store.state(this.owner);
        if (prior !== null && prior.enabled) this.store.capture(this.owner, false, prior.cursors, [], [`${new Date().toISOString()}: Capture disabled: this interval is not backfilled`]);
        this.projectMarkdown(this.store);
      }
      // Off ends a streak as applied settings do: a later ON starts without the old count, wait and message.
      this.error = this.receiptFault; this.failures = 0; this.retryAt = 0; return;
    }
    const model = config.model;
    if (model === null) throw new Error('Configure /historian model PROVIDER MODEL THINKING before enabling');
    const key = current.observation.key;
    if (this.activeConfiguration !== key) { this.request?.abort(); this.activeConfiguration = key; }
    const store = this.open(); this.discoverFeed();
    const previous = store.state(this.owner);
    const cursors = new Map((previous === null ? [] : previous.cursors).map(c => [c.sourceId, c.offset]));
    const baseline = this.attachmentBaseline || current.observation.baselineRequired || previous === null || !previous.enabled ||
      cursors.get('session-enabled-revision') !== config.enabledRevision ||
      (config.enabledGeneration !== null && cursors.get('global-enabled-generation') !== config.enabledGeneration);
    cursors.set('session-enabled-revision', config.enabledRevision);
    if (config.enabledGeneration === null) cursors.delete('global-enabled-generation');
    else cursors.set('global-enabled-generation', config.enabledGeneration);
    const capacity = MAX_PENDING_EVENTS - store.pending(this.owner);
    if (capacity < 0) throw new Error('Historian pending capacity invariant violated');
    const evidence: Evidence[] = []; const gaps: string[] = [];
    const main = this.journalEntries.read(journalOf(this.ctx.sessionManager));
    const start = baseline ? main.length : (cursors.get('main') ?? 0);
    if (start > main.length) throw new Error('Main history shrank; refusing to reset capture cursor');
    const end = Math.min(main.length, start + Math.min(PAGE_RECORDS, capacity));
    for (const entry of main.slice(start, end)) {
      const e = evidenceFromEntry(this.owner, 'root', entry); if (e !== null) evidence.push(e);
    }
    cursors.set('main', end);
    if (end < main.length && capacity > 0) this.schedule(100);
    if (this.feed === null) gaps.push('Subagent history feed unavailable; main-session evidence only');
    else {
      const feedBaseline = baseline || !cursors.has('feed-ready');
      if (feedBaseline && !baseline) gaps.push('Late subagent feed attachment: preceding descendant history was not backfilled');
      for (const source of this.feed.sources()) {
        if (source.rootSessionId !== this.owner) throw new Error('Foreign root in Historian source feed');
        if (!Number.isSafeInteger(source.reconstructedPrefixBytes) || source.reconstructedPrefixBytes < 0) throw new Error('Invalid reconstructed history prefix');
        const marker = `baseline:${source.sourceId}`;
        if (feedBaseline) cursors.set(marker, 1);
        const sourceBaseline = cursors.has(marker);
        let offset = Math.max(cursors.get(source.sourceId) ?? 0, source.reconstructedPrefixBytes);
        for (let pageNumber = 0; pageNumber < (sourceBaseline ? MAX_BASELINE_PAGES : 1); pageNumber++) {
          if (!sourceBaseline && evidence.length >= capacity) break;
          const limit = sourceBaseline ? PAGE_RECORDS : Math.min(PAGE_RECORDS, capacity - evidence.length);
          const page = await this.feed.read(source.sourceId, offset, limit);
          if (this.disposed) return;
          if (typeof page.ready !== 'boolean' || page.entries.length > limit) throw new Error('Invalid history page readiness/limit');
          if (page.nextOffset < offset || (!page.eof && page.nextOffset === offset)) throw new Error('History feed did not advance');
          if (!sourceBaseline) for (const entry of page.entries) {
            const e = evidenceFromEntry(source.sessionId, source.agentPath, entry); if (e !== null) evidence.push(e);
          }
          gaps.push(...page.gaps); offset = page.nextOffset;
          if (page.eof) {
            if (sourceBaseline && page.ready) cursors.delete(marker);
            break;
          }
          if (!sourceBaseline && evidence.length < capacity) this.schedule(100);
          if (sourceBaseline && pageNumber === MAX_BASELINE_PAGES - 1) throw new Error('History baseline exceeds bounded scan; not enabled');
        }
        cursors.set(source.sourceId, offset);
      }
      cursors.set('feed-ready', 1);
    }
    // Serialize synchronous capture/admission and commit with defaults mutations, never inference or feed I/O.
    this.withAuthorization(key, () => {
      if (baseline) gaps.push(`${new Date().toISOString()}: Activation/attachment boundary: earlier or offline history was not backfilled; only already captured pending evidence resumes`);
      store.capture(this.owner, true, [...cursors].map(([sourceId, offset]): SourceCursor => ({ sourceId, offset })), evidence, gaps);
      this.configurationFence.captured(key);
      this.attachmentBaseline = false;
      if (this.receiptFault === null && this.working === null && !this.worker.busy && performance.now() >= this.retryAt) {
        const batch = store.batch(this.owner, this.batchLimit);
        if (batch !== null) {
          const recent = store.recent(RECENT_EPISODES);
          const contextDigest = digest(JSON.stringify([batch.id, recent, model, config.focus, OBJECTIVE_VERSION]));
          const attempt = store.beginAttempt(batch, model, OBJECTIVE_VERSION, contextDigest);
          const started = performance.now(); let finalized = false;
          const finish = (result: Omit<AttemptFinish, 'durationMs' | 'endedAt'>) => {
            store.finishAttempt(attempt.id, { ...result, durationMs: performance.now() - started, endedAt: new Date().toISOString() });
            finalized = true;
          };
          const request = new AbortController(); this.request = request;
          this.working = this.worker.run(batch, recent, model, config.focus, request.signal)
            .then(result => {
              finish({ outcome: 'validated', failure: null, ...result.metrics });
              if (this.disposed || request.signal.aborted) return;
              // A commit that the journal rejects fails this attempt. Thrown inside the authorization it would pass for a
              // fault of the configuration, which aborts the request and starts a capture boundary.
              const commit = this.withAuthorization(key, (committing): { committed: true } | { committed: false; rejection: unknown } => {
                let uploadObserved = false;
                try {
                  try {
                    this.chroniclePreferences.withSnapshot(settings => {
                      uploadObserved = true;
                      // On without a binding: the revision is published locally and not queued; the status reports `upload-binding-required`.
                      const chronicle = effectiveUpload(committing.scopedUpload, settings).enabled ? completeChronicleBinding(settings) : null;
                      store.commit(batch, result.proposals, { ...result.meta, attemptId: attempt.id, ...(chronicle === null ? {} : { chronicle }) });
                    });
                  } catch (error) {
                    if (uploadObserved) throw error;
                    this.uploadError = UPLOAD_SETTINGS_UNAVAILABLE;
                    store.commit(batch, result.proposals, { ...result.meta, attemptId: attempt.id });
                    if (result.proposals.length > 0) this.ctx.ui.notify('Historian summaries saved locally; Chronicle upload settings unavailable, so these revisions were not queued (no backfill).', 'error');
                  }
                } catch (rejection) { return { committed: false, rejection }; }
                return { committed: true };
              });
              if (commit === undefined) return;
              if (!commit.committed) throw commit.rejection;
              this.projectMarkdown(store);
              this.lastCommit = new Date().toISOString(); this.failures = 0; this.error = null;
              this.batchLimit = Math.min(MAX_BATCH_EVENTS, this.batchLimit * 2);
            }).catch(error => {
              let reported = error;
              if (!finalized) {
                const failure = error instanceof WorkerFailure ? error : new WorkerFailure('runtime-error', { responseChars: null, usage: null });
                reported = failure;
                try { finish({ outcome: failure.code === 'cancelled' ? 'cancelled' : 'failed', failure: failure.code, ...failure.metrics, validation: failure.validation }); }
                catch (storageError) {
                  this.failures++; this.receiptFault = storageError instanceof Error ? storageError.message : String(storageError);
                  this.fault(storageError, true); return;
                }
              }
              if (this.disposed || request.signal.aborted) return;
              // The receipt records it; the smaller batch is due at once, as the wait before this attempt has passed.
              if (reported instanceof WorkerFailure && OVERSIZED_BATCH_FAILURES.has(reported.code) && batch.evidence.length > 1) { this.batchLimit = Math.floor(batch.evidence.length / 2); return; }
              const message = reported instanceof Error ? reported.message : String(reported);
              const repeated = this.failures > 0 && message === this.failureMessage;
              this.failures++; this.failureMessage = message;
              this.retryAt = performance.now() + (this.failures <= QUICK_RETRIES ? RETRY_BASE_MS * 2 ** (this.failures - 1) : STEADY_RETRY_MS);
              this.fault(reported, !repeated);
            })
            .finally(() => { this.working = null; if (this.request === request) this.request = null; if (!this.disposed) { this.changed(); this.schedule(100); } });
        }
      }
    });
    if (this.failures === 0 || this.receiptFault !== null) this.error = this.receiptFault;
    this.projectMarkdown(store);
  }
  chronicleConfiguration(): ChroniclePreferencesValue { return this.chroniclePreferences.read(); }
  private checkChronicleSnapshot(current: ChroniclePreferencesValue, expected: ChroniclePreferencesValue | null): void {
    if (expected !== null && JSON.stringify(current) !== JSON.stringify(expected)) throw new Error('Chronicle settings changed; reopen the dialog');
  }
  async configureChronicle(endpoint: string, tokenFile: string, expected: ChroniclePreferencesValue | null): Promise<void> {
    this.chroniclePreferences.update(previous => {
      this.checkChronicleSnapshot(previous, expected);
      return { enabled: false, endpoint, tokenFile, tokenHash: null,
        collectorNamespace: previous.collectorNamespace.length === 0 ? `historian-${randomUUID()}` : previous.collectorNamespace };
    });
    await this.chronicleSettingsChanged();
  }
  async enableChronicle(enabled: boolean, expected: ChroniclePreferencesValue | null): Promise<void> {
    this.chroniclePreferences.update(previous => {
      this.checkChronicleSnapshot(previous, expected);
      const tokenHash = enabled ? bindChronicleDestination(previous).tokenHash : previous.tokenHash;
      return { ...previous, enabled, tokenHash };
    });
    await this.chronicleSettingsChanged();
  }
  async retryChronicle(expected: ChroniclePreferencesValue | null): Promise<void> {
    if (this.uploading !== null) throw new Error('Chronicle upload is active; retry after it finishes');
    const release = acquireSessionLock(this.directory, 'chronicle-uploader');
    try { this.withUploadSnapshot((settings, upload) => {
      this.checkChronicleSnapshot(settings, expected);
      this.open().retryChronicle(enabledChronicleBinding(settings, upload));
    }); }
    finally { release(); }
    this.uploadRetryAt = 0; this.uploadError = null;
    await this.reconcile();
  }
  /** The global upload settings and the upload switch as it applies to this session, read under the locks in their fixed order: global preferences, project target, Chronicle preferences. */
  private withUploadSnapshot<T>(use: (settings: ChroniclePreferencesValue, upload: EffectiveUpload) => T): T {
    return this.projectSettings.withSnapshot(this.ctx, config =>
      this.chroniclePreferences.withSnapshot(settings => use(settings, effectiveUpload(config.scopedUpload, settings))));
  }
  /** Whether, by the settings as they are now, upload is on for this session and bound to the target that the delivery in flight was started for: what the upload pass decides. */
  private deliveryAuthorized(): boolean {
    try {
      const settings = this.chroniclePreferences.read();
      const binding = effectiveUpload(this.projectSettings.read(this.ctx, null).scopedUpload, settings).enabled ? completeChronicleBinding(settings) : null;
      return binding !== null && chronicleTarget(binding) === this.uploadTarget;
    } catch { return false; }
  }
  /**
   * After a change of upload settings the next pass starts from the settings as they are now, without the wait and the
   * error of the last one. A delivery in flight ends only when the change took its authority away; a change that a
   * narrower scope shadows leaves it running, since an aborted request counts as an attempt of its summary.
   */
  private async uploadSettingsChanged(): Promise<void> {
    const request = this.uploadRequest;
    if (request !== null && !this.deliveryAuthorized()) request.abort();
    if (request !== null && request.signal.aborted && this.uploading !== null) await this.uploading;
    this.uploadRetryAt = 0; this.uploadError = null;
  }
  private async chronicleSettingsChanged(): Promise<void> {
    await this.uploadSettingsChanged();
    await this.reconcile();
  }
  /** One upload pass. `config` is null when the configuration that holds the session's and the project's upload switch cannot be read. */
  private reconcileChronicle(config: ScopedConfiguration | null): void {
    let candidate: ChronicleBinding | null;
    try {
      if (config === null) throw new Error('Historian configuration unavailable');
      const settings = this.chroniclePreferences.read();
      if (this.uploadError === UPLOAD_SETTINGS_UNAVAILABLE) this.uploadError = null;
      if (!effectiveUpload(config.scopedUpload, settings).enabled) { this.uploadRequest?.abort(); this.uploadTarget = null; this.uploadError = null; return; }
      candidate = completeChronicleBinding(settings);
    } catch { this.uploadRequest?.abort(); this.uploadError = UPLOAD_SETTINGS_UNAVAILABLE; return; }
    // On without a binding delivers nothing. The status says so from the settings it reads itself, not from this pass.
    if (candidate === null) { this.uploadRequest?.abort(); this.uploadTarget = null; this.uploadError = null; return; }
    const binding = candidate;
    const target = chronicleTarget(binding);
    if (target !== this.uploadTarget) { this.uploadRequest?.abort(); this.uploadTarget = target; }
    if (this.uploading !== null) return;
    if (!existsSync(join(this.directory, 'journal.sqlite')) && this.store === null) { this.uploadError = null; return; }
    let store: JournalStore;
    try {
      store = this.open();
      // Another session of the project may have delivered what failed here.
      if (store.nextChronicle(binding) === null) { this.uploadError = null; return; }
    } catch { this.uploadError = UPLOAD_STORAGE_UNAVAILABLE; return; }
    if (performance.now() < this.uploadRetryAt) return;
    let release: () => void;
    try { release = acquireSessionLock(this.directory, 'chronicle-uploader'); }
    catch (error) {
      // The sessions of a project share one queue; the holder of the lock delivers and this session waits for its next pass.
      this.uploadError = error instanceof LockHeld ? null : UPLOADER_LOCK_UNAVAILABLE; return;
    }
    const request = new AbortController(); this.uploadRequest = request;
    this.uploading = deliverChronicle(store, binding, new HttpChronicleTransport(CHRONICLE_TIMEOUT_MS), request.signal, (expected, admit) => {
      let authorized = false;
      this.withUploadSnapshot((current, upload) => {
        if (this.disposed || request.signal.aborted || !upload.enabled || JSON.stringify(completeChronicleBinding(current)) !== JSON.stringify(expected)) return;
        admit(); authorized = true;
      });
      return authorized;
    })
      .then(result => {
        // A delivery that this controller aborted is superseded: what it returns late does not describe the present.
        if (request.signal.aborted) return;
        this.uploadError = result.error;
        this.uploadRetryAt = result.state === 'failed' ? performance.now() + RETRY_BASE_MS : 0;
        if (result.state === 'acknowledged') this.schedule(0);
      }).catch(() => { if (!request.signal.aborted) { this.uploadError = UPLOAD_STORAGE_UNAVAILABLE; this.uploadRetryAt = performance.now() + RETRY_BASE_MS; } })
      .finally(() => {
        release(); this.uploading = null;
        if (this.uploadRequest === request) this.uploadRequest = null;
        if (!this.disposed) { this.changed(); this.schedule(RECONCILE_INTERVAL_MS); }
      });
  }
  /**
   * The session's upload error by the settings just read. On without a complete binding is `upload-binding-required`
   * whatever the last pass found: another session may have reconfigured or bound the destination since. Every other
   * error is what the last pass left.
   */
  private uploadErrorBy(config: ScopedConfiguration, settings: ChroniclePreferencesValue): string | null {
    return effectiveUpload(config.scopedUpload, settings).enabled && completeChronicleBinding(settings) === null ? UPLOAD_BINDING_REQUIRED : this.uploadError;
  }
  chronicleStatus(): string {
    let config: ScopedConfiguration;
    try { config = this.effective(); } catch { return CHRONICLE_STATUS_UNAVAILABLE; }
    return this.chronicleStatusOf(config);
  }
  private chronicleStatusOf(config: ScopedConfiguration): string {
    try {
      const settings = this.chroniclePreferences.read();
      const upload = effectiveUpload(config.scopedUpload, settings);
      const binding = configuredChronicleBinding(settings);
      const status = this.store === null ? null : this.store.chronicleStatus(binding);
      return `Chronicle upload: ${upload.enabled ? 'ON' : 'OFF'} (${upload.source === 'default' ? 'default' : `${upload.source} setting`}; new commits only)\n` +
        `Chronicle destination: ${settings.endpoint || 'unconfigured'}\n` +
        `Chronicle delivery: ${this.uploading === null ? 'idle' : 'uploading'}; pending: ${status === null ? 'unknown (journal not open)' : status.pending}; stopped: ${status === null ? 'unknown' : status.stopped}; acknowledged: ${status === null ? 'unknown' : status.acknowledged}; paused/other destinations: ${status === null ? 'unknown' : status.otherDestinations}\n` +
        `Chronicle error: ${this.uploadErrorBy(config, settings) ?? (status === null ? null : status.error) ?? 'none'}\n` +
        'Only summary claims and provenance references are sent, never underlying evidence bodies. Existing claims may recur in new revisions. Chronicle indexing providers and account sharing apply. OFF retains queued work, does not retract admitted requests or delete remote copies.\n';
    } catch { return CHRONICLE_STATUS_UNAVAILABLE; }
  }
  private projectMarkdown(store: JournalStore): void {
    try { store.publishMarkdown(); this.projectionError = null; }
    catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      if (!this.disposed && message !== this.projectionError) this.ctx.ui.notify(`Historian Markdown projection: ${message}`, 'error');
      this.projectionError = message;
    }
  }
  private fault(error: unknown, notify: boolean): void {
    this.request?.abort(); this.error = error instanceof Error ? error.message : String(error);
    if (!this.disposed) { if (notify) this.ctx.ui.notify(`Historian: ${this.error}`, 'error'); this.changed(); }
  }
  /** The wait of the retry after a failure, while Historian is on; null when no retry is waiting. */
  private retryWaitMs(enabled: boolean): number | null {
    const wait = this.retryAt - performance.now();
    return enabled && this.failures > 0 && wait > 0 ? wait : null;
  }
  async settingsChanged(): Promise<void> {
    this.request?.abort(); this.failures = 0; this.retryAt = 0; this.batchLimit = MAX_BATCH_EVENTS;
    this.configuration();
    if (this.capture !== null) await this.capture;
    await this.reconcile();
  }
  async applyProjectSettings(changes: unknown, signal: AbortSignal): Promise<ProjectApplyResult> {
    const result = this.projectSettings.apply(this.ctx, changes, signal);
    if (result.status === 'applied') await this.settingsChanged();
    return result;
  }
  settingsSnapshot(): HistorianSettingsSnapshot {
    try {
      const snapshot = this.projectSettings.settingsSnapshot(this.ctx);
      const observation = this.configurationFence.observe(snapshot.boundaryKey);
      if (observation.changed) { this.activeConfiguration = null; this.request?.abort(); }
      return snapshot;
    } catch (error) { this.configurationFault(); throw error; }
  }
  async applyScopedSettings(scope: ScopedSettingsScope, changes: unknown, signal: AbortSignal, expectedTarget: string): Promise<void> {
    let applied: ScopedApplyResult;
    try { applied = this.projectSettings.applyScoped(this.ctx, scope, changes, signal, expectedTarget); }
    catch (error) {
      try { this.configuration(); }
      catch (observationError) { throw new AggregateError([error, observationError], 'Historian settings failed and current configuration is unavailable'); }
      throw error;
    }
    if (applied.upload) await this.uploadSettingsChanged();
    // The upload switch is no part of what capture depends on: applied alone, it leaves a running attempt and a failure streak as they are.
    if (applied.upload && !applied.capture) await this.reconcile();
    else await this.settingsChanged();
  }
  private attemptStatus(): string {
    if (this.store === null) return 'Attempt diagnostics: no journal open\n';
    const s = this.store.attemptSummary(this.owner);
    const recent = this.store.attempts(this.owner, 10).map(a =>
      `  ${a.id}: ${a.outcome}${a.failure === null ? '' : ` (${a.failure})`}; ${a.provider}/${a.model} (${a.thinking}); ${a.startedAt}; ${a.durationMs === null ? 'duration unknown' : `${Math.round(a.durationMs)} ms`}; batch ${a.batchId}`);
    const failures = this.store.recentResponseFailures().map(a =>
      `  ${a.endedAt} ${a.id}: ${a.failure} — ${a.validation.rule} at ${a.validation.path}; ${a.provider}/${a.model} (${a.thinking})`);
    return `Attempt totals: ${s.total}; validated: ${s.validated}; failed: ${s.failed}; recovered: ${s.recovered}; cancelled: ${s.cancelled}; interrupted: ${s.interrupted}; running: ${s.running}\n` +
      'This session, since diagnostics began. Admissions, not wire requests (SDK retries may occur). Validated is not published; interrupted means outcome unknown. Recovery means a later validated response for the same batch.\n' +
      (recent.length === 0 ? '' : `Latest attempts (maximum 10):\n${recent.join('\n')}\n`) +
      (failures.length === 0 ? '' : `Recent response validation failures (project; latest ${MAX_RESPONSE_FAILURES}):\n${failures.join('\n')}\n`);
  }
  status(): string {
    let config: ScopedConfiguration;
    try { config = this.effective(); } catch (error) { return `Historian ERROR: ${String(error)}`; }
    const state = this.store === null ? null : this.store.state(this.owner);
    const wait = this.retryWaitMs(config.enabled);
    return `Historian ${config.enabled ? 'ON' : 'OFF'} (${config.enabledSource})\n` +
      `Project: ${this.project}\nJournal: ${this.journalMarkdown}\n` +
      `Model origin: ${config.modelOrigin}\nFocus source: ${config.focusSource}\n` +
      `Model: ${config.model === null ? 'unconfigured' : `${config.model.provider}/${config.model.id} (${config.model.thinking})`} (${config.modelSource})\n` +
      `Activity: ${this.working !== null ? 'journaling' : this.worker.busy ? 'cancelled; waiting for provider drain' : 'idle'}; pending events: ${this.store === null ? 0 : this.store.pending(this.owner)}\n` +
      `Last commit this runtime: ${this.lastCommit ?? 'none'}; failed attempts in a row: ${this.failures}${wait === null ? '' : `; next attempt in ${formatDuration(wait)}`}\n` +
      (this.batchLimit === MAX_BATCH_EVENTS ? '' : `Batch limit: ${this.batchLimit} of ${MAX_BATCH_EVENTS} events (an answer did not fit)\n`) +
      this.chronicleStatusOf(config) + this.attemptStatus() +
      `Error: ${this.error ?? 'none'}\nMarkdown projection error: ${this.projectionError ?? 'none'}\nCoverage: ${state === null ? 'not capturing' : state.gaps.join('; ') || 'native transcript (not tool internals)'}\n` +
      'Configured provider receives this session family’s eligible evidence and shared published project episodes. Journals are historical, not current-state verification.';
  }
  private chronicleSnapshot(config: ScopedConfiguration): HistorianChronicleStatus {
    try {
      const settings = this.chroniclePreferences.read();
      const upload = effectiveUpload(config.scopedUpload, settings);
      const status = this.store === null ? null : this.store.chronicleStatus(configuredChronicleBinding(settings));
      return { kind: 'ready', enabled: upload.enabled, source: upload.source, endpoint: settings.endpoint, uploading: this.uploading !== null,
        queue: status === null ? null : { pending: status.pending, stopped: status.stopped, acknowledged: status.acknowledged, otherDestinations: status.otherDestinations },
        error: this.uploadErrorBy(config, settings) ?? (status === null ? null : status.error) };
    } catch { return { kind: 'unavailable' }; }
  }
  /** The same reads as `status()`, as values. */
  statusSnapshot(): HistorianStatus {
    let config: ScopedConfiguration;
    try { config = this.effective(); } catch (error) { return { kind: 'fault', message: error instanceof Error ? error.message : String(error) }; }
    const state = this.store === null ? null : this.store.state(this.owner);
    return {
      kind: 'ready', enabled: config.enabled, enabledSource: config.enabledSource, model: config.model,
      project: this.project, journal: this.journalMarkdown, projectDigest: digest(this.project),
      capturing: config.enabled && state !== null && state.enabled, coverageNotices: state === null ? 0 : state.gaps.length,
      activity: this.working !== null ? 'journaling' : this.worker.busy ? 'draining' : 'idle',
      pendingEvents: this.store === null ? 0 : this.store.pending(this.owner), lastCommit: this.lastCommit,
      failures: this.failures, nextAttemptInMs: this.retryWaitMs(config.enabled),
      chronicle: this.chronicleSnapshot(config), attempts: this.store === null ? null : this.store.attemptSummary(this.owner),
      error: this.error, projectionError: this.projectionError,
    };
  }
  /** Border badge state: null while Historian is off and healthy. */
  badge(): 'idle' | 'working' | 'attention' | null {
    if (this.error !== null || this.projectionError !== null || this.uploadError !== null) return 'attention';
    let config: ScopedConfiguration;
    try { config = this.effective(); } catch { return 'attention'; }
    // `upload-binding-required` as the status decides it, from the settings as they are.
    try { if (this.uploadErrorBy(config, this.chroniclePreferences.read()) !== null) return 'attention'; } catch { return 'attention'; }
    if (!config.enabled) return null;
    return this.working === null ? 'idle' : 'working';
  }
  /** Where the journal's Markdown projection is, whether or not it was written yet. */
  get journalMarkdown(): string { return join(this.directory, 'journal.md'); }
  /** The project's journal as this session has it open, for a reader of its episodes; null while the project has none. Nothing is opened or created for a reader. */
  journalReader(): (JournalReader & JournalBrowser) | null {
    if (this.store !== null) return this.store;
    if (!existsSync(join(this.directory, 'journal.sqlite'))) return null;
    throw new Error("the project journal is not open in this session; the Historian's status reports why");
  }
  /** Whether the journal is offered to the model: the project's journal has an episode, or Historian is on for this session. Throws where neither can be read. */
  recallOffered(): boolean {
    return (this.store !== null && this.store.hasEpisode()) || this.effective().enabled;
  }
  async dispose(): Promise<void> {
    this.disposed = true; this.projectSettings.dispose(); if (this.timer !== null) clearTimeout(this.timer); this.timer = null;
    this.unsubscribe?.(); this.unsubscribe = null; this.request?.abort(); this.uploadRequest?.abort();
    if (this.capture !== null) await this.capture;
    // Worker cancellation is bounded and late results are fenced by disposed above.
    if (this.working !== null) await this.working;
    if (this.uploading !== null) await this.uploading;
    const cleanup = () => { this.store?.close(); this.store = null; this.release?.(); this.release = null; };
    if (this.worker.busy) {
      this.ctx.ui.notify('Historian cancellation is awaiting provider drain; session ownership remains locked until it settles', 'warning');
      void this.worker.waitForIdle().then(cleanup).catch(error => console.error('Historian deferred cleanup failed:', error));
    } else cleanup();
  }
}
