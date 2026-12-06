import assert from "node:assert/strict";
import { test } from "node:test";
import { isLegacyHash, readBrowseState, readViewState, SEARCH_VIEW, viewHash, type View } from "../src/browse-state.ts";
import { isModelsHash, readAddress, type ModelsView } from "../src/router.ts";

const BROWSE: View = { presentation: "list", preset: "browse" };
/** A fragment of the Models view that also reads as a Browse link with a legacy URL filter. */
const BOTH = "#models?project=notes";
/** What the workspace rewrites a Browse link with that filter to. */
const MIGRATED = "#/browse?q=project%3A%22notes%22";
const EVERY_ANSWER: readonly ModelsView[] = [true, false, null];
/** The route's name and address, and the address the page's is rewritten to; null for a fragment the workspace does not read. */
const read = (hash: string, modelsView: ModelsView): readonly [string, string | null, string | null] | null => {
  const address = readAddress(hash, null, modelsView);
  return address === null ? null : [address.route.name, address.route.name === "item" ? null : address.route.hash, address.rewritten];
};

// Behavioral-Active-Blackbox-Atomic: what the workspace reads of an address is a function of the address and of what the server said.
test("a models fragment can read as a Browse link with a legacy filter: read as the workspace's, it would be rewritten", () => {
  assert.equal(isModelsHash(BOTH), true);
  assert.equal(isLegacyHash(BOTH, BROWSE), true);
  const state = readBrowseState(BOTH, "browse");
  assert.equal(state.migrationError, null);
  assert.equal(viewHash(state, BROWSE), MIGRATED);
});

test("the workspace reads nothing of a fragment that begins #models, on a server that has the Models view and while the server has not answered", () => {
  for (const hash of [BOTH, "#models", "#models?tag=x&archive=only", "#models/embedding", "#modelsX"]) {
    assert.equal(read(hash, true), null, `${hash} on a server that has the view`);
    assert.equal(read(hash, null), null, `${hash} while the server has not answered`);
  }
});

test("on a server known to have no Models view a models fragment is read as every unknown fragment is: the default list, a legacy filter rewritten", () => {
  assert.deepEqual(read("#models", false), ["list", "#models", null]);
  assert.deepEqual(read(BOTH, false), ["list", MIGRATED, MIGRATED]);
  // The same answers as for a fragment that no module claims.
  assert.deepEqual(read("#unknown", false), ["list", "#unknown", null]);
  assert.deepEqual(read("#unknown?project=notes", false), ["list", MIGRATED, MIGRATED]);
});

test("what the server said of its Models view changes nothing of any other address: an account fragment is never read, and a legacy link is rewritten as before", () => {
  const oldSearch = "#/search?q=harbour+notes&mode=semantic";
  const searched = viewHash(readViewState(oldSearch, SEARCH_VIEW), SEARCH_VIEW);
  assert.notEqual(searched, oldSearch);
  for (const modelsView of EVERY_ANSWER) {
    assert.equal(read("#account", modelsView), null);
    assert.equal(read("#account/tokens?project=notes", modelsView), null);
    assert.deepEqual(read("", modelsView), ["list", "#/browse", null]);
    assert.deepEqual(read("#/inbox", modelsView), ["list", "#/inbox", null]);
    assert.deepEqual(read("#/browse?project=notes", modelsView), ["list", MIGRATED, MIGRATED]);
    assert.deepEqual(read(oldSearch, modelsView), ["search", searched, searched]);
    assert.deepEqual(read("#/item/notes%3Aone", modelsView), ["item", null, null]);
    assert.deepEqual(read("#unknown?project=notes", modelsView), ["list", MIGRATED, MIGRATED]);
  }
});
