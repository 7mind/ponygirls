import { dirname } from 'node:path';
import {
  MAX_QUESTIONS, QUESTION_SCOPES, applyQuestionChanges, questionText, resolveQuestions,
  type QuestionChange, type QuestionLayer, type QuestionLayers, type QuestionOrigin, type QuestionScope, type QuestionSnapshot, type StandingQuestion, type VisibleQuestion,
} from './questions.ts';

/** The tabs of the pane, in the order of the settings pane: narrowest first. */
export const QUESTION_TABS: readonly QuestionScope[] = ['session', 'project', 'global'];

/** What the pane needs of the questions of one session; bound to that session's context by the caller. */
export interface QuestionsHost {
  read(): QuestionSnapshot;
  /** An unused id for a question that is staged but not saved; `reserved` are the ids of other staged questions. */
  newId(reserved: ReadonlySet<string>): string;
  /** Save one layer: the changes applied onto the layer as it is stored, in one save. */
  apply(scope: QuestionScope, changes: readonly QuestionChange[]): void;
  /** Called after a save and the reread that follows it. */
  applied(scope: QuestionScope): void;
  /** A stored path as shown to the user. */
  showPath(path: string): string;
  /** One line for a new question; undefined when the user cancels. Must close its dialog when `signal` aborts. */
  inputQuestion(scope: QuestionScope, signal: AbortSignal): Promise<string | undefined>;
  /** The text of a question, edited; undefined when the user cancels. */
  editQuestion(scope: QuestionScope, current: string): Promise<string | undefined>;
}

export type QuestionRowChange = 'none' | 'new' | 'edited' | 'removed';

/** One question as the selected tab shows it. */
export interface QuestionRow {
  readonly id: string;
  readonly question: string;
  readonly from: QuestionLayer;
  /** On or off as the layers up to the selected tab say, drafts of that tab included. */
  readonly checked: boolean;
  /** `on`, `off`, `new`, `removed` or `inherit`: what the selected tab's layer says about the question. */
  readonly localText: string;
  /** The layer has a switch of its own for this question, which inherit would remove. */
  readonly overridden: boolean;
  readonly staged: boolean;
  readonly throughText: string;
  readonly effectiveText: string;
  readonly origin: QuestionOrigin;
  /** The selected tab's layer defines the question: its text can be edited and it can be removed there. */
  readonly owned: boolean;
  readonly change: QuestionRowChange;
  /** The nearest broader layer that also switches a question this tab switches, with what it says. */
  readonly broader: { readonly scope: QuestionScope; readonly enabled: boolean } | null;
}

export interface QuestionsScopeState {
  readonly scope: QuestionScope;
  readonly changes: number;
  readonly editable: boolean;
  /** The layer, with what is staged, can take one more question. */
  readonly room: boolean;
  /** Where the scope is saved, as shown to the user; empty for the session. */
  readonly target: string;
}

export interface QuestionsState {
  readonly scope: QuestionScope;
  readonly selectedIndex: number;
  readonly rows: readonly QuestionRow[];
  readonly scopes: readonly QuestionsScopeState[];
  readonly projectTrusted: boolean;
  /** Questions asked at every checkpoint as saved now; drafts do not count. */
  readonly asked: number;
  readonly notice: string;
}

/** An editor that runs while the pane is closed; the pane reopens on the same controller afterwards. */
export interface QuestionsAction {
  readonly kind: 'add' | 'edit';
  run(signal: AbortSignal): Promise<void>;
}

/**
 * What one tab has staged. `switches` holds null where the layer's own switch is to be removed. `removed` names saved
 * and new questions alike; what else is staged for a removed question stays, for when the row is restored.
 */
interface ScopeDraft {
  readonly added: readonly StandingQuestion[];
  readonly edited: ReadonlyMap<string, string>;
  readonly removed: ReadonlySet<string>;
  readonly switches: ReadonlyMap<string, boolean | null>;
}

const EMPTY_DRAFT: ScopeDraft = Object.freeze({ added: Object.freeze([]), edited: new Map<string, string>(), removed: new Set<string>(), switches: new Map<string, boolean | null>() });
const ON = 'on';
const OFF = 'off';
const stateText = (enabled: boolean): string => enabled ? ON : OFF;

function errorText(error: unknown): string {
  return (error instanceof Error ? error.message : String(error)).replace(/[\u0000-\u001f\u007f-\u009f\u2028\u2029]/g, ' ').slice(0, 2000);
}

