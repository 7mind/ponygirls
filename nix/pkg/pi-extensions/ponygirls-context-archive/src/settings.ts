import { join } from 'node:path';
import { CONFIG_DIR_NAME, type ExtensionAPI, type ExtensionContext } from '@earendil-works/pi-coding-agent';
import { ScopedSettingsController, scopedBooleanField, resolveScopedSetting, type ScopedSettingFields, type ScopedSettingsScope, type ScopedSettingsOrigin, type ScopedSettingsSnapshot, type ScopedSettingChange } from '@ponygirls/pi-settings';
import { ScopedSettingsView } from '@ponygirls/pi-ui';
import { DEFAULT_PREFERENCES, validateThresholds, type PreferenceStore, type ArchiveProjectStore, type ArchiveValues } from './preferences.ts';
import { SESSION_PREFERENCES_TYPE, sessionOverrideFields, validateArchiveChanges, applyArchiveChanges } from './session-settings.ts';
import { HYBRID_ACCOUNT_ONLY, HYBRID_LABEL, hybridClosed, hybridDescription, hybridNote, type EmbeddingReading, type HybridPanes, type HybridSwitchPlace } from './hybrid-panes.ts';

type Context = Pick<ExtensionContext, 'cwd' | 'isProjectTrusted' | 'sessionManager'>;
export interface ArchiveSettingsSnapshot extends ScopedSettingsSnapshot<ArchiveValues> {
  readonly values: ArchiveValues;
  readonly sources: Readonly<Record<keyof ArchiveValues, ScopedSettingsOrigin>>;
}
export class ArchiveSettings {
  private readonly pi: Pick<ExtensionAPI, 'appendEntry'>;
  private readonly global: PreferenceStore;
  private readonly projects: (path: string) => ArchiveProjectStore;
  constructor(pi: Pick<ExtensionAPI, 'appendEntry'>, global: PreferenceStore, projects: (path: string) => ArchiveProjectStore) {
    this.pi = pi; this.global = global; this.projects = projects;
  }
  read(ctx: Context): ArchiveSettingsSnapshot {
    const path = join(ctx.cwd, CONFIG_DIR_NAME, 'context-archive.json');
    const projectTrusted = ctx.isProjectTrusted();
    if (typeof projectTrusted !== 'boolean') throw new Error('Project trust unavailable');
    const sessionId = ctx.sessionManager.getSessionId();
    const snapshot = { defaults: { enabled: DEFAULT_PREFERENCES.enabled, thresholds: validateThresholds(DEFAULT_PREFERENCES) }, managed: {},
      global: this.global.readOverrides(), project: projectTrusted ? this.projects(path).read() : {}, session: sessionOverrideFields(ctx.sessionManager.getEntries(), sessionId), projectTrusted,
      targets: { global: this.global.path, project: path, session: sessionId } };
    const enabled = resolveScopedSetting(snapshot, 'enabled', 'effective');
    const thresholds = resolveScopedSetting(snapshot, 'thresholds', 'effective');
    return { ...snapshot, values: { enabled: enabled.value, thresholds: thresholds.value }, sources: { enabled: enabled.origin, thresholds: thresholds.origin } };
  }
  apply(ctx: Context, scope: ScopedSettingsScope, changes: readonly ScopedSettingChange<ArchiveValues>[], signal: AbortSignal): void {
    signal.throwIfAborted();
    const checked = validateArchiveChanges(changes), sessionId = ctx.sessionManager.getSessionId(), cwd = ctx.cwd;
    const current = (): void => {
      signal.throwIfAborted();
      if (ctx.sessionManager.getSessionId() !== sessionId || ctx.cwd !== cwd) throw new Error('Archive settings target changed');
      if (scope === 'project' && ctx.isProjectTrusted() !== true) throw new Error('Project settings require a trusted project');
    };
    current(); if (checked.length === 0) return;
    if (scope === 'session') { this.pi.appendEntry(SESSION_PREFERENCES_TYPE, { version: 1, sessionId, changes: checked }); return; }
    if (scope === 'global') { const next = applyArchiveChanges(this.global.readOverrides(), checked); current(); this.global.writeOverrides(next); return; }
    if (scope !== 'project') throw new Error('Unknown settings scope');
    const store = this.projects(join(cwd, CONFIG_DIR_NAME, 'context-archive.json'));
    const next = applyArchiveChanges(store.read(), checked); current(); store.write(next);
  }
}

