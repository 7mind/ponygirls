/**
 * A form over the values of an artifact in a page: the controls under `root` become its fields, a change of a
 * control is unsaved until the session saves, a click on a bound button saves at once, and Ctrl+S (⌘S) saves.
 * `render(state)` is called with the state of the session after every change; the bound controls are disabled while
 * the artifact is closed, the unsaved ones are marked (`data-unsaved`), and a button whose value is the stored one
 * is pressed (`aria-pressed`). The page asks before it is left with unsaved changes.
 */
import { domFields } from './dom-fields.js';
import { FormState } from './fields.js';
import { EditSession } from './session.js';

/** `controls`: `{ key, element }` of the document, in its order. Answers the session and the controls that take
 * no part. */
export function bindForm({ root, controls, client, loaded, render }) {
  const dom = domFields(controls);
  const form = new FormState(dom.fields);
  const update = state => {
    dom.setDisabled(!state.editable);
    dom.markUnsaved(state.editable ? state.unsaved : []);
    dom.press(state.values);
    render(state);
  };
  const session = new EditSession(client, form, loaded, update);
  const changed = event => {
    const key = dom.keyOf(event.target);
    if (key === undefined || dom.isAction(key)) return;
    form.touch(key);
    session.edited();
  };
  root.addEventListener('input', changed);
  root.addEventListener('change', changed);
  root.addEventListener('click', event => {
    const button = event.target instanceof Element ? event.target.closest('button') : null;
    const key = button === null ? undefined : dom.keyOf(button);
    if (key === undefined || !dom.isAction(key)) return;
    // Inside a form of the page a button would submit it.
    event.preventDefault();
    session.act(key, button.value);
  });
  // A form of the page is never submitted to its address: Enter in a field saves instead.
  root.addEventListener('submit', event => { event.preventDefault(); session.save(); });
  const view = root.ownerDocument.defaultView;
  view.addEventListener('keydown', event => {
    if (!(event.ctrlKey || event.metaKey) || event.altKey || event.key.toLowerCase() !== 's' || !session.state.editable) return;
    event.preventDefault();
    session.save();
  });
  view.addEventListener('beforeunload', event => {
    const { editable, unsaved } = session.state;
    if (editable && unsaved.length > 0) event.preventDefault();
  });
  update(session.state);
  return { session, unbound: dom.unbound };
}
