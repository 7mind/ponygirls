import assert from "node:assert/strict";
import { test } from "node:test";
import { isAccountHash, isForeignHash, isModelsHash, parseRoute, roomHash, type ModelsView } from "../src/router.ts";

test("routes of design 9.2; anything else is no route", () => {
  assert.deepEqual(parseRoute(""), { name: "home" });
  assert.deepEqual(parseRoute("#/"), { name: "home" });
  assert.deepEqual(parseRoute("#/rooms"), { name: "rooms" });
  assert.deepEqual(parseRoute("#/connect"), { name: "connect" });
  assert.deepEqual(parseRoute("#/search"), { name: "search" });
  assert.deepEqual(parseRoute("#/room/deploy-sync"), { name: "room", room: "deploy-sync", target: null });
  assert.deepEqual(parseRoute("#/room/deploy-sync/m/1033"), { name: "room", room: "deploy-sync", target: 1033 });
  for (const hash of ["#/room/Deploy", "#/room/", "#/room/a/m/0", "#/room/a/m/2147483648", "#/room/a/m/x", "#/search?q=x", "#/nothing", "#main"]) assert.equal(parseRoute(hash), null, hash);
  assert.equal(roomHash("a", 3), "#/room/a/m/3");
  assert.ok(isAccountHash("#account/tokens") && !isAccountHash("#/rooms"));
});

const EVERY_ANSWER: readonly ModelsView[] = [true, false, null];

test("the page reads nothing of a fragment that begins #models, whatever follows the prefix, on a server that has the Models view and while the server has not answered", () => {
  for (const hash of ["#models", "#models?range=7d", "#models/embedding", "#models?x=1#/room/a", "#modelsX"]) {
    assert.equal(isModelsHash(hash), true, hash);
    assert.equal(isForeignHash(hash, true), true, `${hash} on a server that has the view`);
    assert.equal(isForeignHash(hash, null), true, `${hash} while the server has not answered`);
  }
});

test("on a server known to have no Models view a models fragment is the page's to read, and is no route: the page replaces it with the default as any other", () => {
  for (const hash of ["#models", "#models?range=7d", "#models/embedding"]) {
    assert.equal(isForeignHash(hash, false), false, hash);
    assert.equal(parseRoute(hash), null, hash);
  }
});

test("what the server said of its Models view changes nothing of any other fragment: an account fragment is never the page's, a route always", () => {
  for (const modelsView of EVERY_ANSWER) {
    for (const hash of ["#account", "#account/tokens", "#account-enroll=code"]) assert.equal(isForeignHash(hash, modelsView), true, hash);
    for (const hash of ["", "#/", "#/rooms", "#/search", "#/room/deploy-sync/m/7", "#/nothing", "#main", "#/models", "#model"]) {
      assert.equal(isForeignHash(hash, modelsView), false, hash);
      assert.equal(isModelsHash(hash), false, hash);
    }
  }
});
