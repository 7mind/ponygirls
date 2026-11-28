/**
 * The shell (U15-02, U15-01): every identity read belongs to the transition that started it; a late answer of an earlier
 * read applies nothing; a credential that ended shows the signed-out state at once and the shell then finds out who is
 * signed in; a page the server refuses shows that state.
 */
import assert from "node:assert/strict";
import { test } from "node:test";
import type { IdentityNotice } from "../src/notices.ts";
import { Shell, SHELL_TIMING, type ShellState } from "../src/shell.ts";
import { WORKSPACE_TIMING } from "../src/workspace.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { browserFetch, Gate, openWorld, RecordingApi, until, type Changes, type Person, type World } from "./support.ts";

interface Opened { shell: Shell; gate: Gate; api: RecordingApi; signedOut: number[]; identified: IdentityNotice[]; changes: Changes; failing: { network: boolean } }

/** A shell over the person's browser, its requests passing a gate; the workspace's own changes count as the shell's. */
function open(world: World, person: Person, live: boolean): Opened {
  const gate = new Gate();
  // `failing.network`: the requests fail as on a network that is down.
  const failing = { network: false };
  const api = new RecordingApi(browserFetch(person.cookie, world.bridge.origin, async (body, path) => {
    if (failing.network) throw new TypeError("network down");
    await gate.before(body, path);
  }), world.bridge.origin);
  const signedOut: number[] = [];
  const identified: IdentityNotice[] = [];
  const shell = new Shell({ api, clock: world.page, live: live ? world.live(person) : null, identity: SHELL_TIMING, identified: (notice) => identified.push(notice), timing: WORKSPACE_TIMING,
    signedOut: () => signedOut.push(world.page.now()), reconnected: () => undefined });
  const changes: Changes = {
    subscribe(listener) {
      let inner: (() => void) | null = null;
      const follow = () => { inner?.(); const state = shell.snapshot(); inner = state.kind === "signed-in" ? state.workspace.subscribe(listener) : null; };
      follow();
      const outer = shell.subscribe(() => { follow(); listener(); });
      return () => { outer(); inner?.(); };
    },
  };
  return { shell, gate, api, signedOut, identified, changes, failing };
}

const kind = (opened: Opened): ShellState["kind"] => opened.shell.snapshot().kind;
const account = (opened: Opened): string | null => { const state = opened.shell.snapshot(); return state.kind === "signed-in" ? state.workspace.snapshot().identity.userId : null; };

test("a late 401 of an earlier read does not end a newer workspace; its request is aborted", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    const opened = open(world, alice, false);
    opened.shell.identify();
    await until(opened.changes, () => account(opened) === "alice", "alice's workspace");
    const workspace = (opened.shell.snapshot() as { workspace: unknown }).workspace;
    opened.gate.hold("/api/v1/whoami");
    opened.shell.identify();
    await opened.gate.arrived("/api/v1/whoami");
    const late = opened.api.calls.at(-1)!;
    opened.gate.release("/api/v1/whoami");
    opened.shell.identify();
    await until(opened.changes, () => opened.api.calls.filter((call) => call.name === "whoami").length === 3, "the newer read");
    await late.settled;
    await opened.api.calls.at(-1)!.settled;
    assert.equal(account(opened), "alice");
    assert.equal((opened.shell.snapshot() as { workspace: unknown }).workspace, workspace, "the same workspace goes on");
    opened.shell.dispose();
  } finally { await world.close(); }
});

test("a late success of a read started before a sign-out starts no workspace after it", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    const opened = open(world, alice, true);
    opened.shell.identify();
    await until(opened.changes, () => account(opened) === "alice" && (opened.shell.snapshot() as { workspace: { snapshot(): { live: { kind: string } } } }).workspace.snapshot().live.kind === "live", "alice live");
    opened.gate.hold("/api/v1/whoami");
    opened.shell.identify();
    await opened.gate.arrived("/api/v1/whoami");
    const late = opened.api.calls.at(-1)!;
    world.service.signOut(alice.cookie.value);
    await until(opened.changes, () => kind(opened) === "signed-out", "signed out at once");
    assert.equal(opened.signedOut.length, 1, "the account module is told");
    opened.gate.release("/api/v1/whoami");
    await late.settled;
    await opened.api.calls.at(-1)!.settled;
    assert.equal(kind(opened), "signed-out", "no workspace from the late answer");
    opened.shell.dispose();
  } finally { await world.close(); }
});