/**
 * The draft as the changes of one save: removals first, so that a removed question frees its place and its text.
 * Nothing else is saved of a removed question, and nothing at all of one that is new and removed.
 */
function draftChanges(draft: ScopeDraft): readonly QuestionChange[] {
  const kept = (id: string): boolean => !draft.removed.has(id);
  const added = new Set(draft.added.map(item => item.id));
  return [
    ...[...draft.removed].filter(id => !added.has(id)).map((id): QuestionChange => ({ kind: 'remove', id })),
    ...[...draft.edited].filter(([id]) => kept(id)).map(([id, question]): QuestionChange => ({ kind: 'edit', id, question })),
    ...draft.added.filter(item => kept(item.id)).map((item): QuestionChange => ({ kind: 'add', id: item.id, question: item.question })),
    ...[...draft.switches].filter(([id]) => kept(id)).map(([id, enabled]): QuestionChange => ({ kind: 'switch', id, enabled })),
  ];
}

function changedIds(draft: ScopeDraft): ReadonlySet<string> {
  return new Set([...draft.removed, ...draft.edited.keys(), ...draft.added.map(item => item.id), ...draft.switches.keys()]);
}

/**
 * Staged edits of the standing questions, one draft per scope. A draft changes nothing until its scope is saved;
 * the drafts of the other scopes survive that save.
 */
export class QuestionsController {
  private readonly host: QuestionsHost;
  private snapshot: QuestionSnapshot;
  private readonly drafts: Record<QuestionScope, ScopeDraft> = { global: EMPTY_DRAFT, project: EMPTY_DRAFT, session: EMPTY_DRAFT };
  private live = true;
  private selectedScope: QuestionScope = 'session';
  private selectedIndex = 0;
  private message = '';

  constructor(host: QuestionsHost) {
    this.host = host;
    this.snapshot = host.read();
  }

  get active(): boolean { return this.live; }

  dispose(): void { this.live = false; }

  setNotice(message: string): void { if (this.live) this.message = errorText(message); }

  private editable(scope: QuestionScope): boolean {
    return this.live && (scope !== 'project' || this.snapshot.projectTrusted);
  }

  /** The layers with the draft of `scope` applied; throws what a save of that draft would throw. */
  private preview(scope: QuestionScope, draft: ScopeDraft): QuestionLayers {
    if (!this.editable(scope)) return this.snapshot.layers;
    return { ...this.snapshot.layers, [scope]: applyQuestionChanges(this.snapshot.layers[scope], scope, draftChanges(draft)) };
  }

  /** Keep `next` as the draft of `scope` if it could be saved; otherwise say why and keep the draft as it was. */
  private stage(scope: QuestionScope, next: ScopeDraft): boolean {
    try {
      this.preview(scope, next);
      this.drafts[scope] = next;
      this.message = '';
      return true;
    } catch (error) {
      this.message = `Draft unchanged: ${errorText(error)}`;
      return false;
    }
  }

  /** After a reread: drop what a draft says about questions that are no longer there, and a draft that can no longer be saved. */
  private prune(): void {
    for (const scope of QUESTION_SCOPES) {
      const draft = this.drafts[scope];
      const own = new Set(this.snapshot.layers[scope].questions.map(item => item.id));
      const seen = new Set([...resolveQuestions(this.snapshot.builtIn, this.snapshot.layers, scope).map(item => item.id), ...draft.added.map(item => item.id)]);
      const added = draft.added.filter(item => !own.has(item.id));
      const next: ScopeDraft = {
        added,
        edited: new Map([...draft.edited].filter(([id]) => own.has(id))),
        removed: new Set([...draft.removed].filter(id => own.has(id) || added.some(item => item.id === id))),
        switches: new Map([...draft.switches].filter(([id]) => seen.has(id))),
      };
      try { this.preview(scope, next); this.drafts[scope] = next; }
      catch (error) { this.drafts[scope] = EMPTY_DRAFT; this.message = `The ${scope} draft was discarded: ${errorText(error)}`; }
    }
  }

