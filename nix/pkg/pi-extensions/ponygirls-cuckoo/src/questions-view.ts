import { Key, matchesKey, truncateToWidth, visibleWidth, wrapTextWithAnsi, type TuiMouseEvent } from '@earendil-works/pi-tui';
import type { ScopedSettingsKeybindings } from '@ponygirls/pi-settings';
import {
  CustomViewToggle, HINT, KEY, MARKER_WIDTH, PanelLayout, ctrlKey, fit, frameRule, frameTitle, hintAt, keyHints, listRow,
  type CustomViewUI, type KeyHint, type PanelParts, type Span, type UiFg, type UiTheme,
} from '@ponygirls/pi-ui';
import { QUESTION_TABS, type QuestionRow, type QuestionsAction, type QuestionsController, type QuestionsState } from './questions-controller.ts';
import type { QuestionScope } from './questions.ts';

export const QUESTIONS_TITLE = 'Cuckoo standing questions';
/** The title where the full one would not leave room for the three tabs. */
const QUESTIONS_SHORT_TITLE = 'Cuckoo questions';

function plainText(value: string): string {
  return value.replace(/[\u0000-\u001f\u007f-\u009f\u2028\u2029]/g, ' ');
}
function errorText(error: unknown): string {
  try { return plainText(String(error)).slice(0, 2000); } catch { return 'Unprintable error'; }
}
function plural(count: number, noun: string): string {
  return `${count} ${noun}${count === 1 ? '' : 's'}`;
}

export interface QuestionsPanelOptions {
  readonly controller: QuestionsController;
  readonly theme: UiTheme;
  readonly keys: ScopedSettingsKeybindings;
  readonly requestRender: () => void;
  readonly cancel: () => void;
  /** Must close the pane before running the action. */
  readonly runAction: (action: QuestionsAction) => void;
}

/** What a footer hint does when clicked; the same as its key. */
type HintAction = 'select' | 'scope' | 'toggle' | 'inherit' | 'edit' | 'remove' | 'add' | 'save' | 'cancel';
type PointerAction =
  | { readonly kind: 'scope'; readonly scope: QuestionScope }
  | { readonly kind: 'row'; readonly index: number }
  | { readonly kind: 'hint'; readonly action: HintAction };
interface QuestionsFrame {
  readonly width: number;
  readonly headerRows: number;
  readonly footerRows: number;
  /** Footer rows above the hint lines (the notice, when there is one). */
  readonly noticeRows: number;
  readonly rowCount: number;
  readonly tabs: readonly Span[];
  readonly hints: readonly (readonly Span[])[];
  readonly hintActions: readonly HintAction[];
}
interface AppliedKeys { readonly toggle: boolean; readonly inherit: boolean; readonly edit: boolean; readonly remove: boolean; readonly restore: boolean; readonly add: boolean; readonly save: boolean; readonly discard: boolean }

const BOX_WIDTH = 3;
const COLUMN_GAP = 2;
const HERE_MIN = 8;
/** Below this the From column goes; the layer of the selected question stays in the detail. */
const QUESTION_MIN = 36;
/** Below this the Here column goes too. The question, its checkbox and Effective are never dropped. */
const QUESTION_FLOOR = 24;
const STAGED_MARK = ' •';

function widest(texts: readonly string[], least: number): number {
  return texts.reduce((max, text) => Math.max(max, visibleWidth(text)), least);
}

/** Which keys change something for the selected row of the selected tab. */
function appliedKeys(state: QuestionsState): AppliedKeys {
  const scope = state.scopes.find(item => item.scope === state.scope);
  const editable = scope !== undefined && scope.editable;
  const row = state.rows[state.selectedIndex];
  const present = editable && row !== undefined && row.change !== 'removed';
  return {
    toggle: present, inherit: present && row.overridden, edit: present && row.owned,
    remove: present && row.owned, restore: editable && row !== undefined && row.change === 'removed' && scope.room, add: editable && scope.room,
    save: editable && scope.changes > 0, discard: state.scopes.some(item => item.changes > 0),
  };
}

function describe(row: QuestionRow): string {
  if (row.from === 'built-in') return `${row.id} · built-in. Its text is fixed; it can be switched on or off in every scope.`;
  if (!row.owned) return `${row.id} · ${row.from} question. Its text is edited in the ${row.from} tab.`;
  return `${row.id} · ${row.from} question${row.change === 'none' ? '' : `, ${row.change} (not saved)`}.`;
}

