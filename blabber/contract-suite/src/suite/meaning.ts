/**
 * Search by meaning (Semantic and Hybrid) over the scripted vectors of `embedding/scripted.ts`: what a client can
 * observe of the shared retrieval library's counting (R42, R43), as the contract's comment on `SearchResult` defers to
 * it. Registered for a world whose service serves the scripted endpoint (`scriptedEmbedding`); its `index` tells when
 * what was posted is embedded and holds a message unembedded.
 *
 * The library's candidate window: Semantic ranks the nearest embedded messages the caller may see in the query's
 * scope, at most `SEMANTIC_WINDOW` of them, whether they share a word with the query or not; Hybrid ranks the distinct
 * messages of that window and of the lexical leg (the best lexical matches, at most `SEMANTIC_WINDOW` chunks). `total`
 * counts that set; paging reaches exactly it. The scripted vectors make a message's place in the window a matter of
 * its words: no case asserts more of an order than that the nearest message has the highest score of an answer (R47).
 *
 * Every search names the case's room, so that nothing outside the case is in its scope; a case asserts sequence
 * numbers and counts, never message text. The room is of `meaningRoom`, not the one the case is given: a real server
 * embeds in the order of room ids, and that room's id sorts before every other case's.
 */
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import type { SearchResult } from "@ponygirls/blabber-api/blabber/api/SearchResult.js";
import { FAILURE_CODE, type PersonClient } from "../client.ts";
import { CONCEPT } from "../embedding/scripted.ts";
import { type Agent, type ContractWorld, agent, indexOf, joined, never, post, refusedWith, type Scenario, signIn, type WorldProfile } from "./world.ts";

/** The library's ranking window of one leg (`CandidatePolicy.candidatesPerLeg`): Semantic's `rankingLimit`. */
const SEMANTIC_WINDOW = 1_000;
/** Hybrid's `rankingLimit`: its two legs. */
const HYBRID_WINDOW = 2 * SEMANTIC_WINDOW;
const PAGE_LIMIT = 50;
/** Messages of the window case that only the lexical leg holds. */
const LEXICAL_ONLY = 5;
/** The query of every case: a word of the harbour concept. */
const QUERY = CONCEPT.harbour[0];
const MEANING_MODES = [SearchMode.Semantic, SearchMode.Hybrid] as const;
/**
 * The window case's own limit. Its cost is 51 writer attaches, 1,007 posts and their indexing, which a real server does
 * one message at a time. Measured in the real-server world against the run's 60 s per case: 22.1 s and 42.5 s (two
 * runs of the first build), 26.1 s at a load of 69. Posting from all writers at once was tried and left it at 25.3 s and
 * 24.4 s at a load of 28 (posts 5.5 s, then 15.7 s until the last was indexed): the server's indexing bounds the case,
 * so the posts stay sequential.
 */
const WINDOW_CASE_TIMEOUT_MS = 120_000;

/** A room whose id sorts before every room of the suite's other cases ("room-", "zzzz-"): see `IndexControl.settled`. */
function meaningRoom(): string {
  return `00-${randomBytes(6).toString("hex")}`;
}

/** A word of no concept that no other message uses. */
function word(): string {
  return `w${randomBytes(6).toString("hex")}`;
}

/** The nearest to the query that shares no word with it. */
function near(): string {
  return `${CONCEPT.harbour[1]} ${word()}`;
}

/** Of no concept: farther than `near`, nearer than `far`. */
function plain(): string {
  return word();
}

/** Of the other concept only: the farthest. */
function far(): string {
  return `${CONCEPT.meadow[0]} ${word()}`;
}

/** Contains the query's word, so the lexical leg finds it, and is farther than `near` by the other concept. */
function farMatch(): string {
  return `${QUERY} ${CONCEPT.meadow[0]} ${CONCEPT.meadow[1]} ${CONCEPT.meadow[0]} ${word()}`;
}

function search(client: PersonClient, mode: SearchMode, room: string, offset: number, limit: number): Promise<SearchResult> {
  return client.search(new SearchRequest(QUERY, mode, room, undefined, undefined, false, false, offset, limit), never);
}

