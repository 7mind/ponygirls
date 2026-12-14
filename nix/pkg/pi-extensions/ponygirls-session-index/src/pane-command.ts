// The command /session-index: the status pane, `settings` for the settings pane, the same rows as text outside
// the terminal interface, and the entry of the /pony overview. Nothing of this runs before the command or the
// overview asks.
import { join } from 'node:path';
import type { ExtensionAPI, ExtensionContext } from '@earendil-works/pi-coding-agent';
import type { ScopedSettingsOrigin, SharedScopedToggleConfiguration } from '@ponygirls/pi-settings';
import { CustomViewToggle, FactsView, PONY_ENTER, PONY_ORDER, ScopedSettingsView, completeArgument, providePonyEntry, type ArgumentChoice, type InlinePane } from '@ponygirls/pi-ui';
import { WALL_CLOCK, inProcess, type BoundClock, type ProcessOutcome } from './asking.ts';
import type { IndexRead, ReadingAsked } from './pane-reading.ts';
import { SETTINGS_TITLE, sessionIndexSettingsController, settingsText, type SettingsPorts } from './pane-settings.ts';
import { overview, statusFacts, statusText, type IndexSeen, type PaneState, type SessionHalf } from './panes.ts';
import { DEFAULT_SETTING } from './setting.ts';
import { INDEXED_FILE, indexedPlace, writeIndexedSetting } from './settings.ts';

export const COMMAND = 'session-index';
const SETTINGS_ARGUMENT = 'settings';
const STATUS_ARGUMENT = 'status';
const ARGUMENTS: readonly ArgumentChoice[] = [
  { token: STATUS_ARGUMENT, label: STATUS_ARGUMENT, description: 'What the index holds, what waits, who keeps it', continues: false },
  { token: SETTINGS_ARGUMENT, label: SETTINGS_ARGUMENT, description: 'The switch, and whose activity is indexed', continues: false },
];
const OVERVIEW_GLYPH = '🗂️';
/** The place in the overview: with what shapes the session, after the code index. */
const OVERVIEW_ORDER = PONY_ORDER.codegraph + 5;
/** The module that reads the index for a pane, in a thread of a process of its own. */
export const PANE_THREAD = new URL('./pane-thread.ts', import.meta.url);
/** After this many milliseconds a pane's reading of the index is ended, and the pane says that it was not read in time. */
export const PANE_READ_BOUND_MILLISECONDS = 2_000;

/** One reading of the index for a pane, as a pane asks for it. */
export interface PaneReading {
  readonly asked: ReadingAsked;
  /** The module that reads, in a thread of the reading's process: `PANE_THREAD`. */
  readonly thread: URL;
  /** After this many milliseconds the reading's process is ended, whatever it is doing. */
  readonly bound: number;
  /** The clock that brings the bound: `WALL_CLOCK` in a session; a test's is one that the test moves itself. */
  readonly clock: BoundClock;
  /** Ends the reading when its pane is closed. */
  readonly signal: AbortSignal;
}

/** Reads the index as the panes do: in a process of its own, ended at the bound. */
export function readInProcess(reading: PaneReading): Promise<ProcessOutcome<IndexRead>> {
  return inProcess<ReadingAsked, IndexRead>(reading.asked, reading.thread, reading.bound, reading.clock, reading.signal);
}

/** What the panes take from the session's half of the extension. */
export interface PaneParts {
  readonly configuration: SharedScopedToggleConfiguration;
  readonly agentDirectory: string;
  /** The index's directory. The panes make nothing in it and do not make it. */
  readonly root: string;
  /** The user's home, under which a pane shows a path as `~/…`. */
  readonly home: string;
  half(): SessionHalf;
  /** The switch as the session last found it. */
  found(): { readonly on: boolean; readonly source: ScopedSettingsOrigin };
  /** Brings this session's tool and worker to what the settings say now. */
  reconcile(ctx: ExtensionContext): void;
  readIndex(reading: PaneReading): Promise<ProcessOutcome<IndexRead>>;
  /** Puts text on the process output, for a run in which nobody is notified. In a print or JSON run pi keeps the
   *  standard output for the model's answer and sends what is written here to the standard error. */
  write(text: string): void;
}

/** A pane that shows nothing: what a factory returns that has closed its pane already. */
const NO_PANE: InlinePane = { capturesViewportInput: false, render: () => [], invalidate() {} };

