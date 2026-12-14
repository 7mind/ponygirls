import type {
  ExtensionContext,
} from '@earendil-works/pi-coding-agent';
import {
  ScopedSettingsController,
  scopedBooleanField,
  type ScopedSettingChange,
  type ScopedSettingFields,
  type ScopedSettingsScope,
  type ScopedSettingsSnapshot,
} from '@ponygirls/pi-settings';
import {
  ScopedSettingsView,
} from '@ponygirls/pi-ui';
import { text } from './model.ts';
import { modelKey, parseModel } from './preferences.ts';
import {
  HISTORIAN_SETTINGS_ORDER,
  type HistorianSettingsSnapshot,
  type HistorianValues,
} from './scoped-values.ts';
import type { WorkerModel } from './worker.ts';

export interface HistorianSettingsCallbacks {
  current(): boolean;

  read(): HistorianSettingsSnapshot;

  apply(
    scope: ScopedSettingsScope,
    changes: readonly ScopedSettingChange<HistorianValues>[],
    signal: AbortSignal,
    expectedTarget: string,
  ): Promise<void>;

  applied(
    snapshot: ScopedSettingsSnapshot<HistorianValues>,
    scope: ScopedSettingsScope,
  ): void;
}

function modelText(model: WorkerModel | null): string {
  return model === null
    ? 'unconfigured'
    : `${model.provider}/${model.id} (${model.thinking})`;
}

function requireCurrent(
  current: () => boolean,
  signal: AbortSignal,
): void {
  signal.throwIfAborted();
  if (!current()) {
    throw new Error('Historian settings context is stale');
  }
  signal.throwIfAborted();
}

const CAPTURE_DESCRIPTION = 'Journals this session family: while on, the provider of the worker model receives its eligible evidence.';
const UPLOAD_LABEL = 'Chronicle upload';
const UPLOAD_COVERAGE = 'Only summaries committed while it is on are uploaded.';
const NEEDS_DESTINATION = 'needs a destination';
const UPLOAD_SETTINGS_UNREADABLE = 'upload settings unreadable';

