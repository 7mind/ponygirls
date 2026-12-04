/**
 * A form over the values of an artifact in a page: the controls under `root` become its fields, a change of a
 * control is unsaved until the session saves, a click on a bound button saves at once, and Ctrl+S (⌘S) saves.
 * `render(state)` is called with the state of the session after every change; the bound controls are disabled while
 * the artifact is closed, the unsaved ones are marked (`data-unsaved`), and a button whose value is the stored one
 * is pressed (`aria-pressed`). The page asks before it is left with unsaved changes.
 */
import { domFields } from './dom-fields.js';
import { FormState } from './fields.js';
import { EditSession, SAVING } from './session.js';

// `root` may be a form of the page, and a form answers the name of one of its controls before a member of its own
// (a control named `addEventListener`): what is called on it is taken from where no control can stand.
/** `target.addEventListener(type, listener)`. */
export function listen(target, type, listener) { EventTarget.prototype.addEventListener.call(target, type, listener); }
/** `target.removeEventListener(type, listener)`. */
export function unlisten(target, type, listener) { EventTarget.prototype.removeEventListener.call(target, type, listener); }
/** The elements under `root` that match `selector`, in the order of the document. */
export function elementsUnder(root, selector) { return [...Element.prototype.querySelectorAll.call(root, selector)]; }
/** The nearest element that matches `selector` from `node` up, or null; null for what is no element. */
export function nearest(node, selector) { return node instanceof Element ? Element.prototype.closest.call(node, selector) : null; }

/** `controls`: `{ key, element }` of the document, in its order (`key`: null for a control that has none). Answers
 * the session, the key of a control (`keyOf`), whether a key is that of buttons (`isAction`), and the controls that
 * take no part (`unbound`). */
export function bindForm({ root, controls, client, loaded, render }) {
  const dom = domFields(controls);
  const form = new FormState(dom.fields);
  const update = state => {
    dom.setDisabled(!state.editable, state.phase === SAVING);
    dom.markUnsaved(state.unsaved);
    dom.press(state.values);
    render(state);
  };
  const session = new EditSession(client, form, loaded, update);
  const changed = event => {
    const key = dom.keyOf(event.target);
    if (key === undefined || dom.isAction(key)) return;
    dom.chosen(event.target);
    form.touch(key);
    session.edited();
  };
  listen(root, 'input', changed);
  listen(root, 'change', changed);
  listen(root, 'click', event => {
    const button = nearest(event.target, 'button');
    const key = button === null ? undefined : dom.keyOf(button);
    if (key === undefined || !dom.isAction(key)) return;
    // Inside a form of the page a button would submit it.
    event.preventDefault();
    session.act(key, button.value);
  });
  // A form of the page is never submitted to its address: Enter in a field saves instead.
  listen(root, 'submit', event => { event.preventDefault(); session.save(); });
  listen(window, 'keydown', event => {
    if (!(event.ctrlKey || event.metaKey) || event.altKey || event.key.toLowerCase() !== 's' || !session.state.editable) return;
    event.preventDefault();
    session.save();
  });
  // Also when nothing more can be saved (the artifact was closed meanwhile): what was entered is in this page only.
  listen(window, 'beforeunload', event => { if (session.state.unsaved.length > 0) event.preventDefault(); });
  update(session.state);
  return { session, keyOf: dom.keyOf, isAction: dom.isAction, unbound: dom.unbound };
}