/** The standing questions as the scoped-settings pane shows settings: one tab per scope, staged changes, saved per scope. */
export class QuestionsPanel extends PanelLayout {
  readonly capturesViewportInput = true;
  private readonly options: QuestionsPanelOptions;
  private live = true;
  private revealSelection = true;
  private lastWidth = -1;
  private lastHeight = -1;
  private hitGeometry: QuestionsFrame | null = null;

  constructor(options: QuestionsPanelOptions) {
    super(width => this.buildParts(width));
    this.options = options;
  }

  private usable(): boolean { return this.live && this.options.controller.active; }

  private changed(reveal: boolean): void {
    if (!this.usable()) return;
    this.revealSelection = reveal;
    this.invalidate();
    this.options.requestRender();
  }

  private buildParts(width: number): PanelParts {
    const w = Math.max(1, Math.floor(width));
    const { controller, theme } = this.options;
    const state = controller.state();
    const applies = appliedKeys(state);
    const selectedRow = state.rows[state.selectedIndex];
    const selectedScope = state.scopes.find(item => item.scope === state.scope);

    const labels = QUESTION_TABS.map(scope => `${scope}${state.scopes.some(item => item.scope === scope && item.changes > 0) ? '*' : ''}`);
    const tabs = { active: QUESTION_TABS.indexOf(state.scope), labels };
    // The count is shown only where the title and every tab stay whole beside it.
    const count = `${state.asked} asked at every checkpoint`;
    const leftWidth = (name: string): number => '── '.length + visibleWidth(name) + 2 + labels.reduce((sum, label) => sum + visibleWidth(label) + 2, 0) + labels.length - 1;
    const fits = (name: string, right: number): boolean => leftWidth(name) + 1 <= w - '──'.length - right - 2;
    const name = fits(QUESTIONS_TITLE, 0) ? QUESTIONS_TITLE : QUESTIONS_SHORT_TITLE;
    const title = frameTitle(theme, w, { title: name, tabs, ...(fits(name, visibleWidth(count) + 2) ? { right: theme.fg('muted', count) } : {}) }, 'none');

    const localCell = (row: QuestionRow): string => row.localText + (row.staged ? STAGED_MARK : '');
    const effectiveCell = (row: QuestionRow): string => `${row.effectiveText} · ${row.origin}`;
    const fromWidth = widest(state.rows.map(row => row.from), 'FROM'.length);
    const hereWidth = widest(state.rows.map(localCell), HERE_MIN);
    const effectiveWidth = widest(state.rows.map(effectiveCell), 'EFFECTIVE'.length);
    const lead = MARKER_WIDTH + BOX_WIDTH + 1;
    const room = w - lead - COLUMN_GAP - effectiveWidth;
    const showFrom = room - (COLUMN_GAP + hereWidth) - (COLUMN_GAP + fromWidth) >= QUESTION_MIN;
    const showHere = showFrom || room - (COLUMN_GAP + hereWidth) >= QUESTION_FLOOR;
    const questionWidth = Math.max(1, room - (showHere ? COLUMN_GAP + hereWidth : 0) - (showFrom ? COLUMN_GAP + fromWidth : 0));
    const gap = ' '.repeat(COLUMN_GAP);

    const header = [
      title.line,
      truncateToWidth(theme.fg('dim', `${' '.repeat(lead)}${fit('QUESTION', questionWidth)}${gap}` +
        `${showFrom ? `${fit('FROM', fromWidth)}${gap}` : ''}${showHere ? `${fit('HERE', hereWidth)}${gap}` : ''}EFFECTIVE`), w, ''),
    ];

    const body = state.rows.map((row, index) => {
      const selected = index === state.selectedIndex;
      // `dim` is unreadable on the selection band, so a receding selected row uses muted.
      const receded: UiFg = selected ? 'muted' : 'dim';
      const gone = row.change === 'removed';
      const local = gone ? theme.fg(receded, row.localText) : row.localText === 'inherit' ? theme.fg('muted', row.localText) : theme.fg('text', row.localText);
      const content =
        theme.fg(gone ? receded : 'text', `${row.checked ? '[x]' : '[ ]'} ${fit(plainText(row.question), questionWidth)}`) + gap +
        (showFrom ? theme.fg(gone ? receded : 'muted', fit(row.from, fromWidth)) + gap : '') +
        (showHere ? fit(local + (row.staged ? theme.fg('warning', STAGED_MARK) : ''), hereWidth) + gap : '') +
        theme.fg(gone ? receded : row.throughText !== row.effectiveText ? 'warning' : 'muted', effectiveCell(row));
      return listRow(theme, w, content, selected);
    });

    const details: string[] = [];
    if (selectedRow === undefined) {
      details.push(theme.fg('muted', applies.add ? `No standing questions. a adds one to the ${state.scope} scope.` : 'No standing questions.'));
    } else {
      details.push(theme.fg('text', plainText(selectedRow.question)), theme.fg('muted', describe(selectedRow)));
    }
    if (selectedScope !== undefined && !selectedScope.editable) {
      details.push(theme.fg('warning', 'Project questions are ignored because the project is not trusted.'));
    } else if (selectedScope !== undefined) {
      const place = selectedScope.scope === 'session' ? 'Applies to this session only.' : `Saved to ${plainText(selectedScope.target)}`;
      const notes: string[] = [];
      if (selectedRow !== undefined && selectedRow.throughText !== selectedRow.effectiveText) {
        notes.push(`A ${selectedRow.origin} setting overrides this scope (${selectedRow.throughText} here).`);
      }
      if (selectedRow !== undefined && selectedRow.broader !== null) {
        const said = selectedRow.broader.enabled ? 'on' : 'off';
        notes.push(`A ${selectedRow.broader.scope} setting switches it ${said} (${said} in ${selectedRow.broader.scope}).`);
      }
      details.push(notes.length === 0 ? theme.fg('dim', place) : `${theme.fg('dim', place.endsWith('.') ? place : `${place}.`)} ${theme.fg('warning', notes.join(' '))}`);
    }
    const hidden = [...(showFrom ? [] : ['From']), ...(showHere ? [] : ['Here'])];
    if (hidden.length > 0) details.push(theme.fg('dim', `hidden at this width: ${hidden.join(', ')}`));

    body.push(frameRule(theme, w));
    for (const detail of details) body.push(...wrapTextWithAnsi(detail, w));

    // The footer shows the notice on one line; only a notice it has to truncate is repeated here, wrapped and complete.
    const notice = plainText(state.notice);
    if (visibleWidth(notice) > w) body.push('', ...wrapTextWithAnsi(theme.fg('muted', notice), w));

    const hintList: { hint: KeyHint; action: HintAction }[] = [
      { hint: HINT.select, action: 'select' },
      { hint: { key: KEY.tab, action: 'scope' }, action: 'scope' },
    ];
    if (applies.toggle) hintList.push({ hint: { key: KEY.space, action: 'toggle' }, action: 'toggle' });
    if (applies.inherit) hintList.push({ hint: { key: 'r', action: 'inherit' }, action: 'inherit' });
    if (applies.edit) hintList.push({ hint: { key: 'e', action: 'edit' }, action: 'edit' });
    if (applies.remove) hintList.push({ hint: { key: 'd', action: 'remove' }, action: 'remove' });
    if (applies.restore) hintList.push({ hint: { key: 'd', action: 'restore' }, action: 'remove' });
    if (applies.add) hintList.push({ hint: { key: 'a', action: 'add' }, action: 'add' });
    if (applies.save) hintList.push({ hint: { key: ctrlKey('s'), action: 'save' }, action: 'save' });
    hintList.push({ hint: applies.discard ? { key: KEY.esc, action: 'discard and close' } : HINT.close, action: 'cancel' });
    const hints = keyHints(theme, w, hintList.map(item => item.hint));

    const unsaved = state.scopes.filter(scope => scope.changes > 0);
    const noticeLine = notice !== '' ? truncateToWidth(theme.fg('muted', notice), w, '…')
      : unsaved.length > 0 ? truncateToWidth(theme.fg('warning', unsaved.map((scope, index) =>
        index === 0 ? `${plural(scope.changes, 'unsaved change')} in ${scope.scope}` : `${scope.changes} in ${scope.scope}`).join(', ')), w, '…')
        : null;
    const footer = [...(noticeLine === null ? [] : [noticeLine]), ...hints.lines];

    // PanelLayout measures natural content before allocating its children. Measurement must not move the selection,
    // scroll the body or replace live pointer geometry.
    if (!this.isMeasuring) {
      if (this.hasAllocatedHeight) {
        const height = this.bodyScroll.viewportHeight;
        if (this.lastWidth !== w || this.lastHeight !== height) this.revealSelection = true;
        this.lastWidth = w; this.lastHeight = height;
        if (this.revealSelection && height > 0) {
          const top = this.bodyScroll.scrollTop;
          if (state.selectedIndex < top) this.bodyScroll.scrollTo(state.selectedIndex);
          else if (state.selectedIndex >= top + height) this.bodyScroll.scrollTo(state.selectedIndex - height + 1);
          this.revealSelection = false;
        }
      }
      this.hitGeometry = { width: w, headerRows: header.length, footerRows: footer.length, noticeRows: noticeLine === null ? 0 : 1,
        rowCount: state.rows.length, tabs: title.tabSpans, hints: hints.spans, hintActions: hintList.map(item => item.action) };
    }
    return { header, body, footer };
  }

