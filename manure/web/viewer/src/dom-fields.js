/**
 * The controls of a page as the fields of a form (`FormState`): what each bound control shows and how a value is
 * shown in it. `controls` are `{ key, element }` in the order of the document (`key`: null for a control that has
 * none); which of them are bound, and as what, is `groupControls`'s rule.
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

export function domFields(controls) {
  const described = controls.map(({ key, element }) => {
    const kind = controlKind(describe(element));
    return { key, kind, value: kind === RADIO || kind === SET ? element.value : undefined };
  });
  const { groups, unbound } = groupControls(described);
  const elementsOf = key => groups.get(key).members.map(index => controls[index].element);
  const kind = key => groups.get(key).kind;
  const keys = [...groups.keys()].filter(key => kind(key) !== ACTION);
  const actions = [...groups.keys()].filter(key => kind(key) === ACTION);
  const keyOf = new Map([...groups.keys()].flatMap(key => elementsOf(key).map(element => [element, key])));
  // Of the radios of a key one is chosen, wherever in the page they stand: the browser groups radios by their form
  // and name, so several of a key can be checked. The last one is, as among radios of one group.
  for (const key of keys) if (kind(key) === RADIO) {
    for (const element of elementsOf(key).filter(radio => radio.checked).slice(0, -1)) element.checked = false;
  }
  const fields = {
    keys,
    kind,
    choices(key) {
      const elements = elementsOf(key);
      if (kind(key) === OPTION || kind(key) === OPTIONS) return [...elements[0].options].map(option => option.value);
      return kind(key) === RADIO || kind(key) === SET ? elements.map(element => element.value) : [];
    },
    declared(key) {
      const elements = elementsOf(key);
      switch (kind(key)) {
        case TEXT: case OPTION: return asDeclared(elements[0]).value;
        case OPTIONS: return [...asDeclared(elements[0]).selectedOptions].map(option => option.value);
        case RADIO: return elements.findLast(element => element.defaultChecked)?.value ?? null;
        case FLAG: return elements[0].defaultChecked;
        case SET: return elements.filter(element => element.defaultChecked).map(element => element.value);
        default: throw new Error(`A control of kind ${kind(key)} declares no value.`);
      }
    },
    read(key) {
      const elements = elementsOf(key);
      switch (kind(key)) {
        case TEXT: case OPTION: return elements[0].value;
        case OPTIONS: return [...elements[0].selectedOptions].map(option => option.value);
        case RADIO: return elements.find(element => element.checked)?.value ?? null;
        case FLAG: return elements[0].checked;
        case SET: return elements.filter(element => element.checked).map(element => element.value);
        default: throw new Error(`A control of kind ${kind(key)} has no value to read.`);
      }
    },
    show(key, value) {
      const elements = elementsOf(key);
      switch (kind(key)) {
        case TEXT: case OPTION: elements[0].value = value; break;
        case OPTIONS: for (const option of elements[0].options) option.selected = value.includes(option.value); break;
        case RADIO: for (const element of elements) element.checked = element.value === value; break;
        case FLAG: elements[0].checked = value; break;
        case SET: for (const element of elements) element.checked = value.includes(element.value); break;
        default: throw new Error(`A control of kind ${kind(key)} shows no value.`);
      }
    },
  };
  return {
    fields,
    /** The key a bound control belongs to, or undefined. */
    keyOf: element => keyOf.get(element),
    /** Whether `key` is that of buttons. */
    isAction: key => actions.includes(key),
    /** The controls that take no part: no key, no kind, or a name or a choice another control had first. */
    unbound: unbound.map(index => controls[index].element),
    /** A reader chose `element`: of the radios of its key it alone is chosen now. */
    chosen(element) {
      const key = keyOf.get(element);
      if (key === undefined || kind(key) !== RADIO || !element.checked) return;
      for (const other of elementsOf(key)) if (other !== element) other.checked = false;
    },
    /** `closed`: no bound control accepts input. `saving`: the buttons do not, since a save takes no second one;
     * the other controls stay open, and what is entered meanwhile is unsaved after the save. */
    setDisabled(closed, saving) {
      for (const [element, key] of keyOf) element.disabled = closed || (saving && kind(key) === ACTION);
    },
    /** Marks the controls of the unsaved keys; of radios the chosen one. */
    markUnsaved(unsaved) {
      for (const [element, key] of keyOf) {
        element.toggleAttribute(UNSAVED_ATTRIBUTE, unsaved.includes(key) && (kind(key) !== RADIO || element.checked));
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
