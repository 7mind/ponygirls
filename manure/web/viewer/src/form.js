/**
 * A form over the values of an artifact in a page: the controls under `root` become its fields, a change of a
 * control is unsaved until the session saves, a click on a bound button saves at once, and Ctrl+S (⌘S) saves.
 * `render(state)` is called with the state of the session after every change; the bound controls are disabled while
 * the artifact is closed, the unsaved ones are marked (`data-unsaved`), and a button whose value is the stored one
 * is pressed (`aria-pressed`). The page asks before it is left with unsaved changes.
 */
import { domFields } from './dom-fields.js';
import { FormState, entered } from './fields.js';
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

/**
 * The controls of a form before the values of its artifact are known. `controls`: `{ key, element }` of the document,
 * in its order (`key`: null for a control that has none); the form is these controls, whatever the page adds later.
 * From here on radios of one key are one choice, a form of the page is not sent to its address, and the page asks
 * before it is left while a control shows what nobody saved (before the values are known: what the document does not
 * declare). `start` makes it a form over the values; `cancel` takes it off the page again.
 */
export function prepareForm({ root, controls }) {
  const dom = domFields(controls);
  let session = null;
  const choice = event => dom.chosen(event.target);
  // Enter in a field of a form of the page saves instead.
  const submit = event => { event.preventDefault(); if (session !== null) session.save(); };
  // Also when nothing more can be saved (the artifact was closed meanwhile): what was entered is in this page only.
  const leave = event => {
    const unsaved = session !== null ? session.state.unsaved.length > 0
      : dom.fields.keys.some(key => entered(dom.fields, key, dom.fields.declared(key)));
    if (unsaved) event.preventDefault();
  };
  listen(root, 'change', choice);
  listen(root, 'submit', submit);
  listen(window, 'beforeunload', leave);
  return {
    /** For a form that was not started: nothing of it stays on the page. */
    cancel() {
      unlisten(root, 'change', choice);
      unlisten(root, 'submit', submit);
      unlisten(window, 'beforeunload', leave);
    },
    /** `loaded`: the values as they were read. Answers the session and the controls that take no part. */
    start({ client, loaded, render }) {
      const form = new FormState(dom.fields);
      const update = state => {
        dom.setDisabled(!state.editable, state.phase === SAVING);
        dom.markUnsaved(state.unsaved);
        dom.press(state.values);
        render(state);
      };
      session = new EditSession(client, form, loaded, update);
      const changed = event => {
        const key = dom.keyOf(event.target);
        if (key === undefined || dom.isAction(key)) return;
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
      listen(window, 'keydown', event => {
        if (!(event.ctrlKey || event.metaKey) || event.altKey || event.key.toLowerCase() !== 's' || !session.state.editable) return;
        event.preventDefault();
        session.save();
      });
      update(session.state);
      return { session, unbound: dom.unbound };
    },
  };
}

/** A form over values that are known already. */
export function bindForm({ root, controls, client, loaded, render }) { return prepareForm({ root, controls }).start({ client, loaded, render }); }
