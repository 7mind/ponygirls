/**
 * One reader's work on the form of an editable artifact, without any DOM: what is stored, what is unsaved, and the
 * saves. A change of a control is unsaved until `save`; a save writes every unsaved key as one edit; a button
 * (`act`) writes its own key with whatever is unsaved, at once. After a save the form shows what is stored now,
 * other readers' edits included, and keeps what its reader entered meanwhile.
 */
import { ValuesError } from './values.js';

/** Nothing is in flight and the last save, if any, succeeded. */
export const READY = 'ready';
export const SAVING = 'saving';
/** The last save was refused or got no answer; `error` is its code. What was entered is still in the form. */
export const FAILED = 'failed';

export class EditSession {
  #client; #form; #notify;
  #phase = READY; #error = null; #stored;
  /**
   * `client`: `save(values)` of the artifact's values. `form`: `apply(values, json)`, `unsaved()`, `pending()`,
   * `discard()`. `loaded`: the values as they were read (`{ editable, revision, updatedAt, values, json }`).
   * `notify(state)` is called after every change of the state.
   */
  constructor(client, form, loaded, notify) {
    this.#client = client; this.#form = form; this.#notify = notify;
    this.#stored = loaded;
    form.apply(loaded.values, loaded.json);
  }
  /** `{ phase, error, editable, revision, updatedAt, values, unsaved }`; `unsaved` are the keys a save would write. */
  get state() {
    const { editable, revision, updatedAt, values } = this.#stored;
    return { phase: this.#phase, error: this.#error, editable, revision, updatedAt, values, unsaved: this.#form.unsaved() };
  }
  #changed() { this.#notify(this.state); }
  /** A control changed: nothing is written, the state is. */
  edited() { this.#changed(); }
  /** Writes the unsaved keys as one edit. Answers whether an edit was accepted; nothing happens while a save is in
   * flight, while the artifact is closed, or when nothing is unsaved. */
  save() { return this.#write({}); }
  /** Writes `key` with `value` and the unsaved keys as one edit: a button of the document. */
  act(key, value) { return this.#write({ [key]: value }); }
  async #write(own) {
    if (this.#phase === SAVING || !this.#stored.editable) return false;
    // Asked only when a write follows: the form remembers what it gave.
    const values = { ...this.#form.pending(), ...own };
    if (Object.keys(values).length === 0) return false;
    this.#phase = SAVING; this.#error = null; this.#changed();
    try {
      this.#stored = await this.#client.save(values);
      this.#form.apply(this.#stored.values, this.#stored.json);
      this.#phase = READY;
      return true;
    } catch (error) {
      this.#phase = FAILED;
      this.#error = error instanceof ValuesError ? error.code : 'unavailable';
      // The artifact was closed meanwhile: what is stored stays readable, nothing more can be written.
      if (this.#error === 'not-editable') this.#stored = { ...this.#stored, editable: false };
      // Anything but a refusal or a missing answer is a defect of this code: the reader is told that nothing was
      // saved, and the defect is not hidden behind that.
      if (!(error instanceof ValuesError)) throw error;
      return false;
    } finally { this.#changed(); }
  }
  /** Every unsaved key shows its stored value again. */
  discard() {
    if (this.#phase === SAVING) return;
    this.#form.discard();
    if (this.#phase === FAILED) { this.#phase = READY; this.#error = null; }
    this.#changed();
  }
}
