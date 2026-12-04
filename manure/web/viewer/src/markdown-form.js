/**
 * The form of an editable Markdown document in the viewer: the controls the document declares (HTML controls with a
 * `name`, and task-list items) bound to the values of its artifact, and the editing toolbar in the meta line.
 * `renderMarkdown` marks what a document declares; nothing here trusts an attribute the upload wrote.
 */
import { bindForm } from './form.js';
import { controlKey } from './fields.js';
import { describeState, WORDS_REFRESH_MS } from './status.js';
import { SAVING } from './session.js';
import { KEY_ATTRIBUTE, TASK_ATTRIBUTE, COMPLETED_TASK } from './markdown.js';

const TASK_LABEL_LIMIT = 200;
/** What a sanitized document declares: the glyphs of its task-list items and its named controls. */
const DECLARED = `span[${TASK_ATTRIBUTE}], input[${KEY_ATTRIBUTE}], textarea[${KEY_ATTRIBUTE}], select[${KEY_ATTRIBUTE}], button[${KEY_ATTRIBUTE}]`;
const NAMED = `input[${KEY_ATTRIBUTE}], textarea[${KEY_ATTRIBUTE}], select[${KEY_ATTRIBUTE}], button[${KEY_ATTRIBUTE}]`;

/** Whether a document that was sanitized for a form (`html`) declares a control. It is parsed where nothing of it
 * loads or runs. */
export function declaresControls(html) {
  const inert = document.createElement('template');
  inert.innerHTML = html;
  return inert.content.querySelector(DECLARED) !== null;
}

/**
 * Makes the declared controls of a sanitized document live: a task-list item becomes a checkbox of the key
 * `task-<n>`, a named control takes the look of the design system and loses its name (radios get a generated one,
 * which is what groups them for the keyboard). Answers `{ key, element }` in the order of the document; `key` is null
 * for a control whose name is no key.
 */
export function declaredControls(article) {
  for (const glyph of article.querySelectorAll(`span[${TASK_ATTRIBUTE}]`)) {
    const box = document.createElement('input');
    box.type = 'checkbox';
    box.defaultChecked = glyph.getAttribute('aria-label') === COMPLETED_TASK;
    box.setAttribute(KEY_ATTRIBUTE, `task-${glyph.getAttribute(TASK_ATTRIBUTE)}`);
    const item = glyph.parentElement;
    glyph.replaceWith(box);
    box.setAttribute('aria-label', item.textContent.trim().slice(0, TASK_LABEL_LIMIT) || 'Task');
  }
  const named = [...article.querySelectorAll(NAMED)];
  // Every name of the document goes before a generated one is given: a document may use a generated name itself.
  for (const element of named) element.removeAttribute('name');
  const groups = new Map();
  return named.map(element => {
    const key = controlKey(element.getAttribute(KEY_ATTRIBUTE));
    element.setAttribute('autocomplete', 'off');
    if (element.tagName === 'BUTTON') { element.type = 'button'; element.classList.add('btn'); }
    else if (element.tagName === 'INPUT' && element.type !== 'text') element.classList.add('field-choice');
    else element.classList.add('field-text');
    if (key !== null && element.tagName === 'INPUT' && element.type === 'radio') {
      if (!groups.has(key)) groups.set(key, `manure-choice-${groups.size + 1}`);
      element.name = groups.get(key);
    }
    return { key, element };
  });
}

function iconSlot(name) {
  const slot = document.createElement('span');
  slot.className = 'icon icon-sm'; slot.dataset.icon = name; slot.setAttribute('aria-hidden', 'true');
  return slot;
}
function actionButton(label, cls, icon) {
  const button = document.createElement('button');
  button.type = 'button'; button.className = cls;
  if (icon) button.append(iconSlot(icon));
  button.append(label);
  return button;
}

/**
 * The editing toolbar: a chip that says whether the document can be edited, the status of the form, and Discard and
 * Save while something is unsaved. Answers its elements and `render(state)`.
 */
export function editingToolbar(toast) {
  const chip = document.createElement('span');
  const status = document.createElement('span');
  status.setAttribute('role', 'status'); status.setAttribute('aria-live', 'polite');
  const actions = document.createElement('span');
  actions.className = 'edit-actions'; actions.hidden = true;
  const discard = actionButton('Discard', 'btn btn-sm', null);
  const save = actionButton('Save', 'btn btn-sm btn-primary', 'check');
  save.title = 'Save (Ctrl+S)';
  actions.append(discard, save);
  let shown = null;
  function words(state) {
    const { tone, text } = describeState(state, Date.now());
    status.className = `status status-${tone}`;
    if (status.textContent !== text) status.textContent = text;
  }
  setInterval(() => { if (shown !== null) words(shown); }, WORDS_REFRESH_MS);
  function render(state) {
    const label = state.editable ? 'Editable' : 'Editing closed';
    if (shown?.editable !== state.editable) {
      chip.className = state.editable ? 'chip chip-accent' : 'chip';
      chip.replaceChildren(iconSlot(state.editable ? 'edit' : 'lock'), label);
    }
    words(state);
    actions.hidden = !(state.editable && (state.unsaved.length > 0 || state.phase === SAVING));
    discard.disabled = save.disabled = state.phase === SAVING;
    if (shown !== null && state.revision > shown.revision) toast(`Saved · revision ${state.revision}`);
    shown = state;
  }
  return { elements: [chip, status, actions], discard, save, render };
}

/** Binds the declared controls of `article` and the toolbar to the values that were read. */
export function markdownForm({ article, client, loaded, toolbar }) {
  const { session, unbound } = bindForm({ root: article, controls: declaredControls(article), client, loaded, render: toolbar.render });
  // A control that takes no part says so, and a radio among them leaves the group of those that do.
  for (const element of unbound) {
    element.disabled = true;
    element.removeAttribute('name');
    element.title = 'Not saved: another control of this document has the same name, or the name cannot be used.';
  }
  toolbar.save.addEventListener('click', () => session.save());
  toolbar.discard.addEventListener('click', () => session.discard());
  return session;
}
