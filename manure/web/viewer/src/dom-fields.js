/**
 * The controls of a page as the fields of a form (`FormState`): what each bound control shows and how a value is
 * shown in it. `controls` are `{ key, element }` in the order of the document; which of them are bound, and as
 * what, is `groupControls`'s rule.
 */
import { controlKind, groupControls, TEXT, OPTION, OPTIONS, RADIO, FLAG, SET, ACTION } from './fields.js';

const UNSAVED_ATTRIBUTE = 'data-unsaved';

function describe(element) {
  const tag = element.tagName.toLowerCase();
  return { tag, type: tag === 'input' ? element.type : null, valued: element.hasAttribute('value'), multiple: tag === 'select' && element.multiple };
}

export function domFields(controls) {
  const { groups, unbound } = groupControls(controls.map(({ key, element }) => ({ key, kind: controlKind(describe(element)) })));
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
      if (kind(key) === OPTION || kind(key) === OPTIONS) return [...elements[0].options].map(option => option.value);
      return kind(key) === RADIO || kind(key) === SET ? elements.map(element => element.value) : [];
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
    /** The controls that take no part: no kind, or a name another control had first. */
    unbound: unbound.map(index => controls[index].element),
    /** Every bound control accepts input, or none does. */
    setDisabled(disabled) { for (const element of keyOf.keys()) element.disabled = disabled; },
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