  /** Run what a key or its hint stands for, if it applies to the selection now. */
  private act(action: Exclude<HintAction, 'select' | 'scope' | 'cancel'>): void {
    const { controller } = this.options;
    const applies = appliedKeys(controller.state());
    if (action === 'toggle' && applies.toggle) controller.toggleSelected();
    else if (action === 'inherit' && applies.inherit) controller.inheritSelected();
    else if (action === 'remove' && (applies.remove || applies.restore)) controller.removeSelected();
    else if (action === 'save' && applies.save) controller.save();
    else if ((action === 'add' && applies.add) || (action === 'edit' && applies.edit)) {
      const started = action === 'add' ? controller.beginAdd() : controller.beginEdit();
      if (started !== null) { this.options.runAction(started); return; }
    } else return;
    this.changed(true);
  }

  handleInput(data: string): void {
    if (!this.usable()) return;
    const { controller, keys } = this.options;
    if (keys.matches(data, 'tui.select.cancel') || data === 'q') { this.options.cancel(); return; }
    const state = controller.state();
    if (keys.matches(data, 'tui.select.up')) controller.select(state.selectedIndex - 1);
    else if (keys.matches(data, 'tui.select.down')) controller.select(state.selectedIndex + 1);
    else if (matchesKey(data, Key.home)) controller.select(0);
    else if (matchesKey(data, Key.end)) controller.select(state.rows.length - 1);
    else if (matchesKey(data, Key.pageUp) || matchesKey(data, Key.pageDown)) {
      this.bodyScroll.scrollBy((matchesKey(data, Key.pageUp) ? -1 : 1) * Math.max(1, this.bodyScroll.viewportHeight - 1));
      this.changed(false); return;
    } else if (matchesKey(data, Key.tab) || matchesKey(data, Key.right)) controller.cycleScope(1);
    else if (matchesKey(data, Key.left)) controller.cycleScope(-1);
    else if (data === ' ' || keys.matches(data, 'tui.select.confirm')) { this.act('toggle'); return; }
    else if (data === 'r') { this.act('inherit'); return; }
    else if (data === 'a') { this.act('add'); return; }
    else if (data === 'e') { this.act('edit'); return; }
    else if (data === 'd') { this.act('remove'); return; }
    else if (matchesKey(data, Key.ctrl('s'))) { this.act('save'); return; }
    else return;
    this.changed(true);
  }

