import { dirname, join } from 'node:path';
import type { ExtensionAPI } from '@earendil-works/pi-coding-agent';
import {
  journalOf,
  sessionEnabledData,
  writeJsonPreferences,
} from '@ponygirls/pi-settings';
import {
  ENABLED_TYPE,
  MODEL_TYPE,
  FOCUS_TYPE,
  UPLOAD_TYPE,
  parseModel,
  type PreferenceStore,
  type StoredPreferences,
} from './preferences.ts';
import {
  changedProject,
  checkProjectDirectory,
  isUploadChange,
  projectLocation,
  readProjectAt,
  scopedConfiguration,
  validateProjectChanges,
  type CaptureChange,
  type ConfigurationContext,
  type ProjectChange,
  type ProjectClock,
  type ProjectSnapshot,
  type ScopedConfiguration,
} from './project-config.ts';
import { chronicleDestinationComplete, type ChroniclePreferences, type ChroniclePreferencesValue } from './chronicle-preferences.ts';
import { bindChronicleDestination } from './chronicle-upload.ts';
import { SessionSettingsReader } from './session-settings.ts';
import { acquireSettingsLock } from './store.ts';
import type { ScopedSettingsScope } from '@ponygirls/pi-settings';
import { alteringHistorianChanges, assertHistorianTarget, candidateHistorianModel, checkedHistorianChanges, historianSettingsSnapshot,
  historianSparseMutation, previewHistorianSettings, type HistorianSettingsSnapshot, type UploadSettingsReading } from './scoped-values.ts';

export interface ProjectApplyResult {
  status: 'applied' | 'unchanged';
}

/** Which kinds of setting a scoped Apply named. */
export interface ScopedApplyResult {
  /** Enablement, model or focus: what capture depends on. */
  capture: boolean;
  /** The switch for Chronicle summary uploads. */
  upload: boolean;
}

export function acquireProjectTargetLock(
  target: string,
): () => void {
  checkProjectDirectory(target);
  const release = acquireSettingsLock(
    join(dirname(target), '.historian-settings-lock'),
    target,
    'project',
  );
  try {
    checkProjectDirectory(target);
    return release;
  } catch (error) {
    release();
    throw error;
  }
}

function checkSignal(signal: AbortSignal): void {
  if (signal.aborted) {
    throw new Error('Historian settings operation cancelled');
  }
}

export class ProjectSettings {
  private readonly pi: Pick<ExtensionAPI, 'appendEntry'>;
  private readonly preferences: PreferenceStore;
  private readonly project: string;
  private readonly isCurrent: (
    ctx: ConfigurationContext,
  ) => boolean;
  private readonly clock: ProjectClock;
  private readonly chronicle: ChroniclePreferences;
  private readonly session = new SessionSettingsReader();

  private retired = false;

  constructor(
    pi: Pick<ExtensionAPI, 'appendEntry'>,
    preferences: PreferenceStore,
    project: string,
    isCurrent: (ctx: ConfigurationContext) => boolean,
    clock: ProjectClock,
    chronicle: ChroniclePreferences,
  ) {
    this.pi = pi;
    this.preferences = preferences;
    this.project = project;
    this.isCurrent = isCurrent;
    this.clock = clock;
    this.chronicle = chronicle;
  }

  dispose(): void {
    this.retired = true;
  }

  private guard(
    ctx: ConfigurationContext,
    signal: AbortSignal,
  ): void {
    checkSignal(signal);
    this.assertCurrent(ctx);
    checkSignal(signal);
  }

  private assertCurrent(ctx: ConfigurationContext): void {
    if (this.retired || !this.isCurrent(ctx)) {
      throw new Error('Historian settings context is stale');
    }
  }

  private readAt(
    ctx: ConfigurationContext,
    location: ProjectSnapshot,
    defaults: StoredPreferences,
  ): ScopedConfiguration {
    this.assertCurrent(ctx);
    const configuration = this.resolve(ctx, readProjectAt(location), defaults);
    this.assertCurrent(ctx);
    return configuration;
  }

  private resolve(
    ctx: ConfigurationContext,
    project: ProjectSnapshot,
    defaults: StoredPreferences,
  ): ScopedConfiguration {
    const files = this.preferences.unmergedSnapshot();
    return scopedConfiguration(
      ctx.sessionManager.getSessionId(),
      this.session.read(journalOf(ctx.sessionManager)),
      project,
      defaults,
      files,
    );
  }

