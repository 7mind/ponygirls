/**
 * Manure's script for the pages of an editable artifact, served at <artifact root>/__manure/editable.js.
 * Load it by an address relative to the page, so that it works wherever the artifact is hosted:
 *
 *   <script type="module">
 *     import { load, save } from './__manure/editable.js';      // '../__manure/editable.js' one directory down
 *     const { values, revision, editable } = await load();     // values: { key: JSON value }
 *     await save({ board: { columns: ['todo', 'done'] } });     // one edit; answers the values after it
 *     await save({}, { remove: ['draft'] });
 *   </script>
 *
 * The values are kept by Manure beside the artifact, whose files never change. Whoever can open the page can read
 * them and, while the artifact is editable, write them; the later edit of a key holds and every edit is kept.
 * `save` fails with a `ValuesError` whose `code` says why (`not-editable`, `too-large`, `quota-exceeded`,
 * `rate-limited`, …).
 */
import { valuesClient, ValuesError } from './values.js';

const client = valuesClient(new URL('./current', import.meta.url).href, (url, init) => fetch(url, init));

export const load = () => client.load();
export const save = (values, options) => client.save(values, options);
export { ValuesError };
