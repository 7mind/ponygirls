/**
 * How the controls of a document map to the values of its artifact, without any DOM: which control is bound to a
 * key and as what, what a control shows for a stored value, and which keys an unsaved form would write.
 *
 * A key is the `name` of a control. The first control of a key decides its kind; a later control of that key takes
 * part only when its kind is the same and the kind admits several controls (radios, checkboxes with a value,
 * buttons). Every other control stays as the document wrote it, unbound.
 */
/** A text input or a textarea: a string. */
export const TEXT = 'text';
/** A select of one option: the option's value. */
export const OPTION = 'option';
/** A select of several options: the values of the chosen ones, in the order of the options. */
export const OPTIONS = 'options';
/** Radios of one name: the value of the chosen one; `null` shows none chosen and is never written. */
export const RADIO = 'radio';
/** A checkbox without a `value`, and a task-list item: `true` or `false`. */
export const FLAG = 'flag';
/** Checkboxes of one name that have a `value`: the values of the checked ones, in the order of the document. */
export const SET = 'set';
/** Buttons of one name: a click writes the button's value at once, with whatever is unsaved. */
export const ACTION = 'action';

const SEVERAL = new Set([RADIO, SET, ACTION]);

/** The input types a Markdown document may declare; every other input is removed from it. */
export const FORM_INPUT_TYPES = ['text', 'checkbox', 'radio'];

const MAX_KEY_SCALARS = 128;
/**
 * The key of a control named `name`: the name without surrounding whitespace, or null when that is no key the
 * server takes (1 to 128 Unicode scalars, no control character, no unpaired surrogate). A control without a key is
 * never bound: one refused key would refuse every save that holds it.
 */
export function controlKey(name) {
  if (typeof name !== 'string') return null;
  const key = name.trim();
  return key !== '' && pairedSurrogates(key) && [...key].length <= MAX_KEY_SCALARS && !/[\u0000-\u001f\u007f-\u009f]/.test(key) ? key : null;
}
/** Whether `text` has a UTF-8 encoding: no surrogate without its other half. */
function pairedSurrogates(text) {
  try { encodeURIComponent(text); return true; } catch { return false; }
}

/** The kind of one control, or null for a control that is never bound. `valued`: it has a `value` attribute. */
export function controlKind({ tag, type, valued, multiple }) {
  if (tag === 'textarea') return TEXT;
  if (tag === 'select') return multiple ? OPTIONS : OPTION;
  if (tag === 'button') return ACTION;
  if (tag !== 'input') return null;
  if (type === 'text') return TEXT;
  if (type === 'radio') return RADIO;
  if (type === 'checkbox') return valued ? SET : FLAG;
  return null;
}

/** The kinds whose controls are told apart by their `value`: two of one value would be one choice shown twice. */
const CHOICES = new Set([RADIO, SET]);

/**
 * The controls of a document, in its order (`{ key, kind, value }`; `value`: of a radio or a checkbox with one), as
 * groups by key: `groups` maps a key to its kind and to the indices of its controls, in the order in which keys
 * first occur; `unbound` are the indices of the controls that take no part (no key, no kind, a second control of a
 * kind that admits one, a kind other than its key's, a radio or checkbox whose value an earlier one of its key has).
 */
export function groupControls(controls) {
  const groups = new Map();
  const unbound = [];
  controls.forEach(({ key, kind, value }, index) => {
    const group = groups.get(key);
    if (key === null || kind === null) unbound.push(index);
    else if (!group) groups.set(key, { kind, members: [index] });
    else if (group.kind !== kind || !SEVERAL.has(kind)) unbound.push(index);
    else if (CHOICES.has(kind) && group.members.some(member => controls[member].value === value)) unbound.push(index);
    else group.members.push(index);
  });
  return { groups, unbound };
}

