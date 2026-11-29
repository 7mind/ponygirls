import assert from "node:assert/strict";
import { test } from "node:test";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity, Activity_values } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { AgentInfo } from "@ponygirls/blabber-api/blabber/api/AgentInfo.js";
import { Participant } from "@ponygirls/blabber-api/blabber/api/Participant.js";
import { ParticipantKind } from "@ponygirls/blabber-api/blabber/api/ParticipantKind.js";
import { Presence } from "@ponygirls/blabber-api/blabber/api/Presence.js";
import { RoomEntry } from "@ponygirls/blabber-api/blabber/api/RoomEntry.js";
import { RoomInfo } from "@ponygirls/blabber-api/blabber/api/RoomInfo.js";
import { ACTIVITY_WORDS, countText, pageTitle, presenceWords, utcTitle } from "../src/words.ts";

const agent = (presence: Presence, lastSeenAt: string | undefined) => new Participant("bob/reviewer", "bob", "reviewer", ParticipantKind.Agent, "",
  new AgentInfo("bob", "host", "claude", "019abf31-0a9e", "model", "high"), "", presence, Activity.Idle, Accept.Room, lastSeenAt, 3);
const person = (presence: Presence) => new Participant("alice/human", "alice", "human", ParticipantKind.Human, "Alice", undefined, "", presence, Activity.Unknown, Accept.Room, undefined, undefined);
const entry = (id: string, joined: boolean, unreadDirect: number | undefined) => new RoomEntry(new RoomInfo(id, "", 30, 1, "alice", "2026-11-27T10:00:00.000Z", undefined, undefined),
  true, joined, 1, 1, 0, 0, undefined, joined ? 0 : undefined, joined ? 0 : undefined, unreadDirect);

test("counts read 999+ from 1000", () => {
  assert.deepEqual([0, 1, 999, 1000, 1001].map(countText), ["0", "1", "999", "999+", "999+"]);
});

test("every activity has the confirmed words (R24, N5)", () => {
  assert.deepEqual(Activity_values.map((value) => ACTIVITY_WORDS[value]), Activity_values.map((value) => ({
    Unknown: "activity not reported", Busy: "busy", Idle: "idle, wakes on a direct message", IdleNoWake: "idle, waking by chat is off",
    IdleBudgetSpent: "idle, wake budget spent", IdleHeld: "held: waits for a prompt in its terminal", BlockedOnUser: "waiting for its user",
  })[value]));
});

test("presence words: a person has the room open, an agent is online; away since a local time; left", () => {
  assert.equal(presenceWords(person(Presence.Online)), "has the room open");
  assert.equal(presenceWords(agent(Presence.Online, undefined)), "online");
  assert.equal(presenceWords(person(Presence.Left)), "left");
  assert.match(presenceWords(agent(Presence.Away, "2026-11-27T14:02:00.000Z")), /^away since \d\d:\d\d$/);
  assert.equal(utcTitle("2026-11-27T14:02:09.000Z"), "2026-11-27 14:02:09 UTC");
});

test("the page title carries the unread direct messages over the joined rooms (choice 14)", () => {
  assert.equal(pageTitle(null, null), "Blabber");
  assert.equal(pageTitle([entry("a", true, 0)], "a"), "a · Blabber");
  assert.equal(pageTitle([entry("a", true, 1), entry("b", false, undefined)], "a"), "(1) a · Blabber");
  assert.equal(pageTitle([entry("a", true, 1000), entry("b", true, 1)], null), "(999+) Blabber");
});
