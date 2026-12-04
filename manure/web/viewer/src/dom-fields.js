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
/** The values of options without repetition, in their order. */
function distinct(options) { return [...new Set([...options].map(option => option.value))]; }
/**
 * Selects, of the options of `select`, those that stand for `values`: of options with one value the ones the document
 * declares selected (`declared`), or else the first. A value that no option has selects nothing.
 */
function choose(select, declared, values) {
  const wanted = new Set(values);
  const offering = new Map();
  for (const option of select.options) {
    if (!wanted.has(option.value)) continue;
    if (!offering.has(option.value)) offering.set(option.value, []);
    offering.get(option.value).push(option);
  }
  const chosen = new Set();
  for (const options of offering.values()) {
    const preferred = options.filter(option => declared.has(option));
    for (const option of preferred.length > 0 ? preferred : options.slice(0, 1)) chosen.add(option);
  }
  // A select of one option follows the option that is selected; nothing is deselected first, which would let the
  // browser choose for a moment.
  if (select.multiple) for (const option of select.options) option.selected = chosen.has(option);
  else for (const option of chosen) option.selected = true;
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
  // What the document itself disables stays disabled, whatever the state of the form.
  const disabled = new Map([...keyOf.keys()].map(element => [element, element.disabled]));

  const declared = new Map();
  const declaredOptions = new Map();
  for (const key of keys) {
    const elements = elementsOf(key);
    if (kind(key) === TEXT) declared.set(key, asDeclared(elements[0]).value);
    else if (kind(key) === FLAG) declared.set(key, elements[0].defaultChecked);
    else if (kind(key) === OPTION || kind(key) === OPTIONS) {
      const copy = asDeclared(elements[0]);
      declared.set(key, kind(key) === OPTION ? copy.value : distinct(copy.selectedOptions));
      declaredOptions.set(key, new Set([...copy.options].flatMap((option, index) => option.selected ? [elements[0].options[index]] : [])));
    } else {
      // Radios and checkboxes with a value. A copy (a control whose value an earlier one of its key has) takes no
      // part, but the document may declare the choice on it, and of radios of one name the browser keeps the last
      // that is checked: what a copy declares or shows is its member's.
      const { members, copies } = groups.get(key);
      const all = [...members.map(index => [index, index]), ...copies].sort(([a], [b]) => a - b)
        .map(([index, member]) => ({ element: controls[index].element, member: controls[member].element }));
      const declaredOn = all.filter(({ element }) => element.defaultChecked);
      const checked = all.filter(({ element }) => element.checked);
      if (kind(key) === RADIO) {
        declared.set(key, declaredOn.at(-1)?.member.value ?? null);
        // Radios of one key are one choice wherever they stand, while the browser groups them by form: of several
        // that are checked, the one that the document does not declare checked is somebody's choice.
        const chosen = (checked.filter(({ element }) => !element.defaultChecked).at(-1) ?? checked.at(-1))?.member ?? null;
        for (const { element } of all) element.checked = element === chosen;
      } else {
        const declaredMembers = new Set(declaredOn.map(({ member }) => member));
        const checkedMembers = new Set(checked.map(({ member }) => member));
        declared.set(key, elements.filter(element => declaredMembers.has(element)).map(element => element.value));
        for (const { element, member } of all) element.checked = element === member && checkedMembers.has(member);
      }
    }
  }
  const fields = {
    keys,
    kind,
    choices(key) {
      const elements = elementsOf(key);
      if (kind(key) === OPTION || kind(key) === OPTIONS) return distinct(elements[0].options);
      return kind(key) === RADIO || kind(key) === SET ? elements.map(element => element.value) : [];
    },
    /** What the controls of `key` show as the document declares them. */
    declared: key => declared.get(key),
    read(key) {
      const elements = elementsOf(key);
      switch (kind(key)) {
        case TEXT: case OPTION: return elements[0].value;
        case OPTIONS: return distinct(elements[0].selectedOptions);
        case RADIO: return elements.find(element => element.checked)?.value ?? null;
        case FLAG: return elements[0].checked;
        case SET: return elements.filter(element => element.checked).map(element => element.value);
        default: throw new Error(`A control of kind ${kind(key)} has no value to read.`);
      }
    },
    show(key, value) {
      const elements = elementsOf(key);
      switch (kind(key)) {
        case TEXT: elements[0].value = value; break;
        case OPTION: choose(elements[0], declaredOptions.get(key), [value]); break;
        case OPTIONS: choose(elements[0], declaredOptions.get(key), value); break;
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
      for (const [element, key] of keyOf) element.disabled = disabled.get(element) || closed || (saving && kind(key) === ACTION);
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
