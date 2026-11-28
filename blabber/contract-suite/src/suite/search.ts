/**
 * What a client can observe of search: admission by both kinds of credential (Q208), refusals and their order, the
 * capabilities, the scope of a search (the rooms of which the caller's account is a member, or the room it names), an
 * empty scope and the scope limit, and which messages a lexical search finds. Registered only for a world whose service
 * has the search unit built. Ranking, scores, `pending` beyond lexical search, the modes that need an embedding
 * endpoint and an administrator's search with othersDirect are the server's own suites (`blabber/server`): the
 * in-memory service matches by substring and has no endpoint.
 *
 * A world may be a server reused between runs: each case finds by a word of its own, and the cases that search every
 * room of an account assume that the account is a member of at most 512 rooms (the case of the limit uses the
 * `service` account, which no other case searches without a room).
 */
import assert from "node:assert/strict";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { randomBytes } from "node:crypto";
import { ArchiveRequest } from "@ponygirls/blabber-api/blabber/api/ArchiveRequest.js";
import { DetachRequest } from "@ponygirls/blabber-api/blabber/api/DetachRequest.js";
import { FAILURE_CODE, type PersonClient, type TokenSearchClient } from "../client.ts";
import { httpTokenSearchClient } from "../http.ts";
import { type ContractAccount, type ContractWorld, agent, joined, never, post, refused, refusedWith, type Scenario, signIn, unique, wireOf } from "./world.ts";

/** The fixed text of section 8.5 of the design for a mode that needs an embedding endpoint that is not configured. */
const NOT_CONFIGURED = "semantic retrieval is not configured; lexical-only capability";
/** Section 7.6 of the design. */
const QUERY_UNITS = 2_048;
const PAGE_LIMIT = 50;
/** At most this many rooms in the scope of one search (design 7.6). */
const SCOPE_ROOMS = 512;

function search(client: PersonClient, query: string, mode: SearchMode, room: string | undefined, othersDirect: boolean, limit: number): Promise<SearchResult> {
  return client.search(new SearchRequest(query, mode, room, undefined, undefined, false, othersDirect, 0, limit), never);
}

/**
 * Search with a bearer token of the account (Q208), over the world's raw HTTP access: the session clients of the
 * suite's worlds predate search and have no search route.
 */
function tokenSearchOf(world: ContractWorld, account: ContractAccount): TokenSearchClient {
  const wire = wireOf(world);
  return httpTokenSearchClient({ origin: wire.origin, token: wire.token(account), fetch: (input, init) => fetch(input, init) });
}

/** A word no other case uses: letters and digits only, one word for every index. */
function word(): string {
  return `w${randomBytes(6).toString("hex")}`;
}

function find(client: TokenSearchClient, query: string, room: string | undefined, direct: boolean | undefined, othersDirect: boolean, includeArchived: boolean): Promise<SearchResult> {
  return client.search(new SearchRequest(query, SearchMode.Lexical, room, direct, undefined, includeArchived, othersDirect, 0, PAGE_LIMIT), never);
}

/** The bodies a result holds, sorted; and that its total counts exactly them. */
function bodies(result: SearchResult): string[] {
  assert.equal(result.total, BigInt(result.hits.length), "total counts what the caller may see, all of it on this page");
  assert.equal(result.pending, 0n, "pending is 0 for a lexical search");
  return result.hits.map((hit) => hit.message.body).sort();
}