  private runHint(action: HintAction): void {
    if (!this.usable()) return;
    const { controller } = this.options;
    if (action === 'cancel') { this.options.cancel(); return; }
    if (action === 'select') controller.select(controller.state().selectedIndex + 1);
    else if (action === 'scope') controller.cycleScope(1);
    else { this.act(action); return; }
    this.changed(true);
  }

  private pointerAction(event: TuiMouseEvent): PointerAction | null {
    const frame = this.hitGeometry;
    if (frame === null || frame.width !== event.width || event.x < 0 || event.x >= event.width || event.y < 0 || event.y >= event.height) return null;
    if (event.y === 0) {
      const tab = frame.tabs.find(span => event.x >= span.start && event.x < span.end);
      const scope = tab === undefined ? undefined : QUESTION_TABS[tab.index];
      return scope === undefined ? null : { kind: 'scope', scope };
    }
    const bodyTop = frame.headerRows, footerTop = event.height - frame.footerRows;
    if (footerTop < bodyTop) return null;
    if (event.y >= footerTop) {
      const hintRow = event.y - footerTop - frame.noticeRows;
      if (hintRow < 0 || hintRow >= frame.hints.length) return null;
      const index = hintAt(frame.hints[hintRow], event.x);
      const action = index === undefined ? undefined : frame.hintActions[index];
      return action === undefined ? null : { kind: 'hint', action };
    }
    if (event.y < bodyTop) return null;
    const index = event.y - bodyTop + this.bodyScroll.scrollTop;
    return index >= 0 && index < frame.rowCount ? { kind: 'row', index } : null;
  }