/**
 * What a group of `kind` shows for the stored `value` of its key (`undefined`: the key has none; `text`: the stored
 * JSON text), given the values its controls offer (`choices`: of options, radios or checkboxes) and what the document
 * declares (`declared`). One choice (a select, radios) that the control does not offer leaves a select as declared
 * and radios unchosen; several choices (a select of several, checkboxes) show those of the stored ones that are
 * offered; text shows any value, one that is no string as its stored JSON text.
 */
export function shownValue(kind, choices, value, declared, text) {
  if (value === undefined) return declared;
  switch (kind) {
    case TEXT: return typeof value === 'string' ? value : text;
    case OPTION: return choices.includes(value) ? value : declared;
    case OPTIONS: return Array.isArray(value) ? choices.filter(choice => value.includes(choice)) : declared;
    case RADIO: return choices.includes(value) ? value : null;
    case FLAG: return value === true;
    case SET: return Array.isArray(value) ? choices.filter(choice => value.includes(choice)) : [];
    default: throw new Error(`No value is shown for a control of kind ${kind}.`);
  }
}

function same(a, b) { return JSON.stringify(a) === JSON.stringify(b); }

/**
 * The state of a form over the stored values of its artifact. `fields` is the form: `keys` (those of every kind but
 * buttons), and for a key `kind(key)`, `choices(key)`, `declared(key)` (what its controls show as the document
 * declares them), `read(key)` (what they show now) and `show(key, value)`.
 *
 * A key is unsaved while somebody changed its controls and they show another value than the stored one would;
 * only unsaved keys are written, so a reader who changes nothing writes nothing, whatever the document declares.
 */
export class FormState {
  #fields; #declared; #base; #touched = new Set(); #sent = new Map();
  constructor(fields) {
    this.#fields = fields;
    this.#declared = new Map(fields.keys.map(key => [key, fields.declared(key)]));
    this.#base = new Map(this.#declared);
    // What a control shows beyond what the document declares was entered before the form existed (while the page
    // or its values loaded, or by the browser restoring a page): somebody's change, and unsaved.
    for (const key of fields.keys) if (!same(fields.read(key), this.#declared.get(key))) this.#touched.add(key);
  }
  /**
   * Takes `values` as the stored ones (`json`: their JSON texts). A key whose reader changed its controls since the
   * form last accounted for them (since `pending` sent them, or else since they showed what was stored) keeps what its
   * reader entered and is unsaved against the new stored value. Every other key shows its stored value, or what the
   * document declares where it has none.
   */
  apply(values, json) {
    for (const key of this.#fields.keys) {
      const current = this.#fields.read(key);
      const accounted = this.#sent.has(key) ? this.#sent.get(key) : this.#base.get(key);
      const entered = this.#touched.has(key) && !same(current, accounted);
      const stored = Object.hasOwn(values, key);
      const shown = shownValue(this.#fields.kind(key), this.#fields.choices(key), stored ? values[key] : undefined,
        this.#declared.get(key), stored ? json[key] : undefined);
      this.#base.set(key, shown);
      if (entered) continue;
      this.#touched.delete(key);
      // A control that shows the value already is left alone: of choices with one value the document's own stays.
      if (!same(current, shown)) this.#fields.show(key, shown);
    }
    this.#sent.clear();
  }
  /** Somebody changed the controls of `key`. */
  touch(key) { if (this.#base.has(key)) this.#touched.add(key); }
  #unsaved(key) { return this.#touched.has(key) && !same(this.#fields.read(key), this.#base.get(key)); }
  /** The unsaved keys, in the order of the document. */
  unsaved() { return this.#fields.keys.filter(key => this.#unsaved(key)); }
  /** What a save writes: the unsaved keys with what their controls show. The form remembers what it gave until the
   * next `apply`, to tell what its reader enters after. */
  pending() {
    this.#sent = new Map(this.unsaved().map(key => [key, this.#fields.read(key)]));
    return Object.fromEntries(this.#sent);
  }
  /** Every unsaved key shows its stored value again. */
  discard() {
    for (const key of this.#touched) if (this.#unsaved(key)) this.#fields.show(key, this.#base.get(key));
    this.#touched.clear();
  }
}
