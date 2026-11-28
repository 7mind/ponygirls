/**
 * The findings of the second review of U16 (review-u16-round2.md) under P1 and P3 as amended and P9: rooms remembered
 * across read epochs, an act with an uncertain attempt never returning to the composer by itself, composer revisions,
 * the notice between tabs, the fence after Leave, a Join's lifetime, paced read marks. On the controlled clocks with held
 * requests; what was sent and stored is read from the service. No failure prints a message's text.
 */
import assert from "node:assert/strict";
import { isDeepStrictEqual } from "node:util";
import { test } from "node:test";
import { PostRequest } from "@ponygirls/blabber-api/blabber/api/PostRequest.js";
import { Api } from "../src/api.ts";
import { Shell, SHELL_TIMING } from "../src/shell.ts";
import { WORKSPACE_TIMING, type Workspace } from "../src/workspace.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { browserFetch, Gate, NO_OWN_OPERATION, openWorld, RecordingApi, until, type Changes, type Person, type World } from "./support.ts";
import { enter, JOIN, open, outgoing, part, puller, SAY, says, states, stored } from "./participating.ts";

function same(actual: unknown, expected: unknown, what: string): void { assert.ok(isDeepStrictEqual(actual, expected), what); }
const signal = () => new AbortController().signal;
const ROOMS = "/api/v1/rooms", READ_MARK = "/api/v1/read-mark";
const DAY_MS = 86_400_000;

/** The person's browser through a gate, losing the answers of `lose.path` while `lose.when()` (the service acted). */
function through(world: World, person: Person, gate: Gate, lose: { when: () => boolean }): Api {
  const inner = browserFetch(person.cookie, world.bridge.origin, gate.before, gate.after);
  return new Api(async (input, init) => {
    const response = await inner(input, init);
    if (new URL(String(input)).pathname === SAY && lose.when()) throw new TypeError("the connection was reset");
    return response;
  }, world.bridge.origin);
}
const chats = async (world: World, reader: string, room: string) => (await stored(world, reader, room)).filter((message) => message.kind === "Chat");