function seqsOf(result: SearchResult): number[] {
  return result.hits.map((hit) => hit.message.seq);
}

function sorted(seqs: Iterable<number>): number[] {
  return [...seqs].sort((a, b) => a - b);
}

/** Pages to the end within `total` and the ranking window; every page has the same total. The sequences, distinct. */
async function everything(client: PersonClient, mode: SearchMode, room: string, limit: number): Promise<{ first: SearchResult; seqs: number[] }> {
  const first = await search(client, mode, room, 0, limit);
  const seqs = seqsOf(first);
  const window = first.rankingLimit ?? Number.MAX_SAFE_INTEGER;
  for (let offset = limit; BigInt(offset) < first.total && offset < window; offset += limit) {
    const page = await search(client, mode, room, offset, limit);
    assert.equal(page.total, first.total, `${mode}: the total of the page at ${offset}`);
    assert.ok(page.hits.length > 0, `${mode}: the page at ${offset} is within the total and empty`);
    seqs.push(...seqsOf(page));
  }
  assert.equal(new Set(seqs).size, seqs.length, `${mode}: a message on two pages`);
  return { first, seqs: sorted(seqs) };
}

async function posted(sender: Agent, room: string, body: string): Promise<number> {
  return (await post(sender, room, [], body, undefined)).seq;
}

/**
 * Posts every body in order, as agent sessions of `first` that each post at most the world's limit of a minute (the
 * post limit is a participant's), so that no world needs a raised limit or a clock.
 */
async function postAll(world: ContractWorld, profile: WorldProfile, room: string, bodies: readonly string[]): Promise<number[]> {
  const perMinute = profile.limits.postsPerMinute;
  const writers: Agent[] = [];
  for (let n = 0; n * perMinute < bodies.length; n++) writers.push(await agent(world, "first", room, `writer${n}`));
  assert.ok(writers.length <= profile.limits.participantsPerRoom, `${writers.length} writers fit the room`);
  const seqs: number[] = [];
  for (const [index, body] of bodies.entries()) {
    const writer = writers[Math.floor(index / perMinute)];
    if (writer === undefined) throw new Error("a body without its writer");
    seqs.push(await posted(writer, room, body));
  }
  return seqs;
}

