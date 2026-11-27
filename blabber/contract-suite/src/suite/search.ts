/**
 * What a browser client can observe of search without depending on an index: admission, refusals, the shape of the
 * capabilities. Registered only for a world whose service has the search unit built (ruling R7). Hits, totals,
 * ranking, `pending`, an empty scope, the scope limit, the scope of a search with a bearer token (Q208) and an
 * administrator's search with othersDirect (Q206) belong to the search unit (U13).
 */
import assert from "node:assert/strict";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { FAILURE_CODE, type PersonClient } from "../client.ts";
import { agent, joined, never, post, refused, refusedWith, type Scenario, signIn, unique } from "./world.ts";

/** The fixed text of section 8.5 of the design for a mode that needs an embedding endpoint that is not configured. */
const NOT_CONFIGURED = "semantic retrieval is not configured; lexical-only capability";
/** Section 7.6 of the design. */
const QUERY_UNITS = 2_048;
const PAGE_LIMIT = 50;

function search(client: PersonClient, query: string, mode: SearchMode, room: string | undefined, othersDirect: boolean, limit: number): Promise<SearchResult> {
  return client.search(new SearchRequest(query, mode, room, undefined, undefined, false, othersDirect, 0, limit), never);
}

export function searchCases(scenario: Scenario): void {
  scenario("capabilities list Lexical for room messages, and the modes for direct messages are among them", ["search", "browsers"], async (world) => {
    const person = await signIn(world, "first");
    const capabilities = await person.client.capabilities(never);
    assert.ok(capabilities.modes.includes(SearchMode.Lexical), capabilities.modes.join(", "));
    assert.ok(capabilities.directModes.every((mode) => capabilities.modes.includes(mode)), capabilities.directModes.join(", "));
  });

  scenario("a mode the capabilities do not list is unavailable with the fixed message", ["search", "browsers"], async (world, room) => {
    const person = await joined(world, "first", room);
    const capabilities = await person.client.capabilities(never);
    for (const mode of [SearchMode.Semantic, SearchMode.Hybrid].filter((candidate) => !capabilities.modes.includes(candidate))) {
      const failure = await refusedWith(FAILURE_CODE.unavailable, search(person.client, "harbour", mode, room, false, 10));
      assert.equal(failure.detail, NOT_CONFIGURED);
    }
  });

  scenario("othersDirect in a search is forbidden for a person who is not an administrator, and for an administrator where the service refuses it", ["search", "browsers"], async (world, room, profile) => {
    const person = await joined(world, "first", room);
    await refusedWith(FAILURE_CODE.forbidden, search(person.client, "harbour", SearchMode.Lexical, room, true, 10));
    if (profile.othersDirect === "refused") {
      const administrator = await joined(world, "administrator", room);
      await refusedWith(FAILURE_CODE.forbidden, search(administrator.client, "harbour", SearchMode.Lexical, room, true, 10));
    }
  });

  scenario("a search in a room the caller may not read answers not-found, as for a room that does not exist", ["search", "browsers"], async (world, room) => {
    const owner = await agent(world, "second", room, "worker");
    await post(owner, room, [], "harbour notes", undefined);
    const person = await signIn(world, "first");
    await refusedWith(FAILURE_CODE.notFound, search(person.client, "harbour", SearchMode.Lexical, room, false, 10));
    await refusedWith(FAILURE_CODE.notFound, search(person.client, "harbour", SearchMode.Lexical, unique("room"), false, 10));
  });

  scenario("a search refuses a query longer than 2048 UTF-16 units and a page larger than 50", ["search", "browsers"], async (world, room) => {
    const person = await joined(world, "first", room);
    await refused(search(person.client, "a".repeat(QUERY_UNITS + 1), SearchMode.Lexical, room, false, 10));
    await refused(search(person.client, "😀".repeat(QUERY_UNITS / 2) + "a", SearchMode.Lexical, room, false, 10));
    await refused(search(person.client, "harbour", SearchMode.Lexical, room, false, PAGE_LIMIT + 1));
    // The bounds themselves are admitted; what the answer holds is the search unit's.
    await search(person.client, "😀".repeat(QUERY_UNITS / 2), SearchMode.Lexical, room, false, PAGE_LIMIT);
  });
}
