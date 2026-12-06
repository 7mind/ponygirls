// The settings pane of the session index: the switch with its three scopes, and the account's setting
// `Activity indexed`, which is a file of its own. Nothing of this file runs in a session whose pane is not opened.
import type { ExtensionContext } from '@earendil-works/pi-coding-agent';
import { SCOPED_SETTINGS_SCOPES, ScopedSettingsController, resolveScopedSetting, scopedBooleanField, type ScopedSettingsScope, type ScopedSettingsSnapshot, type ScopedSettingsState, type SharedScopedToggleConfiguration } from '@ponygirls/pi-settings';
import { changeLeft, countedIn, measured, settingNote, unmeasured, valueLines, VALUE_WORDS, type Measured, type PaneState } from './panes.ts';
import { DEFAULT_SETTING, isSetting, type Setting } from './setting.ts';
import { INDEXED_FILE, SWITCH_DEFAULT, type IndexedPlace } from './settings.ts';

export const SETTINGS_TITLE = 'Session index settings';
export const SWITCH_LABEL = 'Session index';
export const INDEXED_LABEL = 'Activity indexed';
export const ACCOUNT_ONLY = 'One index for the whole account: set it on the global tab.';
const MANAGED = `Set by the host's configuration: ${INDEXED_FILE} is a symbolic link and is not written here.`;
const SWITCH_DESCRIPTION = 'Offers the tool session_recall to this session: a search of the Pi sessions of this project or of every project of this account. ' +
  'While it is on in a running session, one Pi process of the account keeps the index of all session files, also those of sessions that have it off. ' +
  'Nothing leaves the host. ';
const FOLLOWED = 'A saved change applies to this session at once; other sessions follow at the end of their next turn.';

/** What a faulty file of the setting does to a session: one whose switch is on cannot read its settings and leaves
 *  both as they are; one whose switch goes off does not read the file. */
export const WHILE_FAULTY = `While the file of ${INDEXED_LABEL} is faulty, a session whose switch is on keeps its tool and its worker as they are ` +
  'until the file is repaired or a value is saved; switching off is carried out at once.';

/** What the account's file of the setting has wrong, in the reader's words, and what follows from it; empty where
 *  it is read. */
export function settingFault(place: IndexedPlace): string {
  return place.read.kind !== 'faulty' ? '' : `${INDEXED_FILE} is faulty (${place.read.reason}). ${WHILE_FAULTY}`;
}

/** The description of the switch's row. */
export function switchDescription(place: IndexedPlace): string {
  return `${SWITCH_DESCRIPTION}${place.read.kind === 'faulty' ? WHILE_FAULTY : FOLLOWED}`;
}

/** The values of the pane: the switch, and what the account has the index hold. */
export interface PaneValues { enabled: boolean; indexed: Setting }

/** What the pane takes from outside: the two settings' files and the session's own half. */
export interface SettingsPorts {
  readonly configuration: SharedScopedToggleConfiguration;
  /** The path of the account's file of `Activity indexed`, for the pane to name. */
  readonly indexedPath: string;
  indexedPlace(): IndexedPlace;
  writeIndexed(setting: Setting | null): void;
  /** Brings this session's tool and worker to what the settings say now. */
  reconcile(ctx: ExtensionContext): void;
  /** What the pane shows of the index, gathered again after a save. */
  gather(ctx: ExtensionContext, signal: AbortSignal): Promise<PaneState>;
}

/** What stands beside the name of the value list: why no value has a figure, or of how many files the figures
 *  are where files still wait; empty where the figures are of every file. */
function besideValues(measure: Measured): string {
  const why = unmeasured(measure);
  const counted = countedIn(measure);
  return why !== '' ? why : counted === '' ? '' : `text ${counted}`;
}

/** The title of the value list: the row's name, and what stands beside it. */
export function valueListTitle(state: PaneState): string {
  const beside = besideValues(measured(state.index));
  return beside === '' ? INDEXED_LABEL : `${INDEXED_LABEL} · ${beside}`;
}

/** The description of the row: what the file's fault is, what is left of a change, what the values differ in
 *  and what each indexes on this host. `ofSetting`: whether the reading's counts of activity are of the value
 *  that the row shows. */
export function indexedDescription(state: PaneState, ofSetting: boolean): string {
  const fault = settingFault(state.place);
  const faulty = fault === '' ? '' : `${fault} `;
  const doing = ofSetting && state.index.kind === 'read' ? changeLeft(state.index.reading) : '';
  const measure = measured(state.index);
  const why = unmeasured(measure);
  const counted = countedIn(measure);
  const figures = why !== '' ? `On this host the text of each value is ${why}.`
    : `On this host${counted === '' ? '' : ` (${counted})`}: ${valueLines(measure).map(({ line }) => line).join('; ')}.`;
  return `${faulty}${doing}The conversation of every session is always indexed. This sets whose activity is indexed too: thinking, tool calls and tool results. ` +
    `${figures} A change is carried out by the worker of the session that keeps the index.`;
}

/** Where the row cannot be set, and why: everywhere but on the global tab, and there too where the path is a link. */
function indexedClosed(place: IndexedPlace): Readonly<Record<ScopedSettingsScope, string>> {
  return { session: ACCOUNT_ONLY, project: ACCOUNT_ONLY, global: place.link ? MANAGED : '' };
}

/**
 * The controller of the pane. The switch is read and applied as the shared settings do; `Activity indexed` is the
 * row's global layer, or its managed layer where the path is a link, and the row is closed on the other tabs.
 * `first` is what was gathered for this opening of the pane; after a save the session is reconciled, whether the
 * save went through or not, and the index is read again.
 */