  override handleMouse(event: TuiMouseEvent): ReturnType<PanelLayout['handleMouse']> {
    if (!this.usable()) return undefined;
    const handled = (render: boolean): NonNullable<ReturnType<PanelLayout['handleMouse']>> => ({
      handled: true, focus: true, render,
      target: { component: this, originX: event.screenX - event.x, originY: event.screenY - event.y, width: event.width, height: event.height },
    });
    if (event.type === 'wheel' && event.wheelDelta) {
      this.bodyScroll.scrollBy(event.wheelDelta);
      this.changed(false);
      return handled(true);
    }
    if ((event.type !== 'press' && event.type !== 'click') || event.button !== 'left') return undefined;
    const action = this.pointerAction(event);
    if (action === null) return undefined;
    // The terminal needs the real press target to synthesize the click on release; a press neither acts nor redraws.
    if (event.type === 'press') return handled(false);
    if (action.kind === 'scope') { this.options.controller.selectScope(action.scope); this.changed(true); }
    else if (action.kind === 'hint') this.runHint(action.action);
    else { this.options.controller.select(action.index); this.act('toggle'); }
    return handled(true);
  }

  dispose(): void {
    this.live = false;
    this.hitGeometry = null;
  }
}

export interface QuestionsViewContext {
  readonly ui: CustomViewUI<UiTheme, ScopedSettingsKeybindings> & { notify(message: string, level: 'info' | 'error'): void };
}

interface QuestionsInteraction {
  readonly abort: AbortController;
  readonly pane: CustomViewToggle;
  controller: QuestionsController | null;
  closed: boolean;
}

/** Wait for an editor, but no longer than the interaction lives: an editor that ignores the signal must not hold the view. */
function waitForAction(action: QuestionsAction, signal: AbortSignal): Promise<string | null> {
  return new Promise(resolve => {
    if (signal.aborted) { resolve(null); return; }
    const aborted = (): void => resolve(null);
    signal.addEventListener('abort', aborted, { once: true });
    void Promise.resolve().then(() => action.run(signal)).then(
      () => { signal.removeEventListener('abort', aborted); resolve(null); },
      error => { signal.removeEventListener('abort', aborted); resolve(errorText(error)); });
  });
}

/** One session's questions pane. Opening it again closes it; closing discards what was not saved. */
export class CuckooQuestionsView {
  private interaction: QuestionsInteraction | null = null;
  private disposed = false;

  private close(interaction: QuestionsInteraction): void {
    if (interaction.closed) return;
    interaction.closed = true;
    try { if (interaction.controller !== null) interaction.controller.dispose(); }
    finally { try { interaction.abort.abort(); } finally { interaction.pane.dispose(); } }
  }

  async show(context: QuestionsViewContext, createController: () => QuestionsController): Promise<void> {
    if (this.disposed) return;
    if (this.interaction !== null) { this.close(this.interaction); return; }
    const interaction: QuestionsInteraction = { abort: new AbortController(), pane: new CustomViewToggle('fullscreen'), controller: null, closed: false };
    this.interaction = interaction;
    try {
      const controller = createController();
      interaction.controller = controller;
      while (!interaction.closed && controller.active) {
        const selected: { action: QuestionsAction | null } = { action: null };
        await interaction.pane.open(context.ui, (tui, theme, keys, done) => new QuestionsPanel({
          controller, theme, keys, requestRender: () => tui.requestRender(), cancel: () => this.close(interaction),
          runAction: action => {
            if (interaction.closed || !controller.active || selected.action !== null) return;
            selected.action = action;
            // The pane closes for the editor; the controller and its drafts stay for the pane that follows.
            done();
          },
        }));
        const action = selected.action;
        if (interaction.closed || !controller.active || action === null) break;
        const failure = await waitForAction(action, interaction.abort.signal);
        if (failure !== null) controller.setNotice(`Editor failed: ${failure}`);
      }
    } catch (error) {
      if (!interaction.closed) context.ui.notify(`${QUESTIONS_TITLE}: ${errorText(error)}`, 'error');
    } finally {
      this.close(interaction);
      if (this.interaction === interaction) this.interaction = null;
    }
  }

  dispose(): void {
    this.disposed = true;
    if (this.interaction !== null) this.close(this.interaction);
  }
}
