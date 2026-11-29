import assert from "node:assert/strict";
import test from "node:test";
import { Accept_values } from "@ponygirls/blabber-api/blabber/api/Accept.js";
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

// The client's reading of a response, against a stubbed transport: a body is read through its exact shape before the
// generated decoder, which accepts any object (it casts its members).
const never = new AbortController().signal;
function stubbed(status: number, body: unknown, text: string = JSON.stringify(body)): ReturnType<typeof httpSessionClient> {
  const fetcher: typeof fetch = async () => new Response(text, { status, headers: { "Content-Type": "application/json" } });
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
  const notFailures: [string, unknown][] = [
    ["the account plane's envelope", { error: { code: "unauthorized", message: "authentication required" } }],
    ["a missing code", { message: "no such room", reason: null }],
    ["a message that is no string", { code: "not-found", message: 404, reason: null }],
    ["an unknown code", { code: "teapot", message: "short and stout", reason: null }],
    ["a reason that is no string", { code: "conflict", message: "taken", reason: 7 }],
    ["a missing reason", { code: "conflict", message: "taken" }],
    ["a member the contract does not have", { code: "conflict", message: "taken", reason: null, detail: "x" }],
    ["an array", []],
  ];
  for (const [label, body] of notFailures) {
    const failure = await refusal(stubbed(401, body).whoami(never));
    assert.deepEqual([failure.code, failure.status, failure.reason], [CLIENT_CODE.invalidResponse, 401, null], label);
  }
  const known = await refusal(stubbed(409, { code: "conflict", message: "nick is taken", reason: "nick-taken" }).whoami(never));
  assert.deepEqual([known.code, known.detail, known.status, known.reason], ["conflict", "nick is taken", 409, "nick-taken"]);
  // A reason the client does not know is carried, not refused (R27).
  const unknownReason = await refusal(stubbed(400, { code: "invalid", message: "m", reason: "a-later-word" }).whoami(never));
  assert.deepEqual([unknownReason.code, unknownReason.reason], ["invalid", "a-later-word"]);
  const notJson = await refusal(stubbed(503, null, "<html>busy</html>").whoami(never));
  assert.deepEqual([notJson.code, notJson.status], [CLIENT_CODE.invalidResponse, 503]);
});

test("a success body that is not exactly its route's result is invalid-response", async () => {
  const versions = { current: "0.2.0", minimum: "0.2.0", supported: ["0.2.0"] };
  const notVersions: [string, unknown][] = [["no current", { minimum: "0.2.0", supported: ["0.2.0"] }], ["supported no list", { ...versions, supported: "0.2.0" }],
    ["another member", { ...versions, latest: "0.2.0" }], ["the account plane's envelope", { error: { code: "unavailable", message: "m" } }]];
  for (const [label, body] of notVersions) {
    const failure = await refusal(stubbed(200, body).versions(never));
    assert.deepEqual([failure.code, failure.status], [CLIENT_CODE.invalidResponse, 200], label);
  }
  assert.deepEqual((await stubbed(200, versions).versions(never)).supported, ["0.2.0"]);
});

test("the shared shapes' enum values and failure codes are the model's, as generated and as this suite names them", () => {
  assert.deepEqual(ENUM_VALUES, {
    ParticipantKind: ParticipantKind_values, Presence: Presence_values, Activity: Activity_values, Accept: Accept_values, MessageKind: MessageKind_values,
    SystemEvent: SystemEvent_values, Outlook: Outlook_values, SearchMode: SearchMode_values,
  });
  assert.deepEqual([...FAILURE_CODES].sort(), Object.values(FAILURE_CODE).sort());
});