  read(
    ctx: ConfigurationContext,
    defaults: StoredPreferences | null,
  ): ScopedConfiguration {
    const selected = defaults ?? this.preferences.read();
    const location = projectLocation(ctx, this.project);
    return this.readAt(ctx, location, selected);
  }

  private underProjectLock<T>(
    ctx: ConfigurationContext,
    defaults: StoredPreferences,
    use: (
      config: ScopedConfiguration,
      defaults: StoredPreferences,
    ) => T,
  ): T {
    const location = projectLocation(ctx, this.project);
    if (!location.trusted) {
      return use(
        this.readAt(ctx, location, defaults),
        defaults,
      );
    }

    const release = acquireProjectTargetLock(
      location.target,
    );
    try {
      return use(
        this.readAt(ctx, location, defaults),
        defaults,
      );
    } finally {
      release();
    }
  }

  withSnapshot<T>(
    ctx: ConfigurationContext,
    use: (
      config: ScopedConfiguration,
      defaults: StoredPreferences,
    ) => T,
  ): T {
    // Fixed ordering: agent-global lock, then common target lock.
    return this.preferences.withSnapshot(defaults =>
      this.underProjectLock(ctx, defaults, use),
    );
  }

  apply(
    ctx: ConfigurationContext,
    rawChanges: unknown,
    signal: AbortSignal,
  ): ProjectApplyResult {
    this.guard(ctx, signal);
    const changes = validateProjectChanges(rawChanges);
    if (changes.length === 0) {
      return { status: 'unchanged' };
    }
    return this.withSnapshot(ctx, (before, defaults) =>
      this.writeProject(ctx, before, defaults, changes, signal),
    );
  }

  /** Runs under the global lock and the lock of the project target, over the configuration read there. */
  private writeProject(
    ctx: ConfigurationContext,
    before: ScopedConfiguration,
    defaults: StoredPreferences,
    changes: readonly ProjectChange[],
    signal: AbortSignal,
  ): ProjectApplyResult {
    this.guard(ctx, signal);
    const proposed = changedProject(
      before.projectSnapshot,
      changes,
      this.clock,
    );

    const requestsOn = changes.some(
      change =>
        change.key === 'enabled' &&
        change.op === 'set' &&
        change.value,
    );

    if (
      requestsOn &&
      this.resolve(ctx, proposed, defaults).model === null
    ) {
      throw new Error(
        'Configure a Historian model before requesting project ON',
      );
    }

    if (
      proposed.document === before.projectSnapshot.document
    ) {
      return { status: 'unchanged' };
    }
    if (proposed.document === null) {
      throw new Error(
        'Historian project mutation lost its revision document',
      );
    }

    this.guard(ctx, signal);
    const location = projectLocation(ctx, this.project);
    checkSignal(signal);
    if (!location.trusted || location.target !== proposed.target || location.project !== proposed.project) {
      throw new Error('Historian project trust or settings target changed before write');
    }
    checkProjectDirectory(location.target);
    writeJsonPreferences(
      proposed.target,
      proposed.document,
    );
    return { status: 'applied' };
  }

  /** Unreadable upload settings are a reading, not a failure: the capture settings beside them stay readable and settable. */
  private uploadSettings(): UploadSettingsReading {
    let stored: ChroniclePreferencesValue;
    try { stored = this.chronicle.read(); }
    catch (error) { return { path: this.chronicle.path, readable: false, reason: error instanceof Error ? error.message : String(error) }; }
    return { path: this.chronicle.path, readable: true, enabled: stored.enabled, host: chronicleDestinationComplete(stored) ? new URL(stored.endpoint).host : null };
  }

  private scopedSnapshotAt(ctx: ConfigurationContext, configuration: ScopedConfiguration): HistorianSettingsSnapshot {
    this.assertCurrent(ctx);
    const snapshot = historianSettingsSnapshot(ctx, configuration, this.preferences.unmergedSnapshot(),
      this.preferences.readOverrides(), this.preferences.path, this.preferences.journalRoot(), this.session.read(journalOf(ctx.sessionManager)),
      this.uploadSettings());
    this.assertCurrent(ctx);
    return snapshot;
  }

  settingsSnapshot(ctx: ConfigurationContext): HistorianSettingsSnapshot {
    return this.withSnapshot(ctx, configuration => this.scopedSnapshotAt(ctx, configuration));
  }

