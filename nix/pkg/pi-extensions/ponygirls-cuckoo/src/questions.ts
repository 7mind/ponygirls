import { rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { readJsonPreferences, sessionSetting, writeJsonPreferences } from '@ponygirls/pi-settings';
import { CONFIG_DIR_NAME, type ExtensionAPI, type ExtensionContext, type SessionEntry } from '@earendil-works/pi-coding-agent';

export const QUESTIONS_FILE = 'cuckoo-questions.json';
/** The on/off switches of a file layer, beside its questions file. */
export const SWITCHES_FILE = 'cuckoo-question-switches.json';
/** The session layer: one whole layer per record; the latest on the current branch holds. */
export const QUESTIONS_TYPE = 'cuckoo.questions';
export const MAX_QUESTIONS = 32;
export const MAX_QUESTION_CHARS = 2000;
const ID_ATTEMPTS = 8;
const ID_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$/;
const CONTROL = /[\u0000-\u001f\u007f-\u009f\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]/;

/** A layer the user writes, broadest first: the order its questions are asked in and overrides are resolved over. */
export type QuestionScope = 'global' | 'project' | 'session';
export const QUESTION_SCOPES: readonly QuestionScope[] = ['global', 'project', 'session'];
/** Where a question is defined. Built-in questions ship with the extension and have fixed text. */
export type QuestionLayer = 'built-in' | QuestionScope;
export const QUESTION_LAYERS: readonly QuestionLayer[] = ['built-in', ...QUESTION_SCOPES];
/** What decided a question's state: an override of a layer, the defining layer of a user question, or a built-in default. */
export type QuestionOrigin = 'default' | QuestionScope;
export interface StandingQuestion { readonly id: string; readonly question: string }
export interface BuiltInQuestion extends StandingQuestion { readonly enabled: boolean }
/** Sparse on/off overrides of one layer, by question id. */
export type QuestionSwitches = Readonly<Record<string, boolean>>;
export interface QuestionLayerContent { readonly questions: readonly StandingQuestion[]; readonly enabled: QuestionSwitches }
export type QuestionLayers = Readonly<Record<QuestionScope, QuestionLayerContent>>;
/** A standing question as put to the model in one inquiry; saved with that checkpoint. */
export interface AskedQuestion extends StandingQuestion { readonly scope: QuestionLayer }
export interface VisibleQuestion extends AskedQuestion { readonly enabled: boolean; readonly origin: QuestionOrigin }
/** `place` names the layer's storage to the operator: a file path, or the session. */
export interface QuestionStore { readonly place: string; read(): QuestionLayerContent; write(value: QuestionLayerContent): void }
export type QuestionContext = Pick<ExtensionContext, 'cwd' | 'isProjectTrusted' | 'sessionManager'>;
export type QuestionChange =
  | { readonly kind: 'add'; readonly id: string; readonly question: string }
  | { readonly kind: 'edit'; readonly id: string; readonly question: string }
  | { readonly kind: 'remove'; readonly id: string }
  /** `enabled: null` removes the layer's override. */
  | { readonly kind: 'switch'; readonly id: string; readonly enabled: boolean | null };
export interface QuestionSnapshot {
  readonly builtIn: readonly BuiltInQuestion[];
  /** Unmerged layers; the project layer is empty while the project is untrusted. */
  readonly layers: QuestionLayers;
  /** Every question this session can see, in asked order, with its resolved state. */
  readonly visible: readonly VisibleQuestion[];
  /** The questions that are on: what an inquiry asks. */
  readonly effective: readonly AskedQuestion[];
  readonly projectTrusted: boolean;
  readonly paths: Readonly<Record<QuestionScope, string>>;
}

export const EMPTY_LAYER: QuestionLayerContent = Object.freeze({ questions: Object.freeze([]), enabled: Object.freeze({}) });

/** The questions that ship with Cuckoo. Evidence for all four is thin, so only `limit` is on. */
export const BUILT_IN_QUESTIONS: readonly BuiltInQuestion[] = Object.freeze([
  Object.freeze({ id: 'limit', enabled: true, question: 'What one thing limits delivery now, and since when? Whose rule or which human action would lift it? If it has been the same for a working day, where did the assistant put options to the user?' }),
  Object.freeze({ id: 'human-waits', enabled: false, question: 'Which actions that only a human can take is work waiting on (a merge, an approval, an answer, a message)? For each: who, since when, and where you asked.' }),
  Object.freeze({ id: 'own-rules', enabled: false, question: 'Which of your own conventions (rules you set yourself, not the owner or the repository) costs the most time now? Would you change it, and have you told the owner?' }),
  Object.freeze({ id: 'review-loop', enabled: false, question: 'For each review in progress: which pass is it, did the last round close more blocking findings than it opened, and what ends the review?' }),
]);

function object(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new Error('Invalid Cuckoo standing question object');
  return value as Record<string, unknown>;
}
function exact(value: Record<string, unknown>, fields: readonly string[]): void {
  if (Object.keys(value).length !== fields.length || fields.some(key => !Object.hasOwn(value, key))) throw new Error(`Cuckoo standing question data must contain only ${fields.join(', ')}`);
}
function storedId(value: unknown): string {
  if (typeof value !== 'string' || !ID_PATTERN.test(value)) throw new Error('Invalid Cuckoo standing question id');
  return value;
}
function storedText(value: unknown): string {
  if (typeof value !== 'string' || value.trim().length === 0 || value.length > MAX_QUESTION_CHARS || CONTROL.test(value)) {
    throw new Error(`Cuckoo standing question must be one nonempty line without control characters, at most ${MAX_QUESTION_CHARS} characters`);
  }
  return value;
}

/** Normalize operator input to the stored one-line form. */
export function questionText(value: string): string {
  return storedText(value.replace(/\s+/g, ' ').replace(new RegExp(CONTROL.source, 'g'), '').replace(/ +/g, ' ').trim());
}

function unique(ids: readonly string[]): void {
  if (new Set(ids).size !== ids.length) throw new Error('Duplicate Cuckoo standing question id');
}

export function validateQuestions(value: unknown): readonly StandingQuestion[] {
  if (!Array.isArray(value) || value.length > MAX_QUESTIONS) throw new Error(`Expected at most ${MAX_QUESTIONS} Cuckoo standing questions`);
  const questions = value.map(item => {
    const data = object(item); exact(data, ['id', 'question']);
    return Object.freeze({ id: storedId(data.id), question: storedText(data.question) });
  });
  unique(questions.map(item => item.id));
  return Object.freeze(questions);
}

/** A layer may keep overrides for questions of every broader layer, and stale ones until its next save. */
function validateSwitches(value: unknown): QuestionSwitches {
  const data = object(value);
  if (Object.keys(data).length > MAX_QUESTIONS * QUESTION_LAYERS.length) throw new Error('Too many Cuckoo standing question switches');
  const switches: Record<string, boolean> = {};
  for (const [id, enabled] of Object.entries(data)) {
    if (typeof enabled !== 'boolean') throw new Error('Cuckoo standing question switches must be booleans');
    switches[storedId(id)] = enabled;
  }
  return Object.freeze(switches);
}

export function validateLayer(value: QuestionLayerContent): QuestionLayerContent {
  return Object.freeze({ questions: validateQuestions(value.questions), enabled: validateSwitches(value.enabled) });
}

function validateCatalog(value: readonly BuiltInQuestion[]): readonly BuiltInQuestion[] {
  if (value.length > MAX_QUESTIONS) throw new Error(`Expected at most ${MAX_QUESTIONS} built-in Cuckoo standing questions`);
  unique(value.map(item => item.id));
  return Object.freeze(value.map(item => Object.freeze({ id: storedId(item.id), question: storedText(item.question), enabled: item.enabled })));
}

/** Decode the question snapshot saved with a pending inquiry or a checkpoint. */
export function validateAskedQuestions(value: unknown): readonly AskedQuestion[] {
  if (!Array.isArray(value) || value.length > MAX_QUESTIONS * QUESTION_LAYERS.length) throw new Error('Invalid saved Cuckoo standing questions');
  const questions = value.map(item => {
    const data = object(item); exact(data, ['id', 'question', 'scope']);
    const scope = QUESTION_LAYERS.find(layer => layer === data.scope);
    if (scope === undefined) throw new Error('Invalid Cuckoo standing question scope');
    return Object.freeze({ id: storedId(data.id), question: storedText(data.question), scope });
  });
  unique(questions.map(item => item.id));
  return Object.freeze(questions);
}

function validateFile(value: unknown): readonly StandingQuestion[] {
  const data = object(value); exact(data, ['version', 'questions']);
  if (data.version !== 1) throw new Error('Invalid Cuckoo standing questions version');
  return validateQuestions(data.questions);
}

function validateSwitchesFile(value: unknown): QuestionSwitches {
  const data = object(value); exact(data, ['version', 'enabled']);
  if (data.version !== 1) throw new Error('Invalid Cuckoo standing question switches version');
  return validateSwitches(data.enabled);
}

/** The switches file of the layer whose questions file is `path`. */
export function questionSwitchesPath(path: string): string {
  return join(dirname(path), SWITCHES_FILE);
}

/**
 * A layer in two files of one directory. The questions file keeps the format that sessions of the extension from
 * before the switches read, so it holds definitions only; the switches are in a file beside it, absent when there are
 * none. Each file is replaced only when its content changes. The two replacements are not one transaction.
 */
export class FileQuestionStore implements QuestionStore {
  readonly path: string;
  readonly switchesPath: string;
  constructor(path: string) { this.path = path; this.switchesPath = questionSwitchesPath(path); }
  get place(): string { return this.path; }
  read(): QuestionLayerContent {
    return Object.freeze({
      questions: readJsonPreferences(this.path, () => EMPTY_LAYER.questions, validateFile, 'Cuckoo standing questions'),
      enabled: readJsonPreferences(this.switchesPath, () => EMPTY_LAYER.enabled, validateSwitchesFile, 'Cuckoo standing question switches'),
    });
  }
  write(value: QuestionLayerContent): void {
    const next = validateLayer(value), stored = this.read();
    if (JSON.stringify(next.questions) !== JSON.stringify(stored.questions)) writeJsonPreferences(this.path, { version: 1, questions: next.questions });
    const ids = Object.keys(next.enabled);
    if (ids.length === Object.keys(stored.enabled).length && ids.every(id => Object.hasOwn(stored.enabled, id) && stored.enabled[id] === next.enabled[id])) return;
    if (ids.length === 0) rmSync(this.switchesPath, { force: true });
    else writeJsonPreferences(this.switchesPath, { version: 1, enabled: next.enabled });
  }
}

/** `getBranch` gives the entries of the current branch, or at least its records of QUESTIONS_TYPE in branch order: the store reads no other entry. */
export interface SessionQuestionRecords { getBranch(): readonly SessionEntry[]; getSessionId(): string }

/** The session layer in the session's own records. A record copied into another session does not configure it. */
export class SessionQuestionStore implements QuestionStore {
  readonly place = 'this session';
  private readonly pi: Pick<ExtensionAPI, 'appendEntry'>;
  private readonly records: SessionQuestionRecords;
  constructor(pi: Pick<ExtensionAPI, 'appendEntry'>, records: SessionQuestionRecords) { this.pi = pi; this.records = records; }
  read(): QuestionLayerContent {
    const saved = sessionSetting(this.records.getBranch(), this.records.getSessionId(), QUESTIONS_TYPE, value => {
      const data = object(value); exact(data, ['version', 'sessionId', 'questions', 'enabled']);
      return Object.freeze({ questions: validateQuestions(data.questions), enabled: validateSwitches(data.enabled) });
    });
    return saved === null ? EMPTY_LAYER : saved;
  }
  write(value: QuestionLayerContent): void {
    this.pi.appendEntry(QUESTIONS_TYPE, { version: 1, sessionId: this.records.getSessionId(), ...validateLayer(value) });
  }
}

function switchOf(layer: QuestionLayerContent, id: string): boolean | null {
  return Object.hasOwn(layer.enabled, id) ? layer.enabled[id] : null;
}

/** The layers `scope` can see: itself and every broader one, broadest first. */
function reach(scope: QuestionScope): readonly QuestionScope[] {
  return QUESTION_SCOPES.slice(0, QUESTION_SCOPES.indexOf(scope) + 1);
}

/**
 * The questions visible through `scope` (built-in ones and those its layer or a broader one defines), in asked order,
 * each with the state that the layers up to `scope` give it. `session` is what the session asks.
 */
export function resolveQuestions(builtIn: readonly BuiltInQuestion[], layers: QuestionLayers, scope: QuestionScope): readonly VisibleQuestion[] {
  const seen = reach(scope);
  const resolve = (item: AskedQuestion, fallback: boolean): VisibleQuestion => {
    // A layer broader than the one that defines a question cannot see it, so its override does not count.
    const first = item.scope === 'built-in' ? 0 : seen.indexOf(item.scope);
    for (let index = seen.length - 1; index >= first; index--) {
      const enabled = switchOf(layers[seen[index]], item.id);
      if (enabled !== null) return { ...item, enabled, origin: seen[index] };
    }
    return { ...item, enabled: fallback, origin: item.scope === 'built-in' ? 'default' : item.scope };
  };
  return [
    ...builtIn.map(item => resolve({ id: item.id, question: item.question, scope: 'built-in' }, item.enabled)),
    ...seen.flatMap(layer => layers[layer].questions.map(item => resolve({ ...item, scope: layer }, true))),
  ];
}

/** One layer after `changes`, in order. `scope` names the layer in faults. Overrides are not checked against other layers here. */
export function applyQuestionChanges(layer: QuestionLayerContent, scope: QuestionScope, changes: readonly QuestionChange[]): QuestionLayerContent {
  let questions = [...layer.questions];
  const enabled: Record<string, boolean> = { ...layer.enabled };
  const defined = (id: string): StandingQuestion => {
    const found = questions.find(item => item.id === id);
    if (found === undefined) throw new Error(`No ${scope} standing question has id ${id}`);
    return found;
  };
  const distinct = (question: string, id: string): void => {
    if (questions.some(item => item.id !== id && item.question === question)) throw new Error(`That ${scope} standing question already exists`);
  };
  for (const change of changes) {
    if (change.kind === 'add') {
      if (questions.length >= MAX_QUESTIONS) throw new Error(`At most ${MAX_QUESTIONS} ${scope} standing questions are allowed`);
      const question = questionText(change.question);
      distinct(question, change.id);
      if (questions.some(item => item.id === change.id)) throw new Error('Duplicate Cuckoo standing question id');
      questions.push({ id: storedId(change.id), question });
    } else if (change.kind === 'edit') {
      defined(change.id);
      const question = questionText(change.question);
      distinct(question, change.id);
      questions = questions.map(item => item.id === change.id ? { id: item.id, question } : item);
    } else if (change.kind === 'remove') {
      defined(change.id);
      questions = questions.filter(item => item.id !== change.id);
      delete enabled[change.id];
    } else {
      // A question is on in its own layer unless that layer switches it off: there, on is the absence of a switch.
      const inherit = change.enabled === null || (change.enabled && questions.some(item => item.id === change.id));
      if (inherit) delete enabled[storedId(change.id)]; else enabled[storedId(change.id)] = change.enabled;
    }
  }
  return validateLayer({ questions, enabled });
}

export function questionsText(snapshot: QuestionSnapshot): string {
  const files = (path: string): string => `${path}; switches: ${questionSwitchesPath(path)}`;
  const stores = `Global: ${files(snapshot.paths.global)}\nProject: ${files(snapshot.paths.project)}${snapshot.projectTrusted ? '' : ' (ignored: untrusted project)'}\nSession: the records of ${snapshot.paths.session}`;
  if (snapshot.visible.length === 0) return `No Cuckoo standing questions.\n${stores}`;
  const rows = snapshot.visible.map(item => `  ${item.id} (${item.scope}, ${item.enabled ? 'on' : 'off'} · ${item.origin}): ${item.question}`);
  return `Cuckoo standing questions: ${snapshot.effective.length} of ${snapshot.visible.length} asked at every checkpoint\n${rows.join('\n')}\n${stores}`;
}

/** Standing questions in four layers: a built-in catalog, a global file, a trusted-project file and the session's records. */
export class StandingQuestions {
  private readonly builtIn: readonly BuiltInQuestion[];
  private readonly global: QuestionStore;
  private readonly projectStore: (path: string) => QuestionStore;
  private readonly sessionStore: (ctx: QuestionContext) => QuestionStore;
  private readonly nextId: () => string;
  constructor(builtIn: readonly BuiltInQuestion[], global: QuestionStore, projectStore: (path: string) => QuestionStore,
    sessionStore: (ctx: QuestionContext) => QuestionStore, nextId: () => string) {
    this.builtIn = validateCatalog(builtIn);
    this.global = global; this.projectStore = projectStore; this.sessionStore = sessionStore; this.nextId = nextId;
  }

  private store(ctx: QuestionContext, scope: QuestionScope): QuestionStore {
    if (scope === 'global') return this.global;
    if (scope === 'session') return this.sessionStore(ctx);
    if (!ctx.isProjectTrusted()) throw new Error('Project standing questions require a trusted project');
    return this.projectStore(join(ctx.cwd, CONFIG_DIR_NAME, QUESTIONS_FILE));
  }

  /** The model answers by id, so one id must name one question; a copied file is the usual cause. */
  private checkIds(layers: QuestionLayers, places: Readonly<Record<QuestionScope, string>>): void {
    const owners = new Map<string, string>(this.builtIn.map(item => [item.id, '']));
    for (const scope of QUESTION_SCOPES) for (const item of layers[scope].questions) {
      const other = owners.get(item.id);
      if (other === '') throw new Error(`Standing question id ${item.id} is used in both the built-in questions and ${places[scope]}; remove it from ${places[scope]}`);
      if (other !== undefined) throw new Error(`Standing question id ${item.id} is used in both ${other} and ${places[scope]}; remove it from one of them`);
      owners.set(item.id, places[scope]);
    }
  }

  private snapshot(ctx: QuestionContext, layers: QuestionLayers, projectTrusted: boolean): QuestionSnapshot {
    const places = { global: this.global.place, project: join(ctx.cwd, CONFIG_DIR_NAME, QUESTIONS_FILE), session: this.sessionStore(ctx).place };
    this.checkIds(layers, places);
    const visible = resolveQuestions(this.builtIn, layers, 'session');
    return { builtIn: this.builtIn, layers, visible, projectTrusted, paths: places,
      effective: visible.filter(item => item.enabled).map(({ id, question, scope }) => ({ id, question, scope })) };
  }

  /** The layers as stored, without the check that ids are unique across them. */
  private stored(ctx: QuestionContext): QuestionLayers {
    return { global: this.global.read(), project: ctx.isProjectTrusted() ? this.store(ctx, 'project').read() : EMPTY_LAYER, session: this.sessionStore(ctx).read() };
  }

  read(ctx: QuestionContext): QuestionSnapshot {
    return this.snapshot(ctx, this.stored(ctx), ctx.isProjectTrusted());
  }

  /** An id of the stored form that neither a visible question nor `reserved` uses. */
  newId(ctx: QuestionContext, reserved: ReadonlySet<string>): string {
    const taken = new Set(this.read(ctx).visible.map(item => item.id));
    for (let attempt = 0; attempt < ID_ATTEMPTS; attempt++) {
      const id = `q-${this.nextId().replace(/[^A-Za-z0-9]/g, '').slice(0, 8)}`;
      if (!taken.has(id) && !reserved.has(id)) return storedId(id);
    }
    throw new Error('Could not allocate a unique standing question id');
  }

  /**
   * Apply `changes` to the layer of `scope` as it is stored now and save it once: one session record, or the files of the layer that changed. A switch must name a question
   * that the layer can see. Overrides left without a question are dropped from the saved layer.
   */
  apply(ctx: QuestionContext, scope: QuestionScope, changes: readonly QuestionChange[]): QuestionSnapshot {
    const store = this.store(ctx, scope);
    const layers = this.changed(ctx, scope, changes);
    // Ids are checked on the result: while one id is in two layers, only the change that removes it there is saved.
    const next = this.snapshot(ctx, layers, ctx.isProjectTrusted());
    store.write(next.layers[scope]);
    return next;
  }

  /** The stored layers with `changes` applied to the layer of `scope`; ids are not checked across layers. */
  private changed(ctx: QuestionContext, scope: QuestionScope, changes: readonly QuestionChange[]): QuestionLayers {
    const stored = this.stored(ctx);
    const changed = applyQuestionChanges(stored[scope], scope, changes);
    const seen = new Set(resolveQuestions(this.builtIn, { ...stored, [scope]: changed }, scope).map(item => item.id));
    for (const change of changes) {
      if (change.kind === 'switch' && change.enabled !== null && !seen.has(change.id)) throw new Error(`No standing question that the ${scope} scope can switch has id ${change.id}`);
    }
    // An untrusted project's questions exist and cannot be read: the session's switches of ids it cannot see are kept then.
    const unreadable = scope === 'session' && !ctx.isProjectTrusted();
    const kept = Object.fromEntries(Object.entries(changed.enabled).filter(([id]) => unreadable || seen.has(id)));
    return { ...stored, [scope]: { questions: changed.questions, enabled: kept } };
  }

  add(ctx: QuestionContext, scope: QuestionScope, text: string): AskedQuestion {
    const question = questionText(text);
    const id = this.newId(ctx, new Set());
    this.apply(ctx, scope, [{ kind: 'add', id, question }]);
    return { id, question, scope };
  }

  /**
   * Remove by id; a null scope searches every readable layer. A removal is saved also while an id is in two layers,
   * because it is what repairs that; the next read checks what is left.
   */
  remove(ctx: QuestionContext, scope: QuestionScope | null, id: string): AskedQuestion {
    for (const candidate of QUESTION_SCOPES) {
      if (scope !== null && scope !== candidate) continue;
      if (scope === null && candidate === 'project' && !ctx.isProjectTrusted()) continue;
      const store = this.store(ctx, candidate);
      const found = store.read().questions.find(item => item.id === id);
      if (found === undefined) continue;
      store.write(this.changed(ctx, candidate, [{ kind: 'remove', id }])[candidate]);
      return { ...found, scope: candidate };
    }
    if (this.builtIn.some(item => item.id === id)) throw new Error(`Standing question ${id} is built in; it can be switched off, not removed`);
    throw new Error(`No ${scope === null ? '' : `${scope} `}standing question has id ${id}`);
  }

  /** Switch a question on or off in `scope`, or with null return it to what the broader layers say. */
  switch(ctx: QuestionContext, scope: QuestionScope, id: string, enabled: boolean | null): VisibleQuestion {
    this.store(ctx, scope);
    const before = this.read(ctx);
    if (!resolveQuestions(this.builtIn, before.layers, scope).some(item => item.id === id)) throw new Error(`No standing question that the ${scope} scope can switch has id ${id}`);
    const found = this.apply(ctx, scope, [{ kind: 'switch', id, enabled }]).visible.find(item => item.id === id);
    if (found === undefined) throw new Error(`Standing question ${id} is not visible in this session`);
    return found;
  }
}