export function registerSessionIndexPanes(pi: ExtensionAPI, parts: PaneParts): void {
  let pane = new CustomViewToggle();
  let settingsView = new ScopedSettingsView('fullscreen');
  /** The settings pane that is being opened or is open: its reading of the index, and whether its view is shown yet. */
  let opening: { readonly abort: AbortController; shown: boolean } | null = null;

  /** What a pane shows. The session's own process reads the settings, which are small files; the index is read in
   *  a process of its own, and not at all while the switch is off for the session. `meaning`: whether the state
   *  of the search by meaning is read with it, which the status pane alone shows. */
  async function gather(ctx: ExtensionContext, signal: AbortSignal, meaning: boolean): Promise<PaneState> {
    const snapshot = parts.configuration.read(ctx);
    const place = indexedPlace(parts.agentDirectory);
    const half = parts.half();
    const setting = place.read.kind === 'set' ? place.read.value : place.read.kind === 'absent' ? DEFAULT_SETTING : half.setting;
    const base = { enabled: snapshot.values.enabled, source: snapshot.sources.enabled, place, setting, half, root: parts.root, home: parts.home };
    if (!base.enabled) return { ...base, index: { kind: 'off' } };
    const outcome = await parts.readIndex({ asked: { root: parts.root, setting, agentDirectory: parts.agentDirectory, meaning }, thread: PANE_THREAD, bound: PANE_READ_BOUND_MILLISECONDS, clock: WALL_CLOCK, signal });
    const index: IndexSeen = outcome.kind === 'timed-out' ? { kind: 'late', bound: outcome.bound }
      : outcome.kind === 'failed' ? { kind: 'failed', reason: outcome.reason }
      : outcome.answer.kind === 'none' ? { kind: 'none' } : { kind: 'read', reading: outcome.answer.reading };
    return { ...base, index };
  }

  const ports: SettingsPorts = {
    configuration: parts.configuration,
    indexedPath: join(parts.agentDirectory, INDEXED_FILE),
    indexedPlace: () => indexedPlace(parts.agentDirectory),
    writeIndexed: (setting) => { writeIndexedSetting(parts.agentDirectory, setting); },
    reconcile: (ctx) => { parts.reconcile(ctx); },
    gather: (ctx, signal) => gather(ctx, signal, false),
  };

  /** Opens the status pane, or closes the one that is open. While one is open, and only then, the end of its session closes it. */
  async function toggleStatus(ctx: ExtensionContext, failed: (error: unknown) => void): Promise<void> {
    const shown = pane;
    const reading = new AbortController();
    const close = (): void => { shown.dispose(); if (pane === shown) pane = new CustomViewToggle(); };
    const release = [pi.on('session_shutdown', close), pi.on('session_start', close)];
    try {
      await shown.toggle(ctx.ui, async (tui, theme, keys, done) => {
        // Gathered here, so that the command given again closes the pane whatever a reading does. A reading
        // that fails before there is a pane is the command's failure: the pane is closed and the failure said.
        let state: PaneState;
        try {
          state = await gather(ctx, reading.signal, true);
        } catch (error) {
          done();
          failed(error);
          return NO_PANE;
        }
        const facts = statusFacts(state);
        const text = statusText(state);
        return new FactsView({ title: 'Session index', state: facts.state, facts: () => facts.groups, details: () => text, theme, keys,
          rows: () => tui.terminal.rows, requestRender: () => tui.requestRender(), close: done });
      });
    } finally {
      reading.abort();
      for (const unsubscribe of release) unsubscribe();
    }
  }

  /** Opens the settings pane, or closes the one that is open or being opened. */
  async function toggleSettings(ctx: ExtensionContext): Promise<void> {
    const view = settingsView;
    if (opening !== null) {
      // Given again: an open pane is closed by its view, and one whose index is still being read is not shown.
      if (opening.shown) await view.show(ctx, () => { throw new Error('The settings pane is open'); }, { title: SETTINGS_TITLE });
      else opening.abort.abort();
      return;
    }
    const mine = { abort: new AbortController(), shown: false };
    opening = mine;
    const close = (): void => { mine.abort.abort(); view.dispose(); if (settingsView === view) settingsView = new ScopedSettingsView('fullscreen'); };
    const release = [pi.on('session_shutdown', close), pi.on('session_start', close), pi.on('session_tree', close)];
    try {
      const first = await gather(ctx, mine.abort.signal, false);
      if (mine.abort.signal.aborted) return;
      mine.shown = true;
      await view.show(ctx, () => sessionIndexSettingsController(ports, ctx, first), { title: SETTINGS_TITLE });
    } finally {
      if (opening === mine) opening = null;
      mine.abort.abort();
      for (const unsubscribe of release) unsubscribe();
    }
  }

  pi.registerCommand(COMMAND, {
    description: 'Local index of this host\'s Pi sessions: status, settings',
    getArgumentCompletions: (prefix) => completeArgument(prefix, (previous) => previous.length === 0 ? ARGUMENTS : []),
    handler: async (args, ctx) => {
      // As /pony says its overview: a notification where pi delivers one (the terminal, an RPC client), the process
      // output where it drops them (a print or JSON run).
      const say = (text: string, level: 'info' | 'warning' | 'error'): void => { if (ctx.hasUI) ctx.ui.notify(text, level); else parts.write(`${text}\n`); };
      const failed = (error: unknown): void => { say(`Session index: ${error instanceof Error ? error.message : String(error)}`, 'error'); };
      const argument = args.trim().toLowerCase();
      if (argument !== '' && argument !== STATUS_ARGUMENT && argument !== SETTINGS_ARGUMENT) { say(`Usage: /${COMMAND} [${STATUS_ARGUMENT}|${SETTINGS_ARGUMENT}]`, 'warning'); return; }
      try {
        const terminal = ctx.mode === 'tui' && ctx.hasUI;
        if (argument === SETTINGS_ARGUMENT) {
          if (terminal) await toggleSettings(ctx);
          // Outside the terminal interface the rows are text; nothing is set there.
          else say(settingsText(ports, ctx, await gather(ctx, new AbortController().signal, false)), 'info');
        } else if (terminal) await toggleStatus(ctx, failed);
        else say(statusText(await gather(ctx, new AbortController().signal, true)), 'info');
      } catch (error) {
        failed(error);
      }
    },
  });
  // The /pony overview, when it is loaded, lists this entry; the commands are the ones registered above.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: COMMAND, title: 'Session index', glyph: OVERVIEW_GLYPH, order: OVERVIEW_ORDER,
    actions: [{ key: PONY_ENTER, label: 'status', command: COMMAND }, { key: 's', label: 'settings', command: `${COMMAND} ${SETTINGS_ARGUMENT}` }],
    summary: () => { const { on, source } = parts.found(); return overview(on, source, parts.half()); },
  });
}