test("U16-01: a room this actor had access to under an earlier read epoch, absent from a fresh room list, takes its acts with it", async () => {
  const world = await openWorld();
  try {
    const operator = world.signIn("operator");
    await world.join(operator, "gone-room");
    await world.join(operator, "home");
    const gate = new Gate();
    const lose = { when: () => true };
    const opened = await open(world, operator, through(world, operator, gate, lose));
    await enter(opened, "gone-room");
    opened.workspace.setDraft("gone-room", "into a room that goes");
    opened.workspace.send("gone-room");
    await until(opened.changes, () => states(opened, "gone-room")[0] === "uncertain", "not confirmed");
    lose.when = () => false;
    same(await opened.workspace.leave("gone-room"), { kind: "done" }, "left");
    await enter(opened, "home");
    // A demotion: a new read epoch that forgets what it read; its room list is held before it reaches the service.
    gate.hold(ROOMS);
    world.service.changeAccount("operator", "demote");
    opened.workspace.authorize(await operator.api.call("whoami", null, undefined, signal()));
    await gate.arrived(ROOMS);
    // Retention removes the account's last record in the room meanwhile.
    await world.scheduler.advance(31 * DAY_MS);
    gate.release(ROOMS);
    await until(opened.changes, () => opened.workspace.snapshot().rooms.value !== null && !opened.workspace.snapshot().rooms.loading, "the fresh list");
    assert.ok(!opened.workspace.snapshot().rooms.value!.some((entry) => entry.room.id === "gone-room"), "the room is no longer listed");
    same(part(opened, "gone-room"), undefined, "its acts went with it: no old Retry can post into a later room of that id");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("U16-02, P3 as amended: attempt 1 held, attempt 2 refused (recipient-not-active), the recipient back, attempt 1 stored: one sent message, no draft of it", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "two-attempts");
    const agent = await puller(world, "bob", "agent", "two-attempts");
    const gate = new Gate();
    let says_ = 0;
    gate.holdWhere(SAY, () => ++says_ === 1);
    const opened = await open(world, alice, through(world, alice, gate, { when: () => false }));
    await enter(opened, "two-attempts");
    opened.workspace.addRecipient("two-attempts", agent.handle);
    opened.workspace.setDraft("two-attempts", "held before the service");
    opened.workspace.send("two-attempts");
    await gate.arrived(SAY);
    await world.page.advance(WORKSPACE_TIMING.attemptMs);
    same(states(opened, "two-attempts"), ["uncertain"], "Not confirmed at the deadline");
    await agent.detach();
    opened.workspace.retrySend("two-attempts", outgoing(opened, "two-attempts")[0]!.send.requestId);
    await until(opened.changes, () => states(opened, "two-attempts")[0] === "refused", "attempt 2 refused");
    const refused = outgoing(opened, "two-attempts")[0]!.state;
    same([refused.kind === "refused" && refused.refusal.kind, refused.kind === "refused" && refused.retryable, part(opened, "two-attempts")!.draft.text],
      ["recipient-not-active", true, ""], "Not sent with the reason, Retry kept, nothing back in the composer");
    await puller(world, "bob", "agent", "two-attempts");
    gate.release(SAY);
    await until(opened.changes, () => states(opened, "two-attempts")[0] === "sent", "attempt 1's late success settles the card");
    same(part(opened, "two-attempts")!.draft.text, "", "no draft of it");
    same((await chats(world, "alice", "two-attempts")).length, 1, "one message in the service's record");
    same(new Set(says(world, "alice").map((request) => request.requestId)).size, 1, "one request id");
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("U16-03: a refused first send returns only into the composer revision it left: a second send in between keeps it Not sent", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "revisions");
    const gate = new Gate();
    const opened = await open(world, alice, through(world, alice, gate, { when: () => false }));
    await enter(opened, "revisions");
    world.service.fault = (operation) => operation === "say" && says(world, "alice").length === 1 ? new BlabberFailure("conflict", "identical", 409, null, "duplicate-body") : null;
    gate.holdAnswers(SAY);
    opened.workspace.setDraft("revisions", "the first");
    opened.workspace.send("revisions");
    await gate.arrived(SAY);
    opened.workspace.setDraft("revisions", "the second");
    opened.workspace.send("revisions");
    await gate.arrivedAll(SAY, 2);
    world.service.fault = () => null;
    gate.releaseOne(SAY);
    await until(opened.changes, () => states(opened, "revisions")[0] === "refused", "the first refused");
    same(part(opened, "revisions")!.draft.text, "", "not put back: the composer was used for another act");
    gate.releaseAnswers(SAY);
    await until(opened.changes, () => states(opened, "revisions")[1] === "sent", "the second sent");
    opened.workspace.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});

/** A shell of `person`'s tab whose notices the case delivers. */
function shellOf(world: World, person: Person) {
  const api = new RecordingApi(browserFetch(person.cookie, world.bridge.origin), world.bridge.origin);
  const shell = new Shell({ api, clock: world.page, live: null, identity: SHELL_TIMING, identified: () => undefined, timing: WORKSPACE_TIMING, signedOut: () => undefined, reconnected: () => undefined, own: NO_OWN_OPERATION });
  const changes: Changes = {
    subscribe(listener) {
      let inner: (() => void) | null = null;
      const follow = () => { inner?.(); const state = shell.snapshot(); inner = state.kind === "signed-in" ? state.workspace.subscribe(listener) : null; };
      follow();
      const outer = shell.subscribe(() => { follow(); listener(); });
      return () => { outer(); inner?.(); };
    },
  };
  const workspace = (): Workspace | null => { const state = shell.snapshot(); return state.kind === "signed-in" ? state.workspace : null; };
  const whoamis = () => api.calls.filter((call) => call.name === "whoami").length;
  return { shell, api, changes, workspace, whoamis };
}

test("P9: a notice of the same user and credential changes nothing; of the same user with another credential, the acts stay and what was read goes; of another user or signed out, everything goes", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "notices");
    const tab = shellOf(world, alice);
    tab.shell.identify();
    await until(tab.changes, () => tab.workspace()?.snapshot().rooms.value !== null && tab.workspace() !== null, "alice's workspace and list");
    const workspace = tab.workspace()!;
    const own = workspace.snapshot().identity;
    workspace.setDraft("notices", "a draft of alice");
    // The same user and credential: a second tab opened with the same cookie.
    const reads = tab.whoamis();
    tab.shell.noticed({ kind: "identity", userId: "alice", tokenId: own.tokenId });
    same([tab.workspace() === workspace, workspace.snapshot().rooms.value !== null, workspace.snapshot().participation.rooms.get("notices")?.draft.text, tab.whoamis()],
      [true, true, "a draft of alice", reads], "ignored: nothing cleared, nothing read");
    // The same user with another credential: the actor stays; what was read goes and is read again after the identity.
    alice.cookie.value = world.service.signIn("alice", undefined);
    tab.shell.noticed({ kind: "identity", userId: "alice", tokenId: "session-of-another-tab" });
    same([workspace.snapshot().rooms.value, workspace.snapshot().participation.rooms.get("notices")?.draft.text], [null, "a draft of alice"], "data cleared at once, the draft kept");
    await until(tab.changes, () => tab.workspace()?.snapshot().identity.tokenId !== own.tokenId, "the new credential confirmed");
    same([tab.workspace() === workspace, workspace.snapshot().participation.rooms.get("notices")?.draft.text], [true, "a draft of alice"], "the same workspace, the acts kept");
    // Another user: the actor ended: everything goes at once.
    tab.shell.noticed({ kind: "identity", userId: "bob", tokenId: "x" });
    same([tab.workspace(), workspace.snapshot().participation.rooms.size], [null, 0], "discarded synchronously");
    await until(tab.changes, () => tab.workspace() !== null, "identified again");
    tab.workspace()!.setDraft("notices", "again");
    const second = tab.workspace()!;
    tab.shell.noticed({ kind: "signed-out" });
    same([tab.workspace(), second.snapshot().participation.rooms.size], [null, 0], "signed out elsewhere: discarded synchronously");
    tab.shell.dispose();
  } finally { await world.close(); }
});

