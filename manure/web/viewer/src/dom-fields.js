/**
 * The controls of a page as the fields of a form (`FormState`): what each bound control shows and how a value is
 * shown in it. `controls` are `{ key, element }` in the order of the document (`key`: null for a control that has
 * none); which of them are bound, and as what, is `groupControls`'s rule. Nothing of a control is changed here
 * until a value is shown in it.
 */
import { controlKind, groupControls, TEXT, OPTION, OPTIONS, RADIO, FLAG, SET, ACTION } from './fields.js';

const UNSAVED_ATTRIBUTE = 'data-unsaved';

function describe(element) {
  const tag = element.tagName.toLowerCase();
  return { tag, type: tag === 'input' ? element.type : null, valued: element.hasAttribute('value'), multiple: tag === 'select' && element.multiple };
}
/** A text control or a select as the document declares it: a copy without what a reader, a script or the browser's
 * restoring of a page did to the original. A copy of an input or a textarea takes the original's text along; a copy
 * of a select starts from its options' `selected` attributes. */
function asDeclared(element) {
  const copy = element.cloneNode(true);
  if (copy.tagName !== 'SELECT') copy.value = copy.defaultValue;
  return copy;
}
/** Values without repetition, in their order: controls or options of one value are one choice. */
function distinct(values) { return [...new Set(values)]; }
const valuesOf = options => distinct([...options].map(option => option.value));

export function domFields(controls) {
  const { groups, unbound } = groupControls(controls.map(({ key, element }) => {
    const kind = controlKind(describe(element));
    // The browser groups radios by their name and their form.
    return { key, kind, scope: kind === RADIO ? element.form : undefined };
  }));
  const elementsOf = key => groups.get(key).members.map(index => controls[index].element);
  const kind = key => groups.get(key).kind;
  const keys = [...groups.keys()].filter(key => kind(key) !== ACTION);
  const actions = [...groups.keys()].filter(key => kind(key) === ACTION);
  const keyOf = new Map([...groups.keys()].flatMap(key => elementsOf(key).map(element => [element, key])));
  const fields = {
    keys,
    kind,
    choices(key) {
      const elements = elementsOf(key);
      if (kind(key) === OPTION || kind(key) === OPTIONS) return valuesOf(elements[0].options);
      return kind(key) === RADIO || kind(key) === SET ? distinct(elements.map(element => element.value)) : [];
    },
    /** What the controls of `key` show as the document declares them now. */
    declared(key) {
      const elements = elementsOf(key);
      switch (kind(key)) {
        case TEXT: case OPTION: return asDeclared(elements[0]).value;
        case OPTIONS: return valuesOf(asDeclared(elements[0]).selectedOptions);
        // Of radios of one group that are declared checked the browser checks the last.
        case RADIO: return elements.filter(element => element.defaultChecked).at(-1)?.value ?? null;
        case FLAG: return elements[0].defaultChecked;
        case SET: return distinct(elements.filter(element => element.defaultChecked).map(element => element.value));
        default: throw new Error(`A control of kind ${kind(key)} declares no value.`);
      }
    },
    read(key) {
      const elements = elementsOf(key);
      switch (kind(key)) {
        case TEXT: case OPTION: return elements[0].value;
        case OPTIONS: return valuesOf(elements[0].selectedOptions);
        case RADIO: return elements.find(element => element.checked)?.value ?? null;
        case FLAG: return elements[0].checked;
        case SET: return distinct(elements.filter(element => element.checked).map(element => element.value));
        default: throw new Error(`A control of kind ${kind(key)} has no value to read.`);
      }
    },
    show(key, value) {
      const elements = elementsOf(key);
      switch (kind(key)) {
        // A select shows a value that none of its options has as no selection.
        case TEXT: case OPTION: elements[0].value = value; break;
        case OPTIONS: { const chosen = new Set(value); for (const option of elements[0].options) option.selected = chosen.has(option.value); break; }
        case RADIO: for (const element of elements) element.checked = element.value === value; break;
        case FLAG: elements[0].checked = value; break;
        case SET: { const checked = new Set(value); for (const element of elements) element.checked = checked.has(element.value); break; }
        default: throw new Error(`A control of kind ${kind(key)} shows no value.`);
      }
    },
    /** What the controls of `key` show when `value` is shown in them: a single-line field has no line breaks, and a
     * text area's are line feeds. */
    normal(key, value) {
      if (kind(key) !== TEXT) return value;
      const scratch = elementsOf(key)[0].cloneNode(false);
      scratch.value = value;
      return scratch.value;
    },
  };
  return {
    fields,
    /** The key a bound control belongs to, or undefined. */
    keyOf: element => keyOf.get(element),
    /** Whether `key` is that of buttons. */
    isAction: key => actions.includes(key),
    /** The controls that take no part: no key, no kind, a name another control had first, a radio of another form. */
    unbound: unbound.map(index => controls[index].element),
    /** The form sets whether its controls accept input, whatever the document declares. `closed`: none does.
     * `saving`: the buttons do not, since a save takes no second one; the other controls stay open, and what is
     * entered meanwhile is unsaved after the save. */
    setDisabled(closed, saving) {
      for (const [element, key] of keyOf) element.disabled = closed || (saving && kind(key) === ACTION);
    },
    /** Marks the controls of the unsaved keys; of radios the chosen one. */
    markUnsaved(unsaved) {
      const marked = new Set(unsaved);
      for (const [element, key] of keyOf) {
        element.toggleAttribute(UNSAVED_ATTRIBUTE, marked.has(key) && (kind(key) !== RADIO || element.checked));
      }
    },
    /** A button whose value is the stored value of its key is pressed. */
    press(values) {
      for (const key of actions) for (const element of elementsOf(key)) {
        element.setAttribute('aria-pressed', String(Object.hasOwn(values, key) && values[key] === element.value));
      }
    },
  };
}