  private rows(): readonly QuestionRow[] {
    const scope = this.selectedScope, draft = this.drafts[scope], stored = this.snapshot.layers[scope];
    const layers = this.preview(scope, draft);
    const through = resolveQuestions(this.snapshot.builtIn, layers, scope);
    const effective = new Map(resolveQuestions(this.snapshot.builtIn, layers, 'session').map(item => [item.id, item]));
    const broaderScopes = QUESTION_SCOPES.slice(0, QUESTION_SCOPES.indexOf(scope)).reverse();
    const added = new Set(draft.added.map(item => item.id));
    const row = (item: VisibleQuestion): QuestionRow => {
      const actual = effective.get(item.id);
      if (actual === undefined) throw new Error(`Standing question ${item.id} is visible in ${scope} but not in the session`);
      const owned = item.scope === scope;
      const overridden = Object.hasOwn(layers[scope].enabled, item.id);
      const from = broaderScopes.find(candidate => Object.hasOwn(layers[candidate].enabled, item.id));
      const change: QuestionRowChange = added.has(item.id) ? 'new' : draft.edited.has(item.id) ? 'edited' : 'none';
      return {
        id: item.id, question: item.question, from: item.scope, checked: item.enabled, overridden, owned, change,
        localText: change === 'new' && item.enabled ? 'new' : overridden || owned ? stateText(item.enabled) : 'inherit',
        staged: change !== 'none' || draft.switches.has(item.id),
        throughText: stateText(item.enabled), effectiveText: stateText(actual.enabled), origin: actual.origin,
        broader: overridden && from !== undefined ? { scope: from, enabled: layers[from].enabled[item.id] } : null,
      };
    };
    // A question staged for removal keeps its place until the save, so that it can be restored.
    const removed = (item: StandingQuestion): QuestionRow => ({
      id: item.id, question: item.question, from: scope, checked: false, overridden: false, owned: true, change: 'removed',
      localText: 'removed', staged: true, throughText: OFF, effectiveText: OFF, origin: scope, broader: null,
    });
    const kept = new Map(through.filter(item => item.scope === scope).map(item => [item.id, item]));
    const own: QuestionRow[] = [];
    for (const item of stored.questions) {
      const current = kept.get(item.id);
      if (draft.removed.has(item.id) && this.editable(scope)) own.push(removed(item));
      else if (current !== undefined) own.push(row(current));
    }
    for (const item of draft.added) {
      const current = kept.get(item.id);
      if (draft.removed.has(item.id)) own.push(removed(item)); else if (current !== undefined) own.push(row(current));
    }
    return [...through.filter(item => item.scope !== scope).map(row), ...own];
  }

  state(): QuestionsState {
    const rows = this.rows();
    this.selectedIndex = Math.max(0, Math.min(rows.length - 1, this.selectedIndex));
    return {
      scope: this.selectedScope, selectedIndex: this.selectedIndex, rows,
      scopes: QUESTION_TABS.map(scope => ({ scope, changes: changedIds(this.drafts[scope]).size, editable: this.editable(scope), room: this.room(scope), target: scope === 'session' ? '' : this.host.showPath(dirname(this.snapshot.paths[scope])) })),
      projectTrusted: this.snapshot.projectTrusted, asked: this.snapshot.effective.length, notice: this.message,
    };
  }

  private room(scope: QuestionScope): boolean {
    const draft = this.drafts[scope];
    const kept = [...this.snapshot.layers[scope].questions, ...draft.added].filter(item => !draft.removed.has(item.id));
    return kept.length < MAX_QUESTIONS;
  }

  private selectedRow(): QuestionRow | null {
    const rows = this.rows();
    const row = rows[Math.min(this.selectedIndex, rows.length - 1)];
    return row === undefined ? null : row;
  }

  private selectId(id: string): void {
    const index = this.rows().findIndex(row => row.id === id);
    if (index >= 0) this.selectedIndex = index;
  }

  select(index: number): void {
    if (!this.live || !Number.isFinite(index)) return;
    this.selectedIndex = Math.max(0, Math.min(this.rows().length - 1, Math.trunc(index)));
  }

  selectScope(scope: QuestionScope): void {
    if (!this.live || !QUESTION_TABS.includes(scope) || scope === this.selectedScope) return;
    // The same question stays selected where the new tab shows it.
    const selected = this.selectedRow();
    this.selectedScope = scope;
    if (selected !== null) this.selectId(selected.id);
  }

  cycleScope(delta: number): void {
    if (!this.live || !Number.isFinite(delta)) return;
    const count = QUESTION_TABS.length;
    const index = (((QUESTION_TABS.indexOf(this.selectedScope) + Math.trunc(delta)) % count) + count) % count;
    this.selectScope(QUESTION_TABS[index]);
  }

