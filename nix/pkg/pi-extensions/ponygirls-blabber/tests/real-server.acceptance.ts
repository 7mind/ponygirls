/**
 * The shared client contract suite (`blabber/contract-suite`) with the extension's HTTP client as the session client,
 * against a real blabber server. On demand only, through `tests/run-real.sh`, which creates the server instance and its
 * accounts and sets the variables read here; not part of the flake check.
 *
 * The world signs nobody in, and it cannot move the server's clock, watch its waiting pulls or set a room's head: the
 * profile declares raw HTTP access and search (U13, with the configuration's `indexing` and `retrieval` blocks that
 * `blabber/scripts/pilot-server.sh` writes, lexical only), so the suite registers the cases that need nothing else. The
 * case after the suite runs the tool's search action with the extension's HTTP client (`src/search.ts`, which, unlike the
 * tool's registration, needs nothing of Pi: the packaged tree the run links has no Pi).
 */
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import test from "node:test";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { AttachRequest } from "@ponygirls/blabber-api/blabber/api/AttachRequest.js";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { type ContractAccount, type ContractWorld, type WorldProfile, blabberClientContract } from "../../../../../blabber/contract-suite/src/suite/index.ts";
import { httpSessionClient } from "../../../../../blabber/contract-suite/src/http.ts";
import { PRODUCTION_LIMITS } from "../../../../../blabber/contract-suite/src/limits.ts";
import { HttpBlabberClient } from "../src/http-client.ts";
import { runSearch, SearchMemory, SearchRefusal, type SearchSession } from "../src/search.ts";
import { readTokenFile } from "../src/settings.ts";
import { PRODUCTION_TIMING, systemScheduler } from "../src/timing.ts";
import { suiteSessionClient } from "./support/contract.ts";

function required(name: string): string {
  const value = process.env[name];
  if (value === undefined || value === "") throw new Error(`${name} is not set: run tests/run-real.sh`);
  return value;
}

const origin = required("BLABBER_REAL_URL");
const TOKEN_FILE: Readonly<Record<ContractAccount, string>> = {
  first: required("BLABBER_REAL_TOKEN_FILE_FIRST"),
  second: required("BLABBER_REAL_TOKEN_FILE_SECOND"),
  third: required("BLABBER_REAL_TOKEN_FILE_THIRD"),
  administrator: required("BLABBER_REAL_TOKEN_FILE_ADMINISTRATOR"),
  service: required("BLABBER_REAL_TOKEN_FILE_SERVICE"),
};
const fetcher: typeof fetch = (input, init) => fetch(input, init);

/**
 * The configuration `blabber/scripts/pilot-server.sh` writes: the example's limits, no `othersDirect` for administrators,
 * and search without an embedding endpoint.
 */
const profile: WorldProfile = {
  controlsTime: false, observesPulls: false, othersDirect: "refused", searchBuilt: true, liveSocket: false, rawHttp: true, setsHeads: false, browsers: false,
  limits: PRODUCTION_LIMITS,
};

function noBrowser(): never {
  throw new Error("the server has no browser sessions yet; no case of this profile asks for one");
}

function extensionClient(account: ContractAccount): HttpBlabberClient {
  return new HttpBlabberClient({ endpoint: origin, readToken: () => readTokenFile(TOKEN_FILE[account]), fetch: fetcher, timing: PRODUCTION_TIMING, scheduler: systemScheduler });
}

async function open(): Promise<ContractWorld> {
  return {
    token: (account) => suiteSessionClient(
      extensionClient(account),
      httpSessionClient({ origin, token: readTokenFile(TOKEN_FILE[account]), fetch: fetcher }),
    ),
    browser: noBrowser,
    clock: undefined,
    pulls: undefined,
    wire: { origin, token: (account) => readTokenFile(TOKEN_FILE[account]), session: async () => noBrowser() },
    heads: undefined,
    close: async () => {},
  };
}

blabberClientContract("the extension's HTTP client against the real server", profile, open);

const never = new AbortController().signal;

/** An agent session of the account in the room, as the extension attaches one, with what its tool calls need. */
async function session(account: ContractAccount, room: string, nick: string): Promise<{ tool: SearchSession & { self: string }; post: (to: string[], body: string) => Promise<void> }> {
  const client = extensionClient(account);
  const id = `real-${randomBytes(6).toString("hex")}`;
  const key = `pi:${id}`;
  const attached = await client.attach(new AttachRequest(room, key, new AgentInfo("", "", "pi", id, "", ""), nick, "", Accept.Room, undefined), never);
  let posts = 0;
  return {
    tool: {
      client, room, self: attached.participant.handle, owner: attached.participant.owner, nextMarker: () => "mmmmmm",
      search: { memory: new SearchMemory(), scheduler: systemScheduler, timing: PRODUCTION_TIMING },
    },
    post: async (to, body) => {
      await client.post(new PostRequest(room, key, to, body, undefined, `${key}-${++posts}`), never);
    },
  };
}

test("the tool's search action against the real server: lexical by default, hits framed with room, sender and excerpt, an unserved mode refused before it is sent, a room of no membership not-found", async () => {
  const term = `w${randomBytes(6).toString("hex")}`;
  const room = `search-${randomBytes(4).toString("hex")}`;
  const elsewhere = `search-${randomBytes(4).toString("hex")}`;
  const first = await session("first", room, "searcher");
  const second = await session("second", room, "peer");
  const lonely = await session("second", elsewhere, "alone");
  const self = first.tool.self;
  await second.post([], `${term} to the room`);
  await second.post([self], `${term} to first`);
  await lonely.post([], `${term} where first never was`);
  const found = await runSearch(first.tool, { query: term }, never);
  assert.deepEqual([found.details.mode, found.details.defaulted, found.details.count, found.details.total, found.details.countScope], ["lexical", true, 2, "2", "ExactMatches"]);
  const lines = found.text.split("\n");
  assert.ok(lines.includes("[blabber mmmmmm] Lexical search: this server does not serve hybrid search, which also searches by meaning."), found.text);
  const direct = `· room ${room} (this session's room) · #2 ${second.tool.self} → you (direct), `;
  assert.ok(lines.some((line) => line.startsWith("[blabber mmmmmm] rank ") && line.includes(direct)), found.text);
  assert.ok(lines.includes(`mmmmmm| ${term} to first`) && lines.includes(`mmmmmm| ${term} to the room`), found.text);
  assert.ok(!found.text.includes("where first never was"), found.text);
  assert.equal(lines.at(-1), "[blabber mmmmmm] No more hits.");
  await assert.rejects(runSearch(first.tool, { query: term, mode: "hybrid" }, never),
    /^Error: blabber search: this server does not serve hybrid search; it serves lexical\. Nothing was sent/);
  await assert.rejects(runSearch(first.tool, { query: term, room: elsewhere }, never), (error: unknown) => {
    assert.ok(error instanceof SearchRefusal, String(error));
    assert.equal(error.failure.code, "not-found");
    assert.ok(error.advice.startsWith(`Room ${elsewhere} does not exist or your account is not a member of it; the server does not say which.`), error.advice);
    return true;
  });
  const capabilities = await first.tool.client.capabilities(never);
  assert.deepEqual([capabilities.modes, capabilities.directModes], [[SearchMode.Lexical], [SearchMode.Lexical]]);
});