export function meaningCases(scenario: Scenario): void {
  scenario("R42: countScope and rankingLimit per mode: Lexical counts exact matches without a limit, Semantic and Hybrid their candidate window", ["embedding", "browsers"], async (world) => {
    const room = meaningRoom();
    const writer = await agent(world, "first", room, "writer");
    await posted(writer, room, near());
    await indexOf(world).settled(room, "first");
    const person = await signIn(world, "first");
    const answers = [];
    for (const mode of [SearchMode.Lexical, ...MEANING_MODES]) {
      const result = await search(person.client, mode, room, 0, PAGE_LIMIT);
      answers.push([result.mode, result.countScope, result.rankingLimit]);
    }
    assert.deepEqual(answers, [
      [SearchMode.Lexical, "ExactMatches", undefined],
      [SearchMode.Semantic, "CandidateWindow", SEMANTIC_WINDOW],
      [SearchMode.Hybrid, "CandidateWindow", HYBRID_WINDOW],
    ]);
  });

  scenario("Semantic finds the nearest message, which shares no word with the query, with the highest score of the answer; Lexical does not find it", ["embedding", "browsers"], async (world) => {
    const room = meaningRoom();
    const writer = await agent(world, "first", room, "writer");
    const nearest = await posted(writer, room, near());
    const farther = [await posted(writer, room, plain()), await posted(writer, room, far())];
    await indexOf(world).settled(room, "first");
    const person = await signIn(world, "first");
    const semantic = await search(person.client, SearchMode.Semantic, room, 0, PAGE_LIMIT);
    const scores = new Map(semantic.hits.map((hit) => [hit.message.seq, hit.score]));
    assert.deepEqual(sorted(scores.keys()), sorted([nearest, ...farther]), "Semantic returns the nearest message and the two farther ones");
    const best = scores.get(nearest);
    if (best === undefined) throw new Error("the nearest message returned without its score");
    for (const seq of farther) {
      const score = scores.get(seq);
      if (score === undefined) throw new Error(`a farther message (${seq}) returned without its score`);
      assert.ok(score < best, `the score of ${seq} is below the nearest's`);
    }
    const lexical = await search(person.client, SearchMode.Lexical, room, 0, PAGE_LIMIT);
    assert.deepEqual([seqsOf(lexical), lexical.total], [[], 0n], "Lexical finds no message without the query's word");
  });

  scenario("R42, R43: Semantic and Hybrid count every message of their candidate window, paging reaches exactly them, the total stays within rankingLimit, and an offset at the window is invalid", ["embedding", "browsers"], async (world) => {
    const room = meaningRoom();
    const writer = await agent(world, "first", room, "writer");
    const all = [];
    for (const body of [near(), farMatch(), plain(), far()]) all.push(await posted(writer, room, body));
    await indexOf(world).settled(room, "first");
    const person = await signIn(world, "first");
    for (const mode of MEANING_MODES) {
      const { first, seqs } = await everything(person.client, mode, room, 1);
      assert.deepEqual(seqs, sorted(all), `${mode}: paging reaches every embedded message in scope`);
      assert.equal(first.total, BigInt(all.length), `${mode}: total counts them`);
      const window = first.rankingLimit;
      assert.ok(window !== undefined && first.total <= BigInt(window), `${mode}: the total is within rankingLimit`);
      await refusedWith(FAILURE_CODE.invalid, search(person.client, mode, room, window, 1));
    }
  });

  scenario("total never counts a message the caller may not see: a direct message between others, the nearest to the query, is neither counted nor returned, for a member and for an administrator without othersDirect", ["embedding", "browsers"], async (world) => {
    const room = meaningRoom();
    const sender = await agent(world, "first", room, "sender");
    const recipient = await agent(world, "second", room, "recipient");
    const visible = [await posted(sender, room, plain()), await posted(recipient, room, far())];
    const direct = (await post(sender, room, [recipient.handle], near(), undefined)).seq;
    await indexOf(world).settled(room, "first");
    const party = await signIn(world, "first");
    const member = await joined(world, "third", room);
    const administrator = await signIn(world, "administrator");
    for (const mode of MEANING_MODES) {
      const own = await everything(party.client, mode, room, PAGE_LIMIT);
      assert.deepEqual([own.seqs, own.first.total], [sorted([...visible, direct]), 3n], `${mode}: a party counts and finds the direct message`);
      for (const [who, reader] of [["a member", member], ["an administrator", administrator]] as const) {
        const seen = await everything(reader.client, mode, room, PAGE_LIMIT);
        assert.deepEqual([seen.seqs, seen.first.total, seen.first.pending], [sorted(visible), 2n, 0n], `${mode}, ${who}: only the room's messages`);
      }
    }
  });

  scenario("pending counts a message in scope that is not embedded yet, which Lexical finds by its word while Semantic and Hybrid neither count it in total nor return it; once embedded it moves to their total", ["embedding", "browsers"], async (world) => {
    const room = meaningRoom();
    const writer = await agent(world, "first", room, "writer");
    const embedded = await posted(writer, room, plain());
    const index = indexOf(world);
    await index.settled(room, "first");
    const person = await signIn(world, "first");
    const marker = word();
    const hold = index.hold(marker);
    const held = await (async (): Promise<number> => {
      try {
        // The query's word: Hybrid's lexical leg would find it if it searched what is not embedded.
        const seq = await posted(writer, room, `${QUERY} ${marker}`);
        await hold.arrived();
        const lexical = await search(person.client, SearchMode.Lexical, room, 0, PAGE_LIMIT);
        assert.deepEqual([seqsOf(lexical), lexical.total, lexical.pending], [[seq], 1n, 0n], "Lexical finds the message that is not embedded; pending is 0 for Lexical");
        for (const mode of MEANING_MODES) {
          const result = await search(person.client, mode, room, 0, PAGE_LIMIT);
          assert.deepEqual([seqsOf(result), result.total, result.pending], [[embedded], 1n, 1n], `${mode}: while the message is not embedded`);
        }
        return seq;
      } finally {
        hold.release();
      }
    })();
    await index.settled(room, "first");
    for (const mode of MEANING_MODES) {
      const result = await search(person.client, mode, room, 0, PAGE_LIMIT);
      assert.deepEqual([sorted(seqsOf(result)), result.total, result.pending], [sorted([embedded, held]), 2n, 0n], `${mode}: once it is embedded`);
    }
  });

  scenario("the candidate window: with more embedded messages in scope than one leg holds, Semantic counts and pages its window only, which keeps the oldest of equal distances, and Hybrid the distinct union with the lexical leg; a farther message without the query's word is in neither", ["embedding", "browsers"], async (world, _room, profile) => {
    const room = meaningRoom();
    // One more message at the nearest distance than the window holds: the library orders equal distances by room, then
    // sequence, so the newest of them falls outside. `plain` is farther than every other and has no word of the query.
    const bodies = [...Array.from({ length: SEMANTIC_WINDOW + 1 }, near), ...Array.from({ length: LEXICAL_ONLY }, farMatch), plain()];
    const seqs = await postAll(world, profile, room, bodies);
    const equal = sorted(seqs.slice(0, SEMANTIC_WINDOW + 1));
    const nearest = equal.slice(0, SEMANTIC_WINDOW);
    const outside = equal[SEMANTIC_WINDOW];
    const matching = seqs.slice(SEMANTIC_WINDOW + 1, SEMANTIC_WINDOW + 1 + LEXICAL_ONLY);
    const farthest = seqs[seqs.length - 1];
    if (outside === undefined || farthest === undefined) throw new Error("the window case posted fewer messages than it planned");
    await indexOf(world).settled(room, "first");
    const person = await signIn(world, "first");
    const semantic = await everything(person.client, SearchMode.Semantic, room, PAGE_LIMIT);
    assert.equal(semantic.first.total, BigInt(SEMANTIC_WINDOW), "Semantic: total is the window");
    assert.ok(!semantic.seqs.includes(outside), `Semantic: the newest of the equal distances (${outside}) is outside the window`);
    assert.ok(!semantic.seqs.includes(farthest), `Semantic: the farthest message (${farthest}) is outside the window`);
    assert.deepEqual(semantic.seqs, nearest, "Semantic: the window holds the nearest messages, the oldest of equal distances");
    const straddling = await search(person.client, SearchMode.Semantic, room, SEMANTIC_WINDOW - 1, 2);
    assert.equal(straddling.hits.length, 1, "Semantic: the page at the window's end returns what is inside only");
    const hybrid = await everything(person.client, SearchMode.Hybrid, room, PAGE_LIMIT);
    assert.equal(hybrid.first.total, BigInt(SEMANTIC_WINDOW + matching.length), "Hybrid: total is the distinct union of the two legs");
    assert.ok(!hybrid.seqs.includes(outside), `Hybrid: the message outside the semantic window without the query's word (${outside}) is not in the union`);
    assert.ok(!hybrid.seqs.includes(farthest), `Hybrid: the farthest message without the query's word (${farthest}) is not in the union`);
    assert.deepEqual(hybrid.seqs, sorted([...nearest, ...matching]), "Hybrid: the union of the semantic window and the lexical matches");
    const end = SEMANTIC_WINDOW + matching.length;
    const last = await search(person.client, SearchMode.Hybrid, room, end - 1, 2);
    assert.equal(last.hits.length, 1, "Hybrid: the page at the total's end returns what is inside only");
    const beyond = await search(person.client, SearchMode.Hybrid, room, end, 2);
    assert.deepEqual([beyond.hits.length, beyond.total], [0, BigInt(end)], "Hybrid: a page beyond the total and within the window is empty");
  }, WINDOW_CASE_TIMEOUT_MS);
}
