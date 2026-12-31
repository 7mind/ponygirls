import assert from "node:assert/strict";
import test from "node:test";
import { encodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Accept_values } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Failure } from "@ponygirls/blabber-api/blabber/api/Failure.js";
import { HistoryRequest } from "@ponygirls/blabber-api/blabber/api/HistoryRequest.js";
import { VersionInfo } from "@ponygirls/blabber-api/blabber/api/VersionInfo.js";
import { Activity_values } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { MessageKind_values } from "@ponygirls/blabber-api/blabber/api/MessageKind.js";
import { Outlook_values } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import { ParticipantKind_values } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence_values } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { SearchMode_values } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import { SystemEvent_values } from "@ponygirls/blabber-api/blabber/api/SystemEvent.js";
import { ENUM_VALUES, FAILURE_CODES } from "../../api-shapes/shapes.ts";
import { BlabberFailure, CLIENT_CODE, FAILURE_CODE } from "../src/client.ts";
import { httpSessionClient } from "../src/http.ts";
import { bridgeProfile, openBridgeWorld } from "../src/memory/world.ts";
import { blabberClientContract } from "../src/suite/index.ts";

for (const othersDirect of ["allowed", "refused"] as const) {
  const profile = bridgeProfile(othersDirect);
  blabberClientContract(`HTTP clients against the in-memory service, othersDirect ${othersDirect}`, profile, () => openBridgeWorld(profile));
}

// The client's reading of a response, against a stubbed transport: only the declared UEBA type and one exact DTO.
const never = new AbortController().signal;
function stubbed(status: number, body: Uint8Array, contentType: string = UEBA_MEDIA_TYPE): ReturnType<typeof httpSessionClient> {
  const fetcher: typeof fetch = async () => new Response(Uint8Array.from(body), { status, headers: { "Content-Type": contentType } });
  return httpSessionClient({ origin: "http://blabber.example", token: "not-a-token", fetch: fetcher });
}
async function refusal(work: Promise<unknown>): Promise<BlabberFailure> {
  try {
    await work;
  } catch (error) {
    if (error instanceof BlabberFailure) return error;
    throw error;
  }
  assert.fail("the call succeeded");
}

test("a refusal body that is not a Failure of the contract is invalid-response; a Failure is the server's refusal", async () => {
  const refused = (code: string, message: string, reason?: string) => encodeUeba(Failure.binCodec(), new Failure(code, message, reason));
  const expected = refused("unauthorized", "credential missing");
  const badMessage = Buffer.from(expected);
  badMessage[badMessage.indexOf("credential")] = 0xff;
  const notFailures: [string, Uint8Array][] = [
    ["the old account plane's envelope", Buffer.from('{"error":{"code":"unauthorized","message":"authentication required"}}')],
    ["an empty code", refused("", "missing")],
    ["malformed UTF-8 message", badMessage],
    ["an unknown code", refused("teapot", "short and stout")],
    ["a code for a different status", refused("invalid", "malformed")],
    ["a reason that is no string", Buffer.from([...expected.slice(0, -1), 1, 7])],
    ["a missing reason tag", expected.slice(0, -1)],
    ["a member the contract does not have", Buffer.from([...expected, 0])],
    ["an empty response", Buffer.alloc(0)],
  ];
  for (const [label, body] of notFailures) {
    const failure = await refusal(stubbed(401, body).whoami(never));
    assert.deepEqual([failure.code, failure.status, failure.reason], [CLIENT_CODE.invalidResponse, 401, null], label);
  }
  const known = await refusal(stubbed(409, refused("conflict", "nick is taken", "nick-taken")).whoami(never));
  assert.deepEqual([known.code, known.detail, known.status, known.reason], ["conflict", "nick is taken", 409, "nick-taken"]);
  // A reason the client does not know is carried, not refused (R27).
  const unknownReason = await refusal(stubbed(400, refused("invalid", "m", "a-later-word")).whoami(never));
  assert.deepEqual([unknownReason.code, unknownReason.reason], ["invalid", "a-later-word"]);
  for (const [body, type] of [[Buffer.from("<html>busy</html>"), "text/html"], [refused("unavailable", "busy"), "application/json"],
    [Buffer.from('{"code":"unavailable","message":"busy","reason":null}'), "application/json"]] as const) {
    const proxy = await refusal(stubbed(503, body, type).whoami(never));
    assert.deepEqual([proxy.code, proxy.status], [CLIENT_CODE.invalidResponse, 503]);
  }
});

test("a success body that is not exactly its route's result is invalid-response", async () => {
  const versions = new VersionInfo("current", "minimum", ["current", "earlier"]);
  const bytes = encodeUeba(VersionInfo.binCodec(), versions);
  const count = Buffer.from(bytes);
  count.writeInt32LE(-1, count.lastIndexOf("current") - 1 - 4);
  const notVersions: [string, Uint8Array, string?][] = [
    ["missing fields", bytes.slice(0, 1)], ["invalid list count", count], ["another member", Buffer.from([...bytes, 0])],
    ["an old account envelope", Buffer.from('{"error":{"code":"unavailable","message":"m"}}')],
    ["well-formed legacy response", Buffer.from(JSON.stringify(versions)), "application/json"],
    ["wrong media type", bytes, "application/octet-stream"], ["media parameters", bytes, `${UEBA_MEDIA_TYPE}; charset=utf-8`],
  ];
  for (const [label, body, type] of notVersions) {
    const failure = await refusal(stubbed(200, body, type).versions(never));
    assert.deepEqual([failure.code, failure.status], [CLIENT_CODE.invalidResponse, 200], label);
  }
  assert.deepEqual(await stubbed(200, bytes).versions(never), versions);
});

test("the client does not round, wrap or replace invalid fields before sending a request", async () => {
  let sent = 0;
  const client = httpSessionClient({ origin: "http://blabber.example", token: "unused", fetch: async () => { sent++; throw new Error("unexpected call"); } });
  const request = new HistoryRequest("room", undefined, undefined, 20, false);
  for (const invalid of [request.with({ limit: 1.5 }), request.with({ after: 4_294_967_297 }), request.with({ room: "\ud800" }),
    request.with({ limit: "20" as unknown as number }), request.with({ othersDirect: "false" as unknown as boolean })]) {
    const failure = await refusal(client.history(invalid, never));
    assert.deepEqual([failure.code, failure.status], [FAILURE_CODE.invalid, null]);
  }
  assert.equal(sent, 0);
});

test("the shared shapes' enum values and failure codes are the model's, as generated and as this suite names them", () => {
  assert.deepEqual(ENUM_VALUES, {
    ParticipantKind: ParticipantKind_values, Presence: Presence_values, Activity: Activity_values, Accept: Accept_values, MessageKind: MessageKind_values,
    SystemEvent: SystemEvent_values, Outlook: Outlook_values, SearchMode: SearchMode_values,
  });
  assert.deepEqual([...FAILURE_CODES].sort(), Object.values(FAILURE_CODE).sort());
});
