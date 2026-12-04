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

/**
 * The controls of a document, in its order, as groups by key: `groups` maps a key to its kind and to the indices
 * of its controls, in the order in which keys first occur; `unbound` are the indices of the controls that take no
 * part (no kind, a second control of a kind that admits one, a kind other than its key's).
 */
export function groupControls(controls) {
  const groups = new Map();
  const unbound = [];
  controls.forEach(({ key, kind }, index) => {
    const group = groups.get(key);
    if (kind === null) unbound.push(index);
    else if (!group) groups.set(key, { kind, members: [index] });
    else if (group.kind === kind && SEVERAL.has(kind)) group.members.push(index);
    else unbound.push(index);
  });
  return { groups, unbound };
}

/**
 * What a group of `kind` shows for the stored `value` of its key (`undefined`: the key has none), given the values
 * its controls offer (`choices`: of options, radios or checkboxes) and what the document declares (`declared`).
 * A stored value that the control cannot show leaves it as declared, or with nothing chosen; text shows any value,
 * one that is no string as its JSON.
 */
export function shownValue(kind, choices, value, declared) {
  if (value === undefined) return declared;
  switch (kind) {
    case TEXT: return typeof value === 'string' ? value : JSON.stringify(value);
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
 * buttons), and for a key `kind(key)`, `choices(key)`, `read(key)` (what its controls show now) and
 * `show(key, value)`. What the controls show when the form is created is what the document declares.
 *
 * A key is unsaved while somebody changed its controls and they show another value than the stored one would;
 * only unsaved keys are written, so a reader who changes nothing writes nothing, whatever the document declares.
 */
export class FormState {
  #fields; #declared; #base; #touched = new Set();
  constructor(fields) {
    this.#fields = fields;
    this.#declared = new Map(fields.keys.map(key => [key, fields.read(key)]));
    this.#base = new Map(this.#declared);
  }
  /** Takes `values` as the stored ones: every key that is not unsaved shows its stored value, or what the document
   * declares where it has none; an unsaved key keeps what its reader entered. */
  apply(values) {
    for (const key of this.#fields.keys) {
      const unsaved = this.#unsaved(key);
      const stored = Object.hasOwn(values, key) ? values[key] : undefined;
      this.#base.set(key, shownValue(this.#fields.kind(key), this.#fields.choices(key), stored, this.#declared.get(key)));
      if (unsaved && !same(this.#fields.read(key), this.#base.get(key))) continue;
      this.#touched.delete(key);
      this.#fields.show(key, this.#base.get(key));
    }
  }
  /** Somebody changed the controls of `key`. */
  touch(key) { if (this.#base.has(key)) this.#touched.add(key); }
  #unsaved(key) { return this.#touched.has(key) && !same(this.#fields.read(key), this.#base.get(key)); }
  /** The unsaved keys, in the order of the document. */
  unsaved() { return this.#fields.keys.filter(key => this.#unsaved(key)); }
  /** What a save writes: the unsaved keys with what their controls show. */
  pending() { return Object.fromEntries(this.unsaved().map(key => [key, this.#fields.read(key)])); }
  /** Every unsaved key shows its stored value again. */
  discard() {
    for (const key of this.#touched) this.#fields.show(key, this.#base.get(key));
    this.#touched.clear();
  }
}
