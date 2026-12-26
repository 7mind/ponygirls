import { homedir } from 'node:os';
import { join } from 'node:path';
import { getAgentDir, type ExtensionAPI, type ExtensionContext } from '@earendil-works/pi-coding-agent';
import { BORDER_ORDER, CustomViewToggle, PONY_ENTER, PONY_ORDER, borderBadge, borderBadgeCompact, providePonyEntry, type BorderBadge } from '@ponygirls/pi-ui';
import { parseToggleCommand } from '@ponygirls/pi-settings';
import { HistorianController } from './src/controller.ts';
import { profileIds, sessionIds } from '../model-ids.ts';
import { completeHistorianArguments } from './src/complete.ts';
import { journalListing } from './src/journal-display.ts';
import { HistorianPane, REFRESH_MS, type HistorianTab } from './src/pane.ts';
import { historianOverview, type RecallMeaning } from './src/presentation.ts';
import { createHistorianSettingsController, newHistorianSettingsView } from './src/settings-view.ts';
import { PreferenceStore, parseModel } from './src/preferences.ts';
import type { ProjectChange } from './src/project-config.ts';
import { JournalHybrid, systemSemanticPorts, type SemanticPorts } from './src/journal-hybrid.ts';
import { JournalSearch, SEARCH_DIRECTORY_NAME, SYSTEM_SEARCH_PORTS, type SearchPorts } from './src/journal-search.ts';
import { NO_JOURNAL, hybridRecallTool, recallTool } from './src/recall.ts';
import type { EmbeddingService } from '@ponygirls/pi-search';

const HISTORIAN_GLYPH = '📜';
/** Glyph alone while enabled and idle; a label only when it works or needs the user. */
const HISTORIAN_BADGE: Readonly<Record<'idle' | 'working' | 'attention', BorderBadge>> = {
  idle: { glyph: HISTORIAN_GLYPH, state: 'settled', label: '', compact: '' },
  working: { glyph: HISTORIAN_GLYPH, state: 'running', label: 'writing', compact: '…' },
  attention: { glyph: HISTORIAN_GLYPH, state: 'attention', label: '!', compact: '!' },
};

export default function (pi: ExtensionAPI): void {
  registerHistorianWith(pi, SYSTEM_SEARCH_PORTS, systemSemanticPorts(getAgentDir()));
}