export function createHistorianSettingsController(
  callbacks: HistorianSettingsCallbacks,
  ctx: ExtensionContext,
): ScopedSettingsController<HistorianValues> {
  let latest = callbacks.read();

  const fields: ScopedSettingFields<HistorianValues> = {
    enabled: {
      ...scopedBooleanField(
        'Historian capture',
        CAPTURE_DESCRIPTION,
      ),
      get description(): string {
        return [
          CAPTURE_DESCRIPTION,
          `Configured journal root (read-only): ${latest.configuredJournalRoot}.`,
          'Managed journal-root changes require controller reload and do not migrate journals.',
        ].join(' ');
      },
    },

    model: {
      kind: 'value',
      label: 'Worker model',
      get description(): string {
        const managed = latest.managed.model ?? null;
        return [
          'Edit one complete PROVIDER MODEL THINKING value.',
          `Managed model (read-only): ${modelText(managed)}.`,
          'Use Inherit to remove this scope’s override.',
        ].join(' ');
      },
      decode(value: unknown): WorkerModel | null {
        return value === null ? null : parseModel(value);
      },
      equals(left, right): boolean {
        return modelKey(left) === modelKey(right);
      },
      format: modelText,
      async edit(request) {
        requireCurrent(
          () => callbacks.current(),
          request.signal,
        );

        const placeholder = request.value === null
          ? 'PROVIDER MODEL THINKING'
          : [
              request.value.provider,
              request.value.id,
              request.value.thinking,
            ].join(' ');

        const input = await ctx.ui.input(
          'Historian model: PROVIDER MODEL THINKING',
          placeholder,
          { signal: request.signal },
        );

        if (
          input === undefined ||
          request.signal.aborted
        ) {
          return { kind: 'cancel' };
        }
        requireCurrent(
          () => callbacks.current(),
          request.signal,
        );

        const words = input.trim().split(/\s+/);
        if (words.length !== 3) {
          throw new Error(
            'Enter PROVIDER MODEL THINKING; use Inherit to reset',
          );
        }

        return {
          kind: 'set',
          value: parseModel({
            provider: words[0],
            id: words[1],
            thinking: words[2],
          }),
        };
      },
    },

    focus: {
      kind: 'value',
      label: 'Journal focus',
      description:
        'Complete 1–4000 character objective focus. Editing only stages it; Inherit removes this scope’s override.',
      decode(value: unknown): string {
        return text(value, 'focus', 4000);
      },
      equals(left, right): boolean {
        return left === right;
      },
      format(value): string {
        return value;
      },
      async edit(request) {
        requireCurrent(
          () => callbacks.current(),
          request.signal,
        );

        const input = await ctx.ui.input(
          'Historian focus: 1–4000 characters',
          request.value,
          { signal: request.signal },
        );

        if (
          input === undefined ||
          request.signal.aborted
        ) {
          return { kind: 'cancel' };
        }
        requireCurrent(
          () => callbacks.current(),
          request.signal,
        );

        return {
          kind: 'set',
          value: text(input, 'focus', 4000),
        };
      },
    },

    upload: {
      ...scopedBooleanField(UPLOAD_LABEL, UPLOAD_COVERAGE),
      get description(): string {
        const settings = latest.uploadSettings;
        if (!settings.readable) {
          return `Nothing is uploaded while the upload settings cannot be read: ${settings.reason}`;
        }
        const binding = `Switching it on in any scope also stores the fingerprint of the token in ${settings.path}.`;
        return settings.host === null
          ? `No destination is configured: /historian chronicle configure URL TOKEN_FILE sets one. ${UPLOAD_COVERAGE}`
          : `Uploads the summaries that this session commits to ${settings.host}. ${UPLOAD_COVERAGE} ${binding}`;
      },
      // The global switch is stored with the destination, not in the file of the capture settings.
      get targets(): { global: string } {
        return { global: latest.uploadSettings.path };
      },
    },
  };

  return new ScopedSettingsController<HistorianValues>({
    fields,
    order: HISTORIAN_SETTINGS_ORDER,

    // What a switch still needs before capture runs or summaries are
    // uploaded; empty when it is off or already at work.
    inactive(key, effective): string {
      if (key === 'upload' && effective.upload) {
        if (!latest.uploadSettings.readable) return UPLOAD_SETTINGS_UNREADABLE;
        return latest.uploadSettings.host === null ? NEEDS_DESTINATION : '';
      }
      if (key !== 'enabled' || !effective.enabled) return '';
      if (effective.model === null) return 'needs a model';
      if (!latest.runtimeRequested) {
        return `not running yet (runtime off by ${latest.runtimeSource} setting)`;
      }
      return '';
    },

    adapter: {
      read() {
        if (!callbacks.current()) {
          throw new Error(
            'Historian settings context is stale',
          );
        }
        latest = callbacks.read();
        return latest;
      },

      async apply(scope, changes, signal): Promise<void> {
        requireCurrent(
          () => callbacks.current(),
          signal,
        );
        const expectedTarget = latest.targets[scope];
        const fresh = callbacks.read();

        if (fresh.targets[scope] !== expectedTarget) {
          throw new Error(
            `Historian ${scope} settings target changed`,
          );
        }
        if (
          scope === 'project' &&
          !fresh.projectTrusted
        ) {
          throw new Error(
            'Historian project settings require trust',
          );
        }

        requireCurrent(
          () => callbacks.current(),
          signal,
        );

        // Shared ScopedSettingsView has already closed its pane.
        await callbacks.apply(
          scope,
          changes,
          signal,
          expectedTarget,
        );
      },

      applied(snapshot, scope): void {
        if (callbacks.current()) {
          callbacks.applied(snapshot, scope);
        }
      },
    },
  });
}

export function newHistorianSettingsView(): ScopedSettingsView {
  return new ScopedSettingsView('fullscreen');
}
