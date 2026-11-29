import assert from "node:assert/strict";
import { test } from "node:test";
import { isAccountHash, parseRoute, roomHash } from "../src/router.ts";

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