test("after a credential ended: another account signed in is that account's workspace with the notice; the same account a fresh one", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    await world.join(alice, "room-of-alice");
    const opened = open(world, alice, true);
    opened.shell.identify();
    await until(opened.changes, () => account(opened) === "alice" && (opened.shell.snapshot() as { workspace: { snapshot(): { live: { kind: string } } } }).workspace.snapshot().live.kind === "live", "alice live");
    const first = (opened.shell.snapshot() as { workspace: unknown }).workspace;
    alice.cookie.value = world.service.signIn("alice", alice.cookie.value);
    await until(opened.changes, () => account(opened) === "alice" && (opened.shell.snapshot() as { workspace: unknown }).workspace !== first, "a fresh workspace of alice");
    assert.equal((opened.shell.snapshot() as { previous: string | null }).previous, null, "no notice for the same account");
    await until(opened.changes, () => (opened.shell.snapshot() as { workspace: { snapshot(): { live: { kind: string } } } }).workspace.snapshot().live.kind === "live", "its socket live");
    alice.cookie.value = world.service.signIn("bob", alice.cookie.value);
    await until(opened.changes, () => account(opened) === "bob", "bob's workspace");
    assert.equal((opened.shell.snapshot() as { previous: string | null }).previous, "alice", "the notice names alice");
    opened.shell.dispose();
  } finally { await world.close(); }
});

test("at load: unreachable without an answer, refused on forbidden, signed out on 401", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    world.service.fault = (operation) => operation === "whoami" ? new BlabberFailure("forbidden", "disallowed origin", 403, null, null) : null;
    const refused = open(world, alice, false);
    refused.shell.identify();
    await until(refused.changes, () => kind(refused) === "refused", "refused");
    world.service.fault = () => null;
    refused.shell.identify();
    await until(refused.changes, () => account(refused) === "alice", "Retry signs in");
    refused.shell.dispose();
    const failing = new Shell({ api: new RecordingApi(() => Promise.reject(new TypeError("connection refused")), world.bridge.origin), clock: world.page, live: null,
      identity: SHELL_TIMING, identified: () => undefined, timing: WORKSPACE_TIMING, signedOut: () => undefined, reconnected: () => undefined });
    failing.identify();
    await until(failing, () => failing.snapshot().kind === "unreachable", "unreachable");
    world.service.signOut(alice.cookie.value);
    const signedOut = open(world, alice, false);
    signedOut.shell.identify();
    await until(signedOut.changes, () => kind(signedOut) === "signed-out", "signed out");
    assert.equal(signedOut.signedOut.length, 0, "nothing to tear down at load");
  } finally { await world.close(); }
});

const whoamis = (opened: Opened): number => opened.api.calls.filter((call) => call.name === "whoami").length;