  /** Stage a switch of `scope` for the question of `row`; one that equals what is stored is no change. */
  private stageSwitch(scope: QuestionScope, row: QuestionRow, value: boolean | null): void {
    // A question is on in its own layer unless that layer switches it off: there, on is the absence of a switch.
    const id = row.id, enabled = row.owned && value === true ? null : value;
    const stored = this.snapshot.layers[scope].enabled;
    const current = Object.hasOwn(stored, id) ? stored[id] : null;
    const draft = this.drafts[scope];
    const switches = new Map(draft.switches);
    if (current === enabled) switches.delete(id); else switches.set(id, enabled);
    this.stage(scope, { ...draft, switches });
  }

  toggleSelected(): void {
    const scope = this.selectedScope, row = this.selectedRow();
    if (row === null || !this.editable(scope) || row.change === 'removed') return;
    this.stageSwitch(scope, row, !row.checked);
  }

  inheritSelected(): void {
    const scope = this.selectedScope, row = this.selectedRow();
    if (row === null || !this.editable(scope) || row.change === 'removed' || !row.overridden) return;
    this.stageSwitch(scope, row, null);
  }

  /** Stage the removal of the selected question, saved or new, or take a staged removal back. The row keeps its place. */
  removeSelected(): void {
    const scope = this.selectedScope, row = this.selectedRow();
    if (row === null || !this.editable(scope) || !row.owned) return;
    const draft = this.drafts[scope];
    const removed = new Set(draft.removed);
    if (row.change === 'removed') removed.delete(row.id); else removed.add(row.id);
    this.stage(scope, { ...draft, removed });
  }

  /** Ask for the text of a new question of the selected scope and stage it, switched on. */
  beginAdd(): QuestionsAction | null {
    const scope = this.selectedScope;
    if (!this.editable(scope) || !this.room(scope)) return null;
    return { kind: 'add', run: async signal => {
      const entered = await this.host.inputQuestion(scope, signal);
      if (!this.live || signal.aborted || entered === undefined || entered.trim() === '') return;
      try {
        const question = questionText(entered);
        const draft = this.drafts[scope];
        const reserved = new Set(QUESTION_SCOPES.flatMap(other => this.drafts[other].added.map(item => item.id)));
        const id = this.host.newId(reserved);
        if (this.stage(scope, { ...draft, added: [...draft.added, { id, question }] })) { this.selectedScope = scope; this.selectId(id); }
      } catch (error) { this.message = `Draft unchanged: ${errorText(error)}`; }
    } };
  }

  /** Edit the text of the selected question in the layer that defines it. Unchanged or empty text stages nothing. */
  beginEdit(): QuestionsAction | null {
    const scope = this.selectedScope, row = this.selectedRow();
    if (row === null || !this.editable(scope) || !row.owned || row.change === 'removed') return null;
    const id = row.id, before = row.question;
    return { kind: 'edit', run: async signal => {
      const entered = await this.host.editQuestion(scope, before);
      if (!this.live || signal.aborted || entered === undefined || entered.trim() === '') return;
      try {
        const question = questionText(entered);
        const draft = this.drafts[scope];
        if (draft.removed.has(id)) return;
        if (draft.added.some(item => item.id === id)) {
          this.stage(scope, { ...draft, added: draft.added.map(item => item.id === id ? { id, question } : item) });
          return;
        }
        const stored = this.snapshot.layers[scope].questions.find(item => item.id === id);
        // The row is gone: its question was removed while the editor was open.
        if (stored === undefined) return;
        const edited = new Map(draft.edited);
        if (stored.question === question) edited.delete(id); else edited.set(id, question);
        this.stage(scope, { ...draft, edited });
      } catch (error) { this.message = `Draft unchanged: ${errorText(error)}`; }
    } };
  }

  /** Save the draft of the selected scope. The drafts of the other scopes stay. */
  save(): void {
    const scope = this.selectedScope, draft = this.drafts[scope];
    if (!this.editable(scope) || changedIds(draft).size === 0) return;
    const selected = this.selectedRow(), changes = draftChanges(draft);
    // Only questions that were added and removed again: there is nothing to write.
    if (changes.length === 0) { this.drafts[scope] = EMPTY_DRAFT; this.message = ''; return; }
    try { this.host.apply(scope, changes); }
    catch (error) { this.message = `Not saved: ${errorText(error)}`; return; }
    this.drafts[scope] = EMPTY_DRAFT;
    this.message = '';
    try {
      this.snapshot = this.host.read();
      this.prune();
      if (selected !== null) this.selectId(selected.id);
      this.host.applied(scope);
    } catch (error) { this.message = `Saved, but the questions could not be read again: ${errorText(error)}`; }
  }
}