function archiveFields(ctx: ExtensionContext): ScopedSettingFields<ArchiveValues> {
  return {
    enabled: scopedBooleanField('Automatic context archival', 'Selectively archive visible context at completed boundaries. Recall of retained history remains available while off.'),
    thresholds: {
      kind: 'value', label: 'Archive watermarks', description: 'High/low watermarks form one indivisible setting; percentages satisfy 0 <= low < high <= 100.',
      decode: validateThresholds,
      equals: (left, right) => left.highWatermark === right.highWatermark && left.lowWatermark === right.lowWatermark,
      format: value => `${value.highWatermark * 100}% high / ${value.lowWatermark * 100}% low`,
      async edit(request) {
        const value = await ctx.ui.input('Archive high and low percentages', `${request.value.highWatermark * 100} ${request.value.lowWatermark * 100}`, { signal: request.signal });
        if (value === undefined || request.signal.aborted) return { kind: 'cancel' };
        const words = value.trim().split(/\s+/);
        if (words.length !== 2 || !words.every(word => /^(?:\d+(?:\.\d+)?|\.\d+)$/.test(word))) throw new Error('Enter HIGH LOW percentages');
        return { kind: 'set', value: validateThresholds({ highWatermark: Number(words[0]) / 100, lowWatermark: Number(words[1]) / 100 }) };
      },
    },
  };
}

export function createArchiveSettingsController(configuration: ArchiveSettings, ctx: ExtensionContext, applied: () => void): ScopedSettingsController<ArchiveValues> {
  return new ScopedSettingsController<ArchiveValues>({
    fields: archiveFields(ctx),
    order: ['enabled', 'thresholds'], inactive: () => '',
    adapter: { read: () => configuration.read(ctx), apply: (scope, changes, signal) => configuration.apply(ctx, scope, changes, signal), applied: () => applied() },
  });
}

/** The values of the pane that also holds the hybrid switch: the archive's own, and the switch, which is no member of the archive's settings. */
export interface ArchivePaneValues extends ArchiveValues { hybrid: boolean }
/** What the pane is given of the hybrid switch when it opens. */
export interface HybridRow {
  readonly panes: HybridPanes;
  /** The host's search settings, as read for this opening of the pane. */
  readonly embedding: EmbeddingReading;
  /** Whether the running session started with the mode. */
  sessionOn(): boolean;
}

/**
 * The settings pane with the row of the hybrid switch. The switch is one file of the account: it is the row's
 * global layer, or its managed layer where the path is a link, and the row is closed on the other tabs. The file is
 * read when the pane reads its settings and written when the global tab is saved; the archive's own settings are
 * read and applied as in the pane without the row.
 */
export function createArchiveSettingsControllerWith(configuration: ArchiveSettings, ctx: ExtensionContext, applied: () => void, hybrid: HybridRow): ScopedSettingsController<ArchivePaneValues> {
  // What the switch file says, as the pane's last reading of its settings found it; the controller reads them before it shows a row.
  let place: HybridSwitchPlace = { read: { kind: 'off' }, present: false, link: false };
  return new ScopedSettingsController<ArchivePaneValues>({
    fields: {
      ...archiveFields(ctx),
      hybrid: {
        ...scopedBooleanField(HYBRID_LABEL, ''),
        get description(): string { return hybridDescription(place, hybrid.embedding); },
        get closed(): Readonly<Record<ScopedSettingsScope, string>> { return hybridClosed(place); },
        // The switch is a file of its own, not a member of the archive's defaults.
        targets: { global: hybrid.panes.path },
      },
    },
    order: ['enabled', 'thresholds', 'hybrid'],
    inactive: (key, effective) => key === 'hybrid' ? hybridNote(place, hybrid.embedding, hybrid.sessionOn(), effective.hybrid) : '',
    adapter: {
      read(): ScopedSettingsSnapshot<ArchivePaneValues> {
        const own = configuration.read(ctx);
        place = hybrid.panes.place();
        // A file that says on or off is the global value; a faulty file and no file say nothing. A link is not the pane's, whatever it leads to.
        const said = place.present && place.read.kind !== 'faulty' ? { hybrid: place.read.kind === 'on' } : {};
        return { defaults: { ...own.defaults, hybrid: false }, managed: place.link ? { hybrid: place.read.kind === 'on' } : {}, global: place.link ? own.global : { ...own.global, ...said },
          project: own.project, session: own.session, projectTrusted: own.projectTrusted, targets: own.targets };
      },
      apply(scope, changes, signal): void {
        signal.throwIfAborted();
        const own: ScopedSettingChange<ArchiveValues>[] = [];
        let enabled: boolean | null | undefined;
        for (const change of changes) {
          if (change.key !== 'hybrid') own.push(change);
          else enabled = change.op === 'inherit' ? null : change.value;
        }
        if (enabled !== undefined) {
          if (scope !== 'global') throw new Error(HYBRID_ACCOUNT_ONLY);
          hybrid.panes.write(enabled);
        }
        if (own.length > 0) configuration.apply(ctx, scope, own, signal);
      },
      applied: () => applied(),
    },
  });
}
export function newArchiveSettingsView(): ScopedSettingsView { return new ScopedSettingsView('fullscreen'); }