test("AUTH-05: an identification after a notice that gets no definitive answer is read again (back-off, Retry-After, online, the deadline); nothing old meanwhile", async () => {
  for (const failure of ["unavailable", "rate-limited", "network, then online", "no answer within the deadline"] as const) {
    const world = await openWorld();
    try {
      const alice = world.signIn("alice");
      await world.join(alice, "kept-away");
      const opened = open(world, alice, false);
      opened.shell.identify();
      await until(opened.changes, () => account(opened) === "alice", `alice (${failure})`);
      const retryAfterMs = 30_000;
      if (failure === "unavailable") world.service.fault = (operation) => operation === "whoami" ? new BlabberFailure("unavailable", "service unavailable", 503, null, null) : null;
      if (failure === "rate-limited") world.service.fault = (operation) => operation === "whoami" ? new BlabberFailure("rate-limited", "too many requests", 429, retryAfterMs, null) : null;
      if (failure === "network, then online") opened.failing.network = true;
      if (failure === "no answer within the deadline") opened.gate.hold("/api/v1/whoami");
      const before = whoamis(opened);
      opened.shell.noticed({ kind: "signed-out" });
      if (failure === "no answer within the deadline") {
        await opened.gate.arrived("/api/v1/whoami");
        await world.page.advance(SHELL_TIMING.deadlineMs);
        opened.gate.release("/api/v1/whoami");
      }
      await until(opened.changes, () => kind(opened) === "unreachable", `no definitive answer: neither signed in nor signed out (${failure})`);
      await opened.api.calls.at(-1)!.settled;
      assert.equal(whoamis(opened), before + 1, `one read so far (${failure})`);
      world.service.fault = () => null;
      opened.failing.network = false;
      if (failure === "rate-limited") {
        // Not before the server's Retry-After, though the back-off would be shorter.
        await world.page.advance(retryAfterMs - 1);
        assert.equal(whoamis(opened), before + 1, "no read before Retry-After");
        await world.page.advance(1);
      } else if (failure === "network, then online") opened.shell.online();
      else await world.page.advance(SHELL_TIMING.firstRetryMs);
      await until(opened.changes, () => account(opened) === "alice", `recovered without a reload (${failure})`);
      assert.equal(opened.signedOut.length, 0, `never shown signed out (${failure})`);
      opened.shell.dispose();
    } finally { world.service.fault = () => null; await world.close(); }
  }
});

test("AUTH-04: the first definitive identification after the load is announced once; an identification a notice caused never is", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    const opened = open(world, alice, false);
    opened.shell.identify();
    await until(opened.changes, () => account(opened) === "alice", "alice");
    assert.equal(opened.identified.length, 1, "announced after the first identification");
    const identity = (opened.shell.snapshot() as { workspace: { snapshot(): { identity: { tokenId: string } } } }).workspace.snapshot().identity;
    assert.deepEqual(opened.identified[0], { kind: "identity", userId: "alice", tokenId: identity.tokenId }, "P9: the user id and the credential's id, nothing else (no secret, no name, no role)");
    opened.shell.noticed({ kind: "signed-out" });
    await until(opened.changes, () => account(opened) === "alice", "alice again");
    opened.shell.identify();
    await opened.api.calls.at(-1)!.settled;
    assert.equal(opened.identified.length, 1, "not again");
    // A page whose first identification a notice caused announces nothing.
    const other = open(world, alice, false);
    other.shell.noticed({ kind: "signed-out" });
    await until(other.changes, () => account(other) === "alice", "the other page");
    assert.equal(other.identified.length, 0, "a notice's identification is never announced");
    // A first read without an answer is not definitive; the retry that answers is announced.
    const third = open(world, alice, false);
    third.failing.network = true;
    third.shell.identify();
    await until(third.changes, () => kind(third) === "unreachable", "unreachable");
    assert.equal(third.identified.length, 0, "no answer, no announcement");
    third.failing.network = false;
    third.shell.online();
    await until(third.changes, () => account(third) === "alice", "the third page");
    assert.equal(third.identified.length, 1, "announced on the definitive answer");
    for (const page of [opened, other, third]) page.shell.dispose();
  } finally { await world.close(); }
});

test("at load: an identity answer of the wrong shape is the server's error, not an unreachable server; it is read again", async () => {
  const world = await openWorld();
  try {
    const alice = world.signIn("alice");
    let askew = true;
    const api = new RecordingApi(async (input, init) => {
      const response = await browserFetch(alice.cookie, world.bridge.origin)(input, init);
      return askew ? new Response(JSON.stringify({ userId: 7 }), { status: 200, headers: { "Content-Type": "application/json" } }) : response;
    }, world.bridge.origin);
    const shell = new Shell({ api, clock: world.page, live: null, identity: SHELL_TIMING, identified: () => undefined, timing: WORKSPACE_TIMING, signedOut: () => undefined, reconnected: () => undefined });
    shell.identify();
    await until(shell, () => shell.snapshot().kind !== "booting", "an answer");
    assert.equal(shell.snapshot().kind, "server-error", "the server answered, with something that is not the contract's");
    askew = false;
    await world.page.advance(SHELL_TIMING.firstRetryMs);
    await until(shell, () => shell.snapshot().kind === "signed-in", "read again after the back-off");
    shell.dispose();
  } finally { await world.close(); }
});