  applyScoped(ctx: ConfigurationContext, scope: ScopedSettingsScope, rawChanges: unknown,
    signal: AbortSignal, expectedTarget: string): ScopedApplyResult {
    this.guard(ctx, signal);
    const changes = checkedHistorianChanges(rawChanges);
    if (scope !== 'global' && scope !== 'session' && scope !== 'project') throw new Error('Invalid Historian settings scope');
    const capture = changes.filter((change): change is CaptureChange => !isUploadChange(change));
    const upload = changes.find(isUploadChange);
    const result: ScopedApplyResult = { capture: capture.length > 0, upload: upload !== undefined };
    if (changes.length === 0) return result;
    const sessionId = ctx.sessionManager.getSessionId(), cwd = ctx.cwd;
    const boundary = (): void => {
      this.guard(ctx, signal);
      if (ctx.cwd !== cwd || ctx.sessionManager.getSessionId() !== sessionId) throw new Error('Historian settings context changed');
      this.guard(ctx, signal);
    };
    this.preferences.withDomainTransaction((defaults, _overrides, commit) => this.underProjectLock(ctx, defaults, fresh => {
      boundary();
      const snapshot = this.scopedSnapshotAt(ctx, fresh);
      assertHistorianTarget(snapshot, scope, expectedTarget);
      const saveCapture = (): void => {
        if (capture.length === 0) return;
        if (scope === 'project') {
          this.writeProject(ctx, fresh, defaults, capture, signal);
          return;
        }
        const requestsOn = capture.some(change => change.key === 'enabled' && change.op === 'set' && change.value);
        if (requestsOn && candidateHistorianModel(previewHistorianSettings(snapshot, scope, capture), scope) === null) throw new Error('Configure a Historian model before enabling');
        boundary();
        if (scope === 'global') {
          commit(historianSparseMutation(capture));
          return;
        }
        // A record that repeats what the session holds would move its position, which is part of the boundary key.
        const altering = alteringHistorianChanges(snapshot.session, capture);
        // Native logging may leave a prefix on failure; it is not a transaction.
        for (const change of altering) {
          if (change.key === 'enabled') continue;
          boundary();
          if (change.key === 'model') {
            const model = change.op === 'inherit' ? null : parseModel(change.value); boundary();
            this.pi.appendEntry(MODEL_TYPE, { version: 1, sessionId, model });
          } else {
            const focus = change.op === 'inherit' ? null : change.value; boundary();
            this.pi.appendEntry(FOCUS_TYPE, { version: 1, sessionId, focus });
          }
          boundary();
        }
        for (const change of altering) {
          if (change.key !== 'enabled') continue;
          const data = sessionEnabledData(sessionId, change.op === 'inherit' ? null : change.value); boundary();
          this.pi.appendEntry(ENABLED_TYPE, data); boundary();
        }
      };
      if (upload === undefined) {
        saveCapture();
        return;
      }
      // Fixed ordering: the Chronicle lock is taken last, under the global lock and the lock of the project target.
      this.chronicle.withTransaction((stored, write) => {
        // ON needs a complete destination and its token file. Both are checked before anything of this Apply is saved.
        const binding = upload.op === 'set' && upload.value ? bindChronicleDestination(stored) : null;
        const enabled = upload.op === 'inherit' ? null : upload.value;
        const tokenHash = binding === null ? stored.tokenHash : binding.tokenHash;
        const reason = (error: unknown): string => error instanceof Error ? error.message : String(error);
        if (scope === 'project') {
          // One write holds the capture settings and the switch, at the project location that was read, confirmed
          // and locked for this Apply: no part of it goes to a location resolved anew.
          this.writeProject(ctx, fresh, defaults, changes, signal);
        } else {
          saveCapture();
          try {
            boundary();
            if (scope === 'global') {
              // The global switch and the fingerprint are one write of one file.
              write({ ...stored, enabled, tokenHash });
            } else if (alteringHistorianChanges(snapshot.session, [upload]).length > 0) {
              const data = sessionEnabledData(sessionId, enabled); boundary();
              this.pi.appendEntry(UPLOAD_TYPE, data); boundary();
            }
          } catch (error) {
            if (capture.length === 0) throw error;
            throw new Error(`The other settings of this Apply were saved; Chronicle upload was not: ${reason(error)}`, { cause: error });
          }
        }
        if (scope === 'global' || binding === null) return;
        // The destination and its token fingerprint are global, whichever scope is switched on. The fingerprint is
        // stored last: an ON that failed above has bound nothing, also not for another session that is on.
        try {
          boundary();
          write({ ...stored, tokenHash });
        } catch (error) {
          throw new Error(`The settings of this Apply were saved; the fingerprint of the token was not stored, switch Chronicle upload on again to store it: ${reason(error)}`, { cause: error });
        }
      });
    }));
    return result;
  }

}