test("P9.4: a tab without a confirmed identity identifies on any notice", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    world.service.signOut(alice.cookie.value);
    const tab = shellOf(world, alice);
    tab.shell.identify();
    await until(tab.changes, () => tab.shell.snapshot().kind === "signed-out", "signed out");
    alice.cookie.value = world.service.signIn("alice", undefined);
    tab.shell.noticed({ kind: "identity", userId: "alice", tokenId: "anything" });
    await until(tab.changes, () => tab.workspace() !== null, "identified on the notice");
    tab.shell.dispose();
  } finally { await world.close(); }
});

test("U16-06, U16-11: after Leave, neither a held joined list nor a Join's answer lifts the fence: no send, no read mark until a list read started after the leave", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "fence");
    await puller(world, "bob", "talker", "fence");
    const seq = (await world.service.sessionClient(world.service.issueToken("bob")).post(new PostRequest("fence", "pi:bob-talker", [], "a line", undefined, "f-1"), signal())).seq;
    const gate = new Gate();
    const opened = await open(world, alice, through(world, alice, gate, { when: () => false }));
    await enter(opened, "fence");
    // A list read whose answer (joined) is held from before the leave; a join committed before the leave, answered after.
    gate.holdAnswers(ROOMS);
    opened.workspace.retryRooms();
    await gate.arrived(ROOMS);
    gate.holdAnswers(JOIN);
    const joining = opened.workspace.join("fence", "", null);
    await gate.arrived(JOIN);
    same(await opened.workspace.leave("fence"), { kind: "done" }, "left");
    gate.releaseOne(ROOMS);
    gate.releaseAnswers(JOIN);
    same(await joining, { kind: "done" }, "the join answered after the leave");
    opened.workspace.setDraft("fence", "after leaving");
    assert.equal(opened.workspace.send("fence"), false, "no send");
    gate.hold(READ_MARK);
    opened.workspace.displayed("fence", seq);
    same(gate.count(READ_MARK), 0, "no read mark");
    gate.release(READ_MARK);
    same(says(world, "alice").length, 0, "nothing reached the service");
    gate.releaseAnswers(ROOMS);
    opened.workspace.dispose();
  } finally { await world.close(); }
});

test("U16-08: a paced read mark stays wanted for 503 as for 429, and is sent when the pause ends, also when the tab was hidden meanwhile", async () => {
  for (const variant of ["503", "429, hidden meanwhile"] as const) {
    const world = await openWorld();
    try {
      const alice = world.signIn("alice");
      await world.join(alice, "paced-mark");
      await puller(world, "bob", "talker", "paced-mark");
      const client = world.service.sessionClient(world.service.issueToken("bob"));
      const seq = (await client.post(new PostRequest("paced-mark", "pi:bob-talker", [], "a line", undefined, "m-1"), signal())).seq;
      const opened = await open(world, alice);
      await enter(opened, "paced-mark");
      world.service.fault = (operation) => operation !== "readMark" ? null
        : variant === "503" ? new BlabberFailure("unavailable", "outage", 503, 5_000, null) : new BlabberFailure("rate-limited", "too many requests", 429, 5_000, null);
      opened.workspace.displayed("paced-mark", seq);
      await until(opened.changes, () => opened.workspace.snapshot().paced.has("readMark"), `paced (${variant})`);
      world.service.fault = () => null;
      if (variant !== "503") opened.workspace.setVisible(false);
      await world.page.advance(5_000);
      if (variant !== "503") { opened.workspace.setVisible(true); opened.workspace.displayed("paced-mark", seq); }
      await until(opened.changes, () => opened.workspace.snapshot().rooms.value?.find((entry) => entry.room.id === "paced-mark")?.readSeq === seq, `the mark sent after the pause (${variant})`);
      same(world.service.log.filter((call) => call.operation === "readMark").length, 2, `twice in all (${variant})`);
      opened.workspace.dispose();
    } finally { world.service.fault = () => null; await world.close(); }
  }
});