export function registerHistorianWith(pi: ExtensionAPI, searchPorts: SearchPorts, semanticPorts: SemanticPorts): void {
  const preferences = new PreferenceStore(join(getAgentDir(), 'historian.json'));
  let controller: HistorianController | null = null;
  /** The search over the journal of the controller's project. Its index is opened by the first `find` and closed with the controller. */
  let search: JournalSearch | null = null;
  /** The search by words and meaning of a session whose host names an embedding service; a `find` of that mode is all that uses it. */
  let hybrid: JournalHybrid | null = null;
  /** Why the host's settings give no embedding service though a settings file is there; null where they give one or there is none. */
  let settingsFault: string | null = null;
  const agentDir = getAgentDir();
  const shortSession = sessionIds(agentDir).short;
  const source = () => {
    if (controller === null || search === null) throw new Error('Historian is unavailable for this session');
    const journal = controller.journalReader();
    return { journal: journal === null ? NO_JOURNAL : journal, search, hybrid, ids: profileIds(agentDir, controller.directory), shortSession };
  };
  const plainRecall = recallTool(source), rankingRecall = hybridRecallTool(source);
  // Hidden until a session has a journal to offer, as `context_recall` is while a branch has no archives.
  pi.registerTool({ ...plainRecall, exposure: 'hidden' });
  let registered: { readonly tool: typeof plainRecall; readonly offered: boolean } = { tool: plainRecall, offered: false };
  /** Whether the session's settings were read, so that it is known which of the two tools the session has. */
  let toolKnown = false;
  const offerRecall = (selected: HistorianController) => {
    if (!toolKnown) return;
    try {
      const wanted = { tool: hybrid === null ? plainRecall : rankingRecall, offered: selected.recallOffered() };
      if (wanted.tool === registered.tool && wanted.offered === registered.offered) return;
      pi.registerTool({ ...wanted.tool, exposure: wanted.offered ? 'direct' : 'hidden' });
      registered = wanted;
    } catch {
      // This runs where the Historian publishes its state, which the tool must not fail. A journal or a configuration
      // that cannot be read now leaves the tool as it was offered; the Historian reports such a fault itself.
    }
  };
  let pane = new CustomViewToggle('fullscreen');
  let context: ExtensionContext | null = null;
  let settingsView = newHistorianSettingsView();
  let chronicleDialog: AbortController | null = null;
  let generation = 0;
  const cancelChronicleDialog = () => {
    const pending = chronicleDialog; chronicleDialog = null; pending?.abort();
  };
  const currentOwner = (selected: HistorianController, ctx: ExtensionContext): (() => boolean) => {
    const owner = ctx.sessionManager.getSessionId(), cwd = ctx.cwd, revision = generation;
    return () => {
      try { return generation === revision && controller === selected && context !== null &&
        context.cwd === cwd && ctx.cwd === cwd && context.sessionManager.getSessionId() === owner && ctx.sessionManager.getSessionId() === owner; }
      catch { return false; }
    };
  };
  const publish = () => {
    if (context === null || controller === null) return;
    offerRecall(controller);
    const state = controller.badge();
    if (state === null) { context.ui.setWidget('historian', undefined); return; }
    const ctx = context;
    const badge = HISTORIAN_BADGE[state];
    ctx.ui.setWidget('historian', (_tui, theme) => ({
      render: width => [borderBadge(theme, badge, width)],
      renderCompact: width => borderBadgeCompact(theme, badge, width), invalidate() {},
      handleMouse: event => {
        if (event.type !== 'click' || event.button !== 'left' || ctx.mode !== 'tui') return undefined;
        void show(ctx, 'status'); return { handled: true };
      },
    }), { placement: 'borderBottomLeft', order: BORDER_ORDER.historian });
  };
  /** What the status line of the index says of the search by meaning; nothing on a host without settings for it. */
  const meaningClause = (): string =>
    hybrid !== null ? ` ${hybrid.statusClause()}` : settingsFault === null ? '' : ` Search by meaning: no embedding service (${settingsFault}).`;
  /** The complete status text: the Historian's, and the line of the recall tool's search index. */
  const statusText = (selected: HistorianController): string => `${selected.status()}${search === null ? '' : `\n${search.statusLine()}${meaningClause()}`}`;
  /**
   * The pane on one of its tabs. Where there is no pane, the notification is the complete status text, or for the
   * journal its newest episodes, a line each: Pi hands a notification to a client of RPC mode and shows none in print
   * mode. The journal is read as the session has it open: nothing is opened or created for it.
   */
  async function show(ctx: ExtensionContext, tab: HistorianTab): Promise<void> {
    if (controller === null) { ctx.ui.notify('Historian is unavailable for this session', 'error'); return; }
    const selected = controller;
    settingsView.dispose(); settingsView = newHistorianSettingsView(); cancelChronicleDialog();
    if (ctx.mode !== 'tui' || !ctx.hasUI) {
      if (tab === 'status') { ctx.ui.notify(statusText(selected), 'info'); return; }
      const status = selected.statusSnapshot(), journal = selected.journalReader();
      ctx.ui.notify(journalListing(journal === null ? null : journal.episodeHeads(null), selected.journalMarkdown,
        status.kind !== 'ready' || status.projectionError === null, status.kind === 'ready' && status.enabled), 'info');
      return;
    }
    // The mode hybrid as the session's one reading of the host's settings left it; nothing is read for the pane.
    const meaning: RecallMeaning | undefined = !toolKnown ? undefined : hybrid === null ? { kind: 'unavailable', fault: settingsFault }
      : { kind: 'available', host: semanticPorts.host === undefined ? null : semanticPorts.host(), status: hybrid.status() };
    const content = { status: selected.statusSnapshot(), text: statusText(selected), home: homedir(), nowMs: Date.now(), meaning };
    await pane.toggle(ctx.ui, (tui, theme, keys, done) => new HistorianPane({ tab, status: content, journal: () => selected.journalReader(), session: selected.owner, now: Date.now,
      theme, keys, rows: () => tui.terminal.rows, refreshEveryMs: REFRESH_MS, requestRender: () => tui.requestRender(), close: done }));
  }
  async function showSettings(ctx: ExtensionContext): Promise<void> {
    const selected = controller;
    if (selected === null) throw new Error('Historian session initialization failed');
    const current = currentOwner(selected, ctx);
    cancelChronicleDialog(); pane.dispose(); pane = new CustomViewToggle('fullscreen');
    await settingsView.show(ctx, () => createHistorianSettingsController({
      current, read: () => selected.settingsSnapshot(),
      apply: (scope, changes, signal, target) => selected.applyScopedSettings(scope, changes, signal, target),
      applied: () => publish(),
    }, ctx), { title: 'Historian settings' });
  }
  async function chronicleCommand(args: string, ctx: ExtensionContext): Promise<void> {
    const selected = controller;
    if (selected === null) throw new Error('Historian session initialization failed');
    const current = currentOwner(selected, ctx);
    let command = args.trim();
    if (command === '' || command === 'status') { ctx.ui.notify(selected.chronicleStatus(), 'info'); return; }
    if (command === 'settings') {
      if (ctx.mode !== 'tui' || !ctx.hasUI) throw new Error('Chronicle settings dialog requires interactive TUI mode; use chronicle configure/on/off/status/retry');
      settingsView.dispose(); settingsView = newHistorianSettingsView(); pane.dispose(); pane = new CustomViewToggle('fullscreen'); cancelChronicleDialog();
      const operation = new AbortController(); chronicleDialog = operation;
      const signal = ctx.signal === undefined ? operation.signal : AbortSignal.any([operation.signal, ctx.signal]);
      try {
        const before = JSON.stringify(selected.chronicleConfiguration());
        const fresh = () => {
          signal.throwIfAborted();
          if (!current() || JSON.stringify(selected.chronicleConfiguration()) !== before) throw new Error('Chronicle settings changed; reopen the dialog');
        };
        const configuration = selected.chronicleConfiguration();
        const action = await ctx.ui.select('Chronicle upload — private global settings', ['Cancel', 'Configure destination (saves OFF)', configuration.enabled === true ? 'Disable uploads' : 'Enable uploads', 'Retry stopped uploads'], { signal });
        fresh();
        if (action === undefined || action === 'Cancel') return;
        if (action === 'Configure destination (saves OFF)') {
          const endpoint = await ctx.ui.input('Chronicle HTTPS origin or /api/ingest URL', configuration.endpoint, { signal });
          if (endpoint === undefined) return; fresh();
          const tokenFile = await ctx.ui.input('Private Chronicle Ingest-token file (absolute path, not token)', configuration.tokenFile, { signal });
          if (tokenFile === undefined) return; fresh();
          await selected.configureChronicle(endpoint, tokenFile, configuration);
        } else if (action === 'Enable uploads') await selected.enableChronicle(true, configuration);
        else if (action === 'Disable uploads') await selected.enableChronicle(false, configuration);
        else if (action === 'Retry stopped uploads') await selected.retryChronicle(configuration);
      } finally { if (chronicleDialog === operation) chronicleDialog = null; }
      if (current()) { publish(); ctx.ui.notify(selected.chronicleStatus(), 'info'); }
      return;
    }
    if (command.startsWith('configure ')) {
      const words = command.split(/\s+/);
      if (words.length !== 3) throw new Error('Syntax: /historian chronicle configure URL ABSOLUTE_TOKEN_FILE; use chronicle settings for paths containing spaces');
      await selected.configureChronicle(words[1]!, words[2]!, null);
    } else if (command === 'on' || command === 'off') await selected.enableChronicle(command === 'on', null);
    else if (command === 'retry') await selected.retryChronicle(null);
    else throw new Error('Usage: /historian chronicle settings|configure URL ABSOLUTE_TOKEN_FILE|on|off|status|retry');
    if (current()) { publish(); ctx.ui.notify(selected.chronicleStatus(), 'info'); }
  }
  async function retire(): Promise<void> {
    const selected = controller, previous = context, searched = search, ranking = hybrid;
    controller = null; context = null; search = null; hybrid = null; settingsFault = null; toolKnown = false;
    // A request to the embedding service that is out ends here, before the journal it would come back to is closed.
    ranking?.close();
    settingsView.dispose(); pane.dispose(); cancelChronicleDialog();
    try { previous?.ui.setWidget('historian', undefined); }
    finally {
      try { await selected?.dispose(); }
      finally { searched?.close(); }
    }
  }
  pi.registerCommand('historian', {
    description: 'Project journal: status, on/off, settings, Chronicle upload',
    getArgumentCompletions: prefix => completeHistorianArguments(prefix, context === null ? [] : context.modelRegistry.getAvailable()),
    handler: async (args, ctx) => {
      const enteredGeneration = generation;
      try {
        if (controller === null) throw new Error('Historian session initialization failed; inspect extension errors');
        const trimmed = args.trim();
        if (trimmed === 'chronicle' || trimmed.startsWith('chronicle ')) { await chronicleCommand(trimmed.slice('chronicle'.length), ctx); return; }
        if (trimmed === 'settings') { await showSettings(ctx); return; }
        if (trimmed === 'journal') { await show(ctx, 'journal'); return; }
        const toggle = parseToggleCommand(trimmed);
        if (toggle?.kind === 'status') { await show(ctx, 'status'); return; }
        const selected = controller, current = currentOwner(selected, ctx);
        let scope: 'global' | 'session';
        let changes: readonly ProjectChange[];
        if (toggle !== null) {
          scope = toggle.kind === 'session' ? 'session' : 'global';
          changes = [toggle.enabled === null ? { key: 'enabled', op: 'inherit' } : { key: 'enabled', op: 'set', value: toggle.enabled }];
        } else {
          const words = trimmed.split(/\s+/); const global = words[0] === 'default';
          scope = global ? 'global' : 'session';
          if (global) words.shift();
          const setting = words.shift(); const value = words.join(' ');
          if (setting === 'model') {
            const inherit = value === 'inherit';
            if (!inherit && words.length !== 3) throw new Error('Model syntax: [default] model PROVIDER MODEL THINKING, or [default] model inherit');
            changes = [inherit ? { key: 'model', op: 'inherit' } : { key: 'model', op: 'set', value: parseModel({ provider: words[0], id: words[1], thinking: words[2] }) }];
          } else if (setting === 'focus') {
            if (!value || value.length > 4000) throw new Error('Focus must contain 1–4000 characters');
            changes = [!global && value === 'inherit' ? { key: 'focus', op: 'inherit' } : { key: 'focus', op: 'set', value }];
          } else throw new Error('Usage: /historian on|off|inherit|default on|default off|status|journal|[default] model PROVIDER MODEL THINKING|[default] focus TEXT');
        }
        const snapshot = selected.settingsSnapshot();
        if (!current()) throw new Error('Historian settings context is stale');
        await selected.applyScopedSettings(scope, changes, ctx.signal ?? new AbortController().signal, snapshot.targets[scope]);
        if (current()) { publish(); ctx.ui.notify(selected.status(), 'info'); }
      } catch (error) { if (generation === enteredGeneration) ctx.ui.notify(`Historian: ${String(error)}`, 'error'); }
    },
  });
  // The /pony overview, when it is loaded, lists this entry; the commands are the ones registered above.
  providePonyEntry<ExtensionContext>(pi.events, {
    id: 'historian', title: 'Historian', glyph: HISTORIAN_GLYPH, order: PONY_ORDER.historian,
    actions: [{ key: PONY_ENTER, label: 'status', command: 'historian' }, { key: 'j', label: 'journal', command: 'historian journal' },
      { key: 's', label: 'settings', command: 'historian settings' }],
    summary: () => {
      if (controller === null) throw new Error('Historian is unavailable for this session');
      return historianOverview(controller.statusSnapshot(), homedir(), Date.now());
    },
  });
  pi.on('session_start', async (_event, ctx) => {
    const revision = ++generation;
    await retire();
    if (revision !== generation) return;
    settingsView = newHistorianSettingsView();
    context = ctx; pane = new CustomViewToggle('fullscreen');
    const started = new HistorianController(pi, preferences, ctx, publish);
    const searching = new JournalSearch(searchPorts, join(started.directory, SEARCH_DIRECTORY_NAME));
    controller = started; search = searching;
    await started.reconcile();
    // The host's settings for the search engine are read once a session, after the Historian has started: nothing of
    // it waits for them. Faulty ones are no service, with the reason kept for the status.
    let service: EmbeddingService | null = null;
    let fault: string | null = null;
    try { service = await semanticPorts.service(); }
    catch (error) { fault = error instanceof Error ? error.message : String(error); }
    if (controller !== started) return;
    settingsFault = fault;
    hybrid = service === null ? null : new JournalHybrid(searching, service, semanticPorts, searchPorts.now);
    toolKnown = true;
    publish();
  });
  pi.on('turn_end', () => controller?.schedule(0));
  pi.on('agent_settled', () => controller?.schedule(0));
  pi.on('session_tree', () => controller?.schedule(0));
  pi.on('session_shutdown', async () => { generation++; await retire(); });
}
