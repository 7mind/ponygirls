/**
 * Manure's script for the pages of an editable artifact, served at <artifact root>/__manure/editable.js.
 * Load it by an address relative to the page, so that it works wherever the artifact is hosted
 * ('../__manure/editable.js' from a page one directory down).
 *
 * The values are kept by Manure beside the artifact, whose files never change. Whoever can open the page can read
 * them and, while the artifact is editable, write them; the later edit of a key holds and every edit is kept.
 *
 * From the page's own code, any JSON:
 *
 *   <script type="module">
 *     import { load, save } from './__manure/editable.js';
 *     const { values, revision, editable } = await load();     // values: { key: JSON value }
 *     await save({ board: { columns: ['todo', 'done'] } });     // one edit; answers the values after it
 *     await save({}, { remove: ['draft'] });
 *   </script>
 *
 * `save` fails with a `ValuesError` whose `code` says why (`not-editable`, `too-large`, `quota-exceeded`,
 * `rate-limited`, …).
 *
 * Without code of the page's own, a form:
 *
 *   <body data-manure-bind>
 *     <input type="text" name="reviewer">
 *     <label><input type="checkbox" name="approved"> Approved</label>
 *     <button data-manure-save>Save</button> <span data-manure-status></span>
 *     <script type="module" src="__manure/editable.js"></script>
 *   </body>
 *
 * Under the element marked `data-manure-bind` every control with a `name` is bound to the key of that name: a text
 * input or textarea (a string), a select (its value; `multiple`: an array), radios of one name (the chosen value),
 * a checkbox (true or false; with a `value`, checkboxes of one name are an array of the checked values). A key is
 * written only after somebody changed its control: what the page declares is shown until then. A change is unsaved
 * until an element marked `data-manure-save` is clicked, Ctrl+S is pressed or a form is submitted; then every
 * unsaved key is written as one edit. A `<button name="decision" value="approve">` writes its own value at once,
 * with whatever is unsaved.
 *
 * The page can style and follow the form: the bound element carries `data-manure-state` (`saved`, `unsaved`,
 * `saving`, `failed`, `closed`; `unavailable` when the values could not be read) and `data-manure-revision`, an
 * unsaved control carries `data-unsaved`, a button whose value is stored has `aria-pressed="true"`, elements marked
 * `data-manure-status` receive the state in words, and a `manure:state` event with the state as its detail is
 * dispatched on the bound element after every change. While the artifact is closed the bound controls are disabled.
 *
 * Inputs of other types (number, date, file, …) and a second control of a name that is no group are not bound: they
 * carry `data-manure-unbound`, and a warning in the console names them. Their values are the page's to save with
 * `save`.
 */
import { valuesClient, ValuesError } from './values.js';
import { bindForm } from './form.js';
import { describeState, WORDS_REFRESH_MS } from './status.js';
import { SAVING, FAILED } from './session.js';

const client = valuesClient(new URL('./current', import.meta.url).href, (url, init) => fetch(url, init));

export const load = () => client.load();
export const save = (values, options) => client.save(values, options);
export { ValuesError };

const NAMED_CONTROLS = 'input[name], textarea[name], select[name], button[name]';
const SAVE = '[data-manure-save]';
const STATUS = '[data-manure-status]';
const UNREAD = 'The saved values could not be read. Reload the page to try again.';
const UNBOUND_ATTRIBUTE = 'data-manure-unbound';

function stateName(state) {
  if (state.phase === SAVING) return 'saving';
  if (state.phase === FAILED) return 'failed';
  if (!state.editable) return 'closed';
  return state.unsaved.length > 0 ? 'unsaved' : 'saved';
}

/**
 * Binds the named controls under `root` to the values of the artifact, as the header says. Answers the session of
 * the form: `save()`, `discard()`, `act(key, value)` and `state`. Rejects with a `ValuesError` when the values
 * cannot be read; nothing is bound then.
 */
export async function bind(root) {
  const loaded = await client.load();
  const controls = [...root.querySelectorAll(NAMED_CONTROLS)].filter(element => element.name !== '' && !element.matches(SAVE))
    .map(element => ({ key: element.name, element }));
  const words = state => {
    const { text } = describeState(state, Date.now());
    for (const element of root.querySelectorAll(STATUS)) if (element.textContent !== text) element.textContent = text;
  };
  const render = state => {
    root.dataset.manureState = stateName(state);
    root.dataset.manureRevision = String(state.revision);
    if (state.error === null) delete root.dataset.manureError; else root.dataset.manureError = state.error;
    words(state);
    for (const element of root.querySelectorAll(SAVE)) {
      if ('disabled' in element) element.disabled = !state.editable || state.phase === SAVING || state.unsaved.length === 0;
    }
    root.dispatchEvent(new CustomEvent('manure:state', { bubbles: true, detail: state }));
  };
  const { session, unbound } = bindForm({ root, controls, client, loaded, render });
  setInterval(() => words(session.state), WORDS_REFRESH_MS);
  root.addEventListener('click', event => {
    if (!(event.target instanceof Element) || event.target.closest(SAVE) === null) return;
    event.preventDefault();
    session.save();
  });
  // A named control that takes no part looks like one that does: it is marked, and the page's author is told.
  for (const element of unbound) element.setAttribute(UNBOUND_ATTRIBUTE, '');
  if (unbound.length > 0) {
    const named = unbound.map(element => `<${element.tagName.toLowerCase()}${element.type ? ` type="${element.type}"` : ''} name="${element.name}">`);
    console.warn(`Manure does not save ${named.join(', ')}: bound are text inputs, textareas, selects, radios, checkboxes and buttons, ` +
      'and a name belongs to one control or to one group of radios, valued checkboxes or buttons. Use load() and save() for anything else.');
  }
  return session;
}

const declared = document.querySelector('[data-manure-bind]');
if (declared !== null) {
  bind(declared).catch(error => {
    declared.dataset.manureState = 'unavailable';
    declared.dataset.manureError = error instanceof ValuesError ? error.code : 'unavailable';
    for (const element of declared.querySelectorAll(STATUS)) element.textContent = UNREAD;
    // Anything but a refusal or a missing answer is a defect of this script: it stays visible.
    if (!(error instanceof ValuesError)) throw error;
  });
}
