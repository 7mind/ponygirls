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
  parseModel,
  type PreferenceStore,
  type StoredPreferences,
} from './preferences.ts';
import {
  changedProject,
  checkProjectDirectory,
  projectLocation,
  readProjectAt,
  scopedConfiguration,
  validateProjectChanges,
  type ConfigurationContext,
  type ProjectChange,
  type ProjectClock,
  type ProjectSnapshot,
  type ScopedConfiguration,
} from './project-config.ts';
import { SessionSettingsReader } from './session-settings.ts';
import { acquireSettingsLock } from './store.ts';
import type { ScopedSettingsScope } from '@ponygirls/pi-settings';
import { alteringHistorianChanges, assertHistorianTarget, candidateHistorianModel, checkedHistorianChanges, historianSettingsSnapshot,
  historianSparseMutation, previewHistorianSettings, type HistorianSettingsSnapshot } from './scoped-values.ts';

export interface ProjectApplyResult {
  status: 'applied' | 'unchanged';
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
  private readonly session = new SessionSettingsReader();

  private retired = false;

  constructor(
    pi: Pick<ExtensionAPI, 'appendEntry'>,
    preferences: PreferenceStore,
    project: string,
    isCurrent: (ctx: ConfigurationContext) => boolean,
    clock: ProjectClock,
  ) {
    this.pi = pi;
    this.preferences = preferences;
    this.project = project;
    this.isCurrent = isCurrent;
    this.clock = clock;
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

  private scopedSnapshotAt(ctx: ConfigurationContext, configuration: ScopedConfiguration): HistorianSettingsSnapshot {
    this.assertCurrent(ctx);
    const snapshot = historianSettingsSnapshot(ctx, configuration, this.preferences.unmergedSnapshot(),
      this.preferences.readOverrides(), this.preferences.path, this.preferences.journalRoot(), this.session.read(journalOf(ctx.sessionManager)));
    this.assertCurrent(ctx);
    return snapshot;
  }

  settingsSnapshot(ctx: ConfigurationContext): HistorianSettingsSnapshot {
    return this.withSnapshot(ctx, configuration => this.scopedSnapshotAt(ctx, configuration));
  }

  applyScoped(ctx: ConfigurationContext, scope: ScopedSettingsScope, rawChanges: unknown,
    signal: AbortSignal, expectedTarget: string): void {
    this.guard(ctx, signal);
    const changes = checkedHistorianChanges(rawChanges);
    if (scope !== 'global' && scope !== 'session' && scope !== 'project') throw new Error('Invalid Historian settings scope');
    if (changes.length === 0) return;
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
      if (scope === 'project') {
        this.writeProject(ctx, fresh, defaults, changes, signal);
        return;
      }
      const requestsOn = changes.some(change => change.key === 'enabled' && change.op === 'set' && change.value);
      if (requestsOn && candidateHistorianModel(previewHistorianSettings(snapshot, scope, changes), scope) === null) throw new Error('Configure a Historian model before enabling');
      boundary();
      if (scope === 'global') {
        commit(historianSparseMutation(changes));
        return;
      }
      // A record that repeats what the session holds would move its position, which is part of the boundary key.
      const altering = alteringHistorianChanges(snapshot.session, changes);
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
    }));
  }

}
