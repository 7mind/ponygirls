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
 * A value is stored as `JSON.stringify` writes it. `load` also answers `json`, the stored texts by key: a number
 * of more digits than a JavaScript number holds is exact there only. `save` fails with a `ValuesError` whose `code`
 * says why (`not-editable`, `too-large`, `quota-exceeded`, `rate-limited`, …).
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
 * Under the element marked `data-manure-bind` every control with a `name` that exists when this script runs is bound
 * to the key of that name (without surrounding whitespace): a text input or textarea (a string), a select (its
 * value; `multiple`: an array), radios of one name (the chosen value), a checkbox (true or false; with a `value`,
 * checkboxes of one name are an array of the checked values). A key is written only after somebody changed its
 * control: what the page's HTML declares is shown until then, and what a control shows beyond that when the script
 * runs (typed while the page loaded, set by a script, restored by the browser) is such a change. A change is unsaved
 * until an element marked `data-manure-save` is clicked, Ctrl+S is pressed or a form is submitted; then every unsaved
 * key is written as one edit. A `<button name="decision" value="approve">` writes its own value at once, with
 * whatever is unsaved. An element marked `data-manure-save` only saves: neither its own name nor that of a button
 * around it is a key. Radios of one name are one choice within one form, as the browser groups them.
 *
 * The page can style and follow the form: the bound element carries `data-manure-state` (`loading` until the values
 * are read, then `saved`, `unsaved`, `saving`, `failed` or `closed`; `unavailable` when the values could not be
 * read) and `data-manure-revision`, an unsaved control carries `data-unsaved`, a button whose value is stored has
 * `aria-pressed="true"`, elements marked `data-manure-status` receive the state in words, and a `manure:state`
 * event is dispatched on the bound element after every change, with the state as its detail (`phase`: `ready`,
 * `saving`, `failed` or `unavailable`). The script sets `disabled` of the bound controls and of the save elements
 * itself, whatever the page declares: all bound controls while the artifact is closed, the bound buttons while a
 * save is on its way, a save element unless something is unsaved. A field that readers should only read is
 * `readonly`.
 *
 * Not bound: inputs of other types (number, date, file, …), a second control of a name that is no group, a radio
 * in another form than the first radio of its name, a control whose name is no key (empty, longer than 128
 * characters, or with control characters), and controls that the page adds after this script ran. Those that exist
 * when the script runs carry `data-manure-unbound`, and a warning in the console names them. Their values are the
 * page's to save with `save`.
 *
 * Until the values are read (`loading`) a form of the page is not sent to its address either, and the page asks
 * before it is left if a control shows what the page does not declare.
 */
import { valuesClient, ValuesError } from './values.js';
import { prepareForm, listen, elementsUnder, nearest } from './form.js';
import { controlKey } from './fields.js';
import { describeState, WORDS_REFRESH_MS } from './status.js';
import { SAVING, FAILED } from './session.js';

const client = valuesClient(new URL('./current', import.meta.url).href, (url, init) => fetch(url, init));

export const load = () => client.load();
export const save = (values, options) => client.save(values, options);
export { ValuesError };

const NAMED_CONTROLS = 'input[name], textarea[name], select[name], button[name]';
const SAVE = '[data-manure-save]';
const STATUS = '[data-manure-status]';
const LOADING = 'Loading the saved values…';
const UNREAD = 'The saved values could not be read. Reload the page to try again.';
const UNBOUND_ATTRIBUTE = 'data-manure-unbound';
const STATE_EVENT = 'manure:state';
/** `phase` of the state of a form whose values could not be read. */
const UNAVAILABLE = 'unavailable';

function stateName(state) {
  if (state.phase === SAVING) return 'saving';
  if (state.phase === FAILED) return 'failed';
  if (!state.editable) return 'closed';
  return state.unsaved.length > 0 ? 'unsaved' : 'saved';
}
// The bound element may be a form, whose controls' names stand before its own members: its attributes are set and
// its events sent by what no control can stand in for (`form.js` has the same for listeners and queries).
function mark(root, name, value) {
  if (value === null) Element.prototype.removeAttribute.call(root, name); else Element.prototype.setAttribute.call(root, name, value);
}
function words(root, text) {
  for (const element of elementsUnder(root, STATUS)) if (element.textContent !== text) element.textContent = text;
}
function announce(root, state) { EventTarget.prototype.dispatchEvent.call(root, new CustomEvent(STATE_EVENT, { bubbles: true, detail: state })); }

/**
 * Binds the named controls under `root`, an element of this page, to the values of the artifact, as the header says.
 * Answers the session of the form: `save()`, `discard()`, `act(key, value)` and `state`. Rejects with a `ValuesError`
 * when the values cannot be read: nothing is bound then, and the element says `unavailable`.
 */
export async function bind(root) {
  mark(root, 'data-manure-state', 'loading');
  words(root, LOADING);
  // The controls of the form are those that exist now. A save element only saves: a control that is one, and a
  // button that holds one, are no controls of the form.
  const saves = element => element.matches(SAVE) || (element.tagName === 'BUTTON' && elementsUnder(element, SAVE).length > 0);
  const controls = elementsUnder(root, NAMED_CONTROLS).filter(element => !saves(element))
    .map(element => ({ key: controlKey(element.getAttribute('name')), element }));
  const prepared = prepareForm({ root, controls });
  let loaded;
  try { loaded = await client.load(); }
  catch (error) {
    prepared.cancel();
    const code = error instanceof ValuesError ? error.code : UNAVAILABLE;
    mark(root, 'data-manure-state', UNAVAILABLE);
    mark(root, 'data-manure-error', code);
    words(root, UNREAD);
    announce(root, { phase: UNAVAILABLE, error: code, editable: false, revision: 0, updatedAt: null, values: {}, unsaved: [] });
    throw error;
  }
  const render = state => {
    mark(root, 'data-manure-state', stateName(state));
    mark(root, 'data-manure-revision', String(state.revision));
    mark(root, 'data-manure-error', state.error);
    words(root, describeState(state, Date.now()).text);
    for (const element of elementsUnder(root, SAVE)) {
      if ('disabled' in element) element.disabled = !state.editable || state.phase === SAVING || state.unsaved.length === 0;
    }
    announce(root, state);
  };
  const { session, unbound } = prepared.start({ client, loaded, render });
  setInterval(() => words(root, describeState(session.state, Date.now()).text), WORDS_REFRESH_MS);
  listen(root, 'click', event => {
    if (nearest(event.target, SAVE) === null) return;
    event.preventDefault();
    session.save();
  });
  // A named control that takes no part looks like one that does: it is marked, and the page's author is told.
  for (const element of unbound) element.setAttribute(UNBOUND_ATTRIBUTE, '');
  if (unbound.length > 0) {
    const named = unbound.map(element => `<${element.tagName.toLowerCase()}${element.tagName === 'INPUT' ? ` type="${element.type}"` : ''} name="${element.getAttribute('name')}">`);
    console.warn(`Manure does not save ${named.join(', ')}: bound are text inputs, textareas, selects, radios, checkboxes and buttons, ` +
      'a name belongs to one control or to one group of radios (of one form), valued checkboxes or buttons, ' +
      'and is at most 128 characters without control characters. Use load() and save() for anything else.');
  }
  return session;
}

const declared = document.querySelector('[data-manure-bind]');
// A refusal or a missing answer is told on the element; anything else is a defect of this script and stays visible.
if (declared !== null) bind(declared).catch(error => { if (!(error instanceof ValuesError)) throw error; });