export function sessionIndexSettingsController(ports: SettingsPorts, ctx: ExtensionContext, first: PaneState): ScopedSettingsController<PaneValues> {
  return settingsPane(ports, ctx, first).controller;
}

/** The controller, and the account's file of the setting as the controller last read it. */
function settingsPane(ports: SettingsPorts, ctx: ExtensionContext, first: PaneState): { readonly controller: ScopedSettingsController<PaneValues>; place(): IndexedPlace } {
  let state = first;
  // The account's file as the pane's last reading of its settings found it; the controller reads them before it shows a row.
  let place = first.place;
  const shownState = (): PaneState => ({ ...state, place });
  // The index was read for the setting of `state`. Where the row shows another value (the file was changed from
  // outside since, or a choice is staged on the selected tab), the counts of activity to add and to remove are
  // not of the value the row shows.
  const ofSetting = (): boolean => place.read.kind !== 'faulty' && resolveScopedSetting(controller.preview(), 'indexed', 'effective').value === state.setting;
  const controller = new ScopedSettingsController<PaneValues>({
    fields: {
      enabled: { ...scopedBooleanField(SWITCH_LABEL, ''), get description(): string { return switchDescription(place); } },
      indexed: {
        kind: 'value', label: INDEXED_LABEL,
        get description(): string { return indexedDescription(shownState(), ofSetting()); },
        get closed(): Readonly<Record<ScopedSettingsScope, string>> { return indexedClosed(place); },
        // The setting is a file of its own, not a member of the switch's file.
        targets: { global: ports.indexedPath },
        decode: (value) => { if (!isSetting(value)) throw new Error('Not a value of the setting'); return value; },
        equals: (left, right) => left === right,
        format: (value) => VALUE_WORDS[value],
        async edit(request) {
          const lines = valueLines(measured(state.index));
          const chosen = await ctx.ui.select(valueListTitle(state), lines.map(({ line }) => line), { signal: request.signal });
          const choice = lines.find(({ line }) => line === chosen);
          return choice === undefined || request.signal.aborted ? { kind: 'cancel' } : { kind: 'set', value: choice.setting };
        },
      },
    },
    order: ['enabled', 'indexed'],
    inactive: (key) => key === 'indexed' ? settingNote(shownState(), ofSetting()) : '',
    adapter: {
      read(): ScopedSettingsSnapshot<PaneValues> {
        const own = ports.configuration.read(ctx);
        place = ports.indexedPlace();
        // A file that names a value is the global value; a faulty file and no file say nothing. A link is the host's, whatever it leads to.
        const said = place.read.kind === 'set' ? { indexed: place.read.value } : {};
        return { defaults: { enabled: SWITCH_DEFAULT, indexed: DEFAULT_SETTING }, managed: place.link ? said : {}, global: place.link ? own.global : { ...own.global, ...said },
          project: own.project, session: own.session, projectTrusted: own.projectTrusted, targets: own.targets };
      },
      async apply(scope, changes, signal): Promise<void> {
        signal.throwIfAborted();
        try {
          for (const change of changes) {
            if (change.key !== 'indexed') continue;
            if (scope !== 'global') throw new Error(ACCOUNT_ONLY);
            ports.writeIndexed(change.op === 'inherit' ? null : change.value);
          }
          for (const change of changes) {
            if (change.key === 'enabled') ports.configuration.apply(ctx, scope, change.op === 'inherit' ? null : change.value, signal);
          }
        } finally {
          // The one path by which a session follows its settings, taken after every save: also after one that
          // failed halfway, since a file may have changed by then.
          ports.reconcile(ctx);
        }
        // What the pane shows of the index is read again.
        try {
          state = await ports.gather(ctx, signal);
        } catch {
          // The settings cannot be read now: what was shown stays, and the controller's own reading of them, which
          // follows a save, says what is wrong.
        }
      },
      applied(): void {},
    },
  });
  return { controller, place: () => place };
}

/** The rows of the pane as plain text, for a run without a terminal interface: each row on every tab, and the value list. */
export function settingsText(ports: SettingsPorts, ctx: ExtensionContext, state: PaneState): string {
  const { controller, place } = settingsPane(ports, ctx, state);
  try {
    const lines = [SETTINGS_TITLE];
    const tabs = SCOPED_SETTINGS_SCOPES.map((scope) => { controller.selectScope(scope); return { scope, state: controller.state() }; });
    const reasonOf = (tab: ScopedSettingsState, scope: ScopedSettingsScope): string => {
      const found = tab.scopes.find((candidate) => candidate.scope === scope);
      if (found === undefined) throw new Error(`The settings have no scope ${scope}`);
      return found.reason;
    };
    tabs[0].state.rows.forEach((row, at) => {
      const here = tabs.map(({ scope, state: tab }) => {
        const local = tab.rows[at];
        const reason = local.closed !== undefined ? local.closed : reasonOf(tab, scope);
        return `${scope} ${reason === '' ? local.localText : `closed (${reason})`}`;
      });
      lines.push(`${row.label}: ${row.effectiveText} (${row.origin}); ${here.join('; ')}${row.inactive === '' ? '' : `; ${row.inactive}`}`);
    });
    const fault = settingFault(place());
    if (fault !== '') lines.push(fault);
    const measure = measured(state.index);
    const beside = besideValues(measure);
    lines.push(`Values of ${INDEXED_LABEL}${beside === '' ? '' : ` (${beside})`}:`, ...valueLines(measure).map(({ line }) => `- ${line}`));
    return lines.join('\n');
  } finally {
    controller.dispose();
  }
}