export function searchCases(scenario: Scenario): void {
  scenario("capabilities list Lexical for room messages, and the modes for direct messages are among them", ["search", "browsers"], async (world) => {
    const person = await signIn(world, "first");
    const capabilities = await person.client.capabilities(never);
    assert.ok(capabilities.modes.includes(SearchMode.Lexical), capabilities.modes.join(", "));
    assert.ok(capabilities.directModes.every((mode) => capabilities.modes.includes(mode)), capabilities.directModes.join(", "));
  });

  scenario("a mode the capabilities do not list is unavailable with the fixed message and, as every 503, Retry-After (R51)", ["search", "browsers"], async (world, room) => {
    const person = await joined(world, "first", room);
    const capabilities = await person.client.capabilities(never);
    for (const mode of [SearchMode.Semantic, SearchMode.Hybrid].filter((candidate) => !capabilities.modes.includes(candidate))) {
      const failure = await refusedWith(FAILURE_CODE.unavailable, search(person.client, "harbour", mode, room, false, 10));
      assert.equal(failure.detail, NOT_CONFIGURED);
      assert.ok(failure.retryAfterMs !== null && failure.retryAfterMs >= 1_000, "Retry-After on a 503");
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

  scenario("a bearer token is admitted to capabilities and to search (Q208), and gets the capabilities of a browser session", ["search", "wire"], async (world) => {
    const capabilities = await tokenSearchOf(world, "first").capabilities(never);
    assert.ok(capabilities.modes.includes(SearchMode.Lexical), capabilities.modes.join(", "));
    assert.ok(capabilities.directModes.every((mode) => capabilities.modes.includes(mode)), capabilities.directModes.join(", "));
    const service = await tokenSearchOf(world, "service").capabilities(never);
    assert.deepEqual([service.modes, service.directModes], [capabilities.modes, capabilities.directModes]);
  });

  scenario("a bearer token searches every room of which its account is a member, also after its sessions left, and finds what history shows the account", ["search", "wire"], async (world, room) => {
    const term = word();
    const elsewhere = unique("room");
    const first = await agent(world, "first", room, "api");
    const second = await agent(world, "second", room, "peer");
    const third = await agent(world, "third", room, "other");
    await post(second, room, [], `${term} to the room`, undefined);
    await post(second, room, [first.handle], `${term} to first`, undefined);
    await post(second, room, [third.handle], `${term} between second and third`, undefined);
    const lonely = await agent(world, "second", elsewhere, "alone");
    await post(lonely, elsewhere, [], `${term} where first never was`, undefined);
    const firstSearch = tokenSearchOf(world, "first");
    const expected = [`${term} to first`, `${term} to the room`];
    assert.deepEqual(bodies(await find(firstSearch, term, undefined, undefined, false, false)), expected);
    assert.deepEqual(bodies(await find(firstSearch, term, room, undefined, false, false)), expected);
    assert.deepEqual(bodies(await find(firstSearch, term, undefined, true, false, false)), [`${term} to first`]);
    assert.deepEqual(bodies(await find(tokenSearchOf(world, "third"), term, undefined, undefined, false, false)), [`${term} between second and third`, `${term} to the room`]);
    await first.client.detach(new DetachRequest(room, first.key, undefined), never);
    assert.deepEqual(bodies(await find(firstSearch, term, undefined, undefined, false, false)), expected);
    await refusedWith(FAILURE_CODE.notFound, find(firstSearch, term, elsewhere, undefined, false, false));
    await refusedWith(FAILURE_CODE.notFound, find(firstSearch, term, unique("room"), undefined, false, false));
    const found = (await find(firstSearch, term, room, true, false, false)).hits[0];
    assert.ok(found !== undefined);
    assert.deepEqual([found.chunkStart, found.chunkEnd], [0, found.message.body.length]);
  });

  scenario("a bearer token is never an administrator's: othersDirect is forbidden to it, a room its account is no member of is not-found", ["search", "wire"], async (world, room) => {
    const term = word();
    const owner = await agent(world, "second", room, "worker");
    await post(owner, room, [], `${term} notes`, undefined);
    const administrator = tokenSearchOf(world, "administrator");
    await refusedWith(FAILURE_CODE.notFound, find(administrator, term, room, undefined, false, false));
    await refusedWith(FAILURE_CODE.notFound, find(administrator, term, room, undefined, true, false));
    await refusedWith(FAILURE_CODE.forbidden, find(administrator, term, undefined, undefined, true, false));
    await refusedWith(FAILURE_CODE.forbidden, find(tokenSearchOf(world, "second"), term, room, undefined, true, false));
  });

  scenario("an archived room is searched only when archived rooms are included: named without them, the scope is empty and the result too", ["search", "wire", "browsers"], async (world, room) => {
    const term = word();
    const first = await agent(world, "first", room, "api");
    await post(first, room, [], `${term} before the archive`, undefined);
    const administrator = await signIn(world, "administrator");
    await administrator.client.archive(new ArchiveRequest(room, true), never);
    const search = tokenSearchOf(world, "first");
    for (const named of [room, undefined]) {
      const empty = await find(search, term, named, undefined, false, false);
      assert.deepEqual([empty.hits.length, empty.total, empty.pending, empty.mode], [0, 0n, 0n, SearchMode.Lexical]);
      assert.deepEqual(bodies(await find(search, term, named, undefined, false, true)), [`${term} before the archive`]);
    }
  });

  scenario("a search covers at most 512 rooms: beyond them a search without a room is invalid, one that names a room is served", ["search", "wire"], async (world) => {
    const rooms = Array.from({ length: SCOPE_ROOMS + 1 }, () => unique("room"));
    for (const each of rooms) await agent(world, "service", each, "scope");
    const search = tokenSearchOf(world, "service");
    await refusedWith(FAILURE_CODE.invalid, find(search, word(), undefined, undefined, false, false));
    assert.deepEqual(bodies(await find(search, word(), rooms[0], undefined, false, false)), []);
  });

  scenario("R38: a named room that is absent or that the caller may not read is not-found, alike, before any other member of the request is judged", ["search", "wire"], async (world, room) => {
    const owner = await agent(world, "second", room, "worker");
    await post(owner, room, [], `${word()} notes`, undefined);
    const stranger = tokenSearchOf(world, "first");
    const absent = unique("room");
    const requests = (named: string) => [
      new SearchRequest("   ", SearchMode.Lexical, named, undefined, undefined, false, false, 0, 10),
      new SearchRequest(word(), SearchMode.Lexical, named, undefined, undefined, false, false, 0, 0),
      new SearchRequest(word(), SearchMode.Lexical, named, undefined, "Not An Account", false, false, 0, 10),
      new SearchRequest(word(), SearchMode.Lexical, named, undefined, undefined, false, true, 0, 10),
      new SearchRequest(word(), SearchMode.Semantic, named, undefined, undefined, false, false, 1_000_000, 10),
    ];
    const messages = new Set<string>();
    for (const named of [room, absent]) {
      for (const request of requests(named)) messages.add((await refusedWith(FAILURE_CODE.notFound, stranger.search(request, never))).message);
    }
    assert.equal(messages.size, 1, [...messages].join(" | "));
    await refusedWith(FAILURE_CODE.invalid, stranger.search(new SearchRequest(word(), SearchMode.Lexical, "Not A Room", undefined, undefined, false, false, 0, 0), never));
  });

  scenario("R37, R43, R46: a blank query (JavaScript's white space), a query with a NUL and an offset beyond the mode's ranking window are invalid, before an unserved mode; a sender without a message gives an empty result", ["search", "wire"], async (world, room) => {
    await agent(world, "first", room, "api");
    const search = tokenSearchOf(world, "first");
    await refusedWith(FAILURE_CODE.invalid, search.search(new SearchRequest(" \t ", SearchMode.Lexical, room, undefined, undefined, false, false, 0, 10), never));
    await refusedWith(FAILURE_CODE.invalid, search.search(new SearchRequest("\u2003\u3000\ufeff", SearchMode.Lexical, room, undefined, undefined, false, false, 0, 10), never));
    await refusedWith(FAILURE_CODE.invalid, search.search(new SearchRequest(`${word()}\u0000`, SearchMode.Lexical, room, undefined, undefined, false, false, 0, 10), never));
    await refusedWith(FAILURE_CODE.invalid, search.search(new SearchRequest(word(), SearchMode.Semantic, room, undefined, undefined, false, false, 1_000, 10), never));
    await refusedWith(FAILURE_CODE.invalid, search.search(new SearchRequest(word(), SearchMode.Hybrid, room, undefined, undefined, false, false, 2_000, 10), never));
    const nobody = await search.search(new SearchRequest(word(), SearchMode.Lexical, room, undefined, unique("nobody").replace("-", ""), false, false, 0, 10), never);
    assert.deepEqual([nobody.hits.length, nobody.total, nobody.countScope, nobody.rankingLimit], [0, 0n, "ExactMatches", undefined]);
  });
}
