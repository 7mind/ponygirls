/**
 * A form over the values of an artifact in the viewer: the controls under `root` become its fields, a change of a
 * control is unsaved until the session saves, a click on a bound button saves at once, and Ctrl+S (⌘S) saves.
 * `render(state)` is called with the state of the session after every change; the bound controls are disabled while
 * the artifact is closed, the unsaved ones are marked (`data-unsaved`), and a button whose value is the stored one
 * is pressed (`aria-pressed`). The page asks before it is left with unsaved changes.
 */
import { domFields } from './dom-fields.js';
import { FormState } from './fields.js';
import { EditSession, SAVING } from './session.js';

/** `controls`: `{ key, element }` of the document, in its order (`key`: null for a control that has none), as they
 * were just made: what they show is what the document declares. Answers the session and the controls that take no
 * part. */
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
    form.touch(key);
    session.edited();
  };
  root.addEventListener('input', changed);
  root.addEventListener('change', changed);
  root.addEventListener('click', event => {
    const button = event.target instanceof Element ? event.target.closest('button') : null;
    const key = button === null ? undefined : dom.keyOf(button);
    if (key !== undefined && dom.isAction(key)) session.act(key, button.value);
  });
  window.addEventListener('keydown', event => {
    if (!(event.ctrlKey || event.metaKey) || event.altKey || event.key.toLowerCase() !== 's' || !session.state.editable) return;
    event.preventDefault();
    session.save();
  });
  // Also when nothing more can be saved (the artifact was closed meanwhile): what was entered is in this page only.
  window.addEventListener('beforeunload', event => { if (session.state.unsaved.length > 0) event.preventDefault(); });
  update(session.state);
  return { session, unbound: dom.unbound };
}
