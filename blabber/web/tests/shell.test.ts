/**
 * The shell (U15-02, U15-01): every identity read belongs to the transition that started it; a late answer of an earlier
 * read applies nothing; a credential that ended shows the signed-out state at once and the shell then finds out who is
 * signed in; a page the server refuses shows that state.
 */
import assert from "node:assert/strict";
import { test } from "node:test";
import type { IdentityNotice } from "../src/notices.ts";
import { ApiFailure, FAILURE_CODE } from "../src/api.ts";
import { Shell, SHELL_TIMING, type ShellState } from "../src/shell.ts";
import { WORKSPACE_TIMING, type Workspace } from "../src/workspace.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { browserFetch, Gate, heedlessFetch, NO_OWN_OPERATION, openWorld, OwnSwitch, RecordingApi, until, type Changes, type Person, type World } from "./support.ts";

interface Opened { shell: Shell; gate: Gate; api: RecordingApi; signedOut: number[]; identified: IdentityNotice[]; changes: Changes; failing: { network: boolean }; aborts: { ignored: boolean }; own: OwnSwitch }

/** A shell over the person's browser, its requests passing a gate; the workspace's own changes count as the shell's. */
function open(world: World, person: Person, live: boolean): Opened {
  const gate = new Gate();
  // `failing.network`: the requests fail as on a network that is down.
  const failing = { network: false };
  const browser = browserFetch(person.cookie, world.bridge.origin, async (body, path) => {
    if (failing.network) throw new TypeError("network down");
    await gate.before(body, path);
  }, gate.after);
  // `aborts.ignored`: the requests sent from now on are answered even when the page aborted them (`heedlessFetch`).
  const aborts = { ignored: false };
  const heedless = heedlessFetch(person.cookie, world.bridge.origin, gate);
  const api = new RecordingApi((input, init) => aborts.ignored ? heedless(input, init) : browser(input, init), world.bridge.origin);
  const signedOut: number[] = [];
  const identified: IdentityNotice[] = [];
  const own = new OwnSwitch();
  const shell = new Shell({ api, clock: world.page, live: live ? world.live(person) : null, identity: SHELL_TIMING, identified: (notice) => identified.push(notice), timing: WORKSPACE_TIMING,
    signedOut: () => signedOut.push(world.page.now()), reconnected: () => undefined, own });
  const changes: Changes = {
    subscribe(listener) {
      let inner: (() => void) | null = null;
      const follow = () => { inner?.(); const state = shell.snapshot(); inner = state.kind === "signed-in" ? state.workspace.subscribe(listener) : null; };
      follow();
      const outer = shell.subscribe(() => { follow(); listener(); });
      return () => { outer(); inner?.(); };
    },
  };
  return { shell, gate, api, signedOut, identified, changes, failing, aborts, own };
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
      identity: SHELL_TIMING, identified: () => undefined, timing: WORKSPACE_TIMING, signedOut: () => undefined, reconnected: () => undefined, own: NO_OWN_OPERATION });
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
    const shell = new Shell({ api, clock: world.page, live: null, identity: SHELL_TIMING, identified: () => undefined, timing: WORKSPACE_TIMING, signedOut: () => undefined, reconnected: () => undefined, own: NO_OWN_OPERATION });
    shell.identify();
    await until(shell, () => shell.snapshot().kind !== "booting", "an answer");
    assert.equal(shell.snapshot().kind, "server-error", "the server answered, with something that is not the contract's");
    askew = false;
    await world.page.advance(SHELL_TIMING.firstRetryMs);
    await until(shell, () => shell.snapshot().kind === "signed-in", "read again after the back-off");
    shell.dispose();
  } finally { await world.close(); }
});

// ── C3: the person's own session change (a password change, a link redeemed in the signed-in outlet) ─────────────

const workspaceOf = (opened: Opened): Workspace | null => {
  const state = opened.shell.snapshot();
  return state.kind === "signed-in" || state.kind === "held" ? state.workspace : null;
};

/** alice's page, its room list read and, with `live`, its socket live. */
async function signedInAlice(world: World, live: boolean): Promise<{ alice: Person; opened: Opened; first: Workspace }> {
  const alice = world.signIn("alice");
  await world.join(alice, "room-of-alice");
  const opened = open(world, alice, live);
  opened.shell.identify();
  await until(opened.changes, () => account(opened) === "alice" && workspaceOf(opened)!.snapshot().rooms.value !== null
    && (!live || workspaceOf(opened)!.snapshot().live.kind === "live"), "alice's workspace");
  return { alice, opened, first: workspaceOf(opened)! };
}

const tokenOf = (opened: Opened): string => workspaceOf(opened)!.snapshot().identity.tokenId;

for (const trigger of ["the socket's 4401", "a 401 to a workspace read", "a 401 to the identity read"] as const) {
  test(`C3: the credential ends (${trigger}) while an own operation is in flight: held, its data cleared, nothing concluded, read or applied; once it settled, one identification, announced`, async () => {
    const world = await openWorld();
    try {
      const { alice, opened, first } = await signedInAlice(world, trigger === "the socket's 4401");
      await opened.own.start();
      // The server ended the old session; the answer with the new cookie has not arrived.
      const fresh = world.service.signIn("alice", alice.cookie.value);
      if (trigger === "a 401 to a workspace read") first.retryRooms();
      if (trigger === "a 401 to the identity read") opened.shell.identify();
      await until(opened.changes, () => kind(opened) !== "signed-in", "the workspace's end");
      assert.equal(kind(opened), "held", "held: the account outlet stays, nothing is concluded");
      assert.equal(workspaceOf(opened), first, "the outlet of the ended workspace");
      assert.equal(first.snapshot().rooms.value, null, "nothing of the ended workspace is kept");
      assert.equal(opened.signedOut.length, 0, "the account module is not told of a sign-out");
      const calls = opened.api.calls.length;
      opened.shell.noticed({ kind: "signed-out" });
      opened.shell.moduleChanged();
      opened.shell.online();
      first.retryRooms();
      assert.equal(kind(opened), "held", "a notice and the module's event wait");
      assert.equal(opened.api.calls.length, calls, "nothing is read while held");
      alice.cookie.value = fresh;
      await opened.own.settle();
      await until(opened.changes, () => account(opened) === "alice", "alice's workspace of the new credential");
      assert.notEqual(workspaceOf(opened), first, "a new workspace");
      assert.equal(opened.api.calls.slice(calls).filter((call) => call.name === "whoami").length, 1, "one identification after the settlement");
      assert.deepEqual(opened.identified.at(-1), { kind: "identity", userId: "alice", tokenId: tokenOf(opened) }, "announced to the other tabs");
      assert.equal(opened.signedOut.length, 0, "never signed out");
      opened.shell.dispose();
    } finally { await world.close(); }
  });
}

test("C3: an own operation that settled before any sign of the session's end is followed by one identification, announced; a refused one too", async () => {
  const world = await openWorld();
  try {
    const { alice, opened, first } = await signedInAlice(world, true);
    const before = whoamis(opened);
    const announced = opened.identified.length;
    const token = tokenOf(opened);
    // Refused: nothing changed on the server.
    await opened.own.start();
    await opened.own.settle();
    await until(opened.changes, () => whoamis(opened) === before + 1, "the identification after the refused operation");
    await opened.api.calls.at(-1)!.settled;
    assert.equal(workspaceOf(opened), first, "the same workspace");
    assert.deepEqual(opened.identified.slice(announced), [{ kind: "identity", userId: "alice", tokenId: token }], "announced: the same credential");
    // Done, the answer first: the browser holds the new cookie, the old session has not ended yet.
    await opened.own.start();
    alice.cookie.value = world.service.signIn("alice", undefined);
    await opened.own.settle();
    await until(opened.changes, () => account(opened) === "alice" && tokenOf(opened) !== token, "the new credential");
    assert.equal(whoamis(opened), before + 2, "one identification after each operation");
    assert.deepEqual(opened.identified.at(-1), { kind: "identity", userId: "alice", tokenId: tokenOf(opened) }, "announced: the new credential");
    assert.equal(opened.signedOut.length, 0, "never signed out");
    opened.shell.dispose();
  } finally { await world.close(); }
});

test("C3: notices wait while an own operation is in flight; after it settled, a notice during the identification reads again and the newest read decides", async () => {
  const world = await openWorld();
  try {
    const { alice, opened, first } = await signedInAlice(world, true);
    await opened.own.start();
    const calls = opened.api.calls.length;
    const reads = whoamis(opened);
    // A notice of the same account is remembered.
    opened.shell.noticed({ kind: "identity", userId: "alice", tokenId: "a credential of another tab" });
    assert.equal(kind(opened), "signed-in", "nothing concluded");
    assert.ok(first.snapshot().rooms.value !== null, "nothing cleared");
    assert.equal(opened.api.calls.length, calls, "nothing read");
    // A notice that ends the actor clears the workspace at once and holds; the identification waits.
    opened.shell.noticed({ kind: "signed-out" });
    assert.equal(kind(opened), "held", "held at the notice");
    assert.equal(first.snapshot().rooms.value, null, "cleared at once");
    assert.equal(opened.api.calls.length, calls, "nothing read");
    // The session ends before the answer, which never comes: the module's own deadline settles the operation.
    world.service.signOut(alice.cookie.value);
    // From here on an answer is handed over even when its read was aborted: only the shell's own check keeps it out.
    opened.aborts.ignored = true;
    opened.gate.holdAnswers("/api/v1/whoami");
    await opened.own.settle();
    await opened.gate.arrived("/api/v1/whoami");
    assert.equal(kind(opened), "booting", "the ordinary identifying state");
    assert.equal(whoamis(opened), reads + 1, "one read for the settlement and the notices that waited");
    // Its answer (401) is on its way when another tab signs in and tells it.
    const stale = opened.api.calls.at(-1)!;
    alice.cookie.value = world.service.signIn("alice", undefined);
    opened.gate.passAnswers("/api/v1/whoami");
    opened.shell.noticed({ kind: "identity", userId: "alice", tokenId: "the other tab's credential" });
    await until(opened.changes, () => account(opened) === "alice", "alice, by the newer read");
    assert.deepEqual(opened.identified.at(-1), { kind: "identity", userId: "alice", tokenId: tokenOf(opened) }, "the settlement's identification is announced");
    const current = workspaceOf(opened);
    const announced = opened.identified.length;
    opened.gate.releaseAnswers("/api/v1/whoami");
    const delivered = await stale.failure;
    assert.ok(delivered instanceof ApiFailure && delivered.code === FAILURE_CODE.unauthorized, "the old read's 401 was handed over to the shell despite its abort");
    assert.equal(account(opened), "alice", "the stale 401 applies nothing");
    assert.equal(workspaceOf(opened), current, "the same workspace");
    assert.equal(opened.identified.length, announced, "nothing announced for it");
    assert.equal(opened.signedOut.length, 0, "never signed out");
    opened.shell.dispose();
  } finally { await world.close(); }
});

test("C3: a workspace read's 401 for the old cookie, delivered after the answer installed the new cookie and the settlement's read started: the identity is read again; signed in on the new credential, announced", async () => {
  const world = await openWorld();
  try {
    const { alice, opened, first } = await signedInAlice(world, false);
    const token = tokenOf(opened);
    await opened.own.start();
    // The server ended the old session; a list read with the old cookie gets its 401, which is on its way.
    const fresh = world.service.signIn("alice", alice.cookie.value);
    opened.gate.holdAnswers("/api/v1/rooms");
    first.retryRooms();
    await opened.gate.arrived("/api/v1/rooms");
    // The answer with the new cookie arrived; the operation settled and its identification started.
    alice.cookie.value = fresh;
    opened.gate.hold("/api/v1/whoami");
    await opened.own.settle();
    await opened.gate.arrived("/api/v1/whoami");
    assert.equal(kind(opened), "signed-in", "no sign of the end before the settlement");
    const announced = opened.identified.length;
    opened.gate.releaseAnswers("/api/v1/rooms");
    await until(opened.changes, () => kind(opened) !== "signed-in", "the workspace's end");
    assert.equal(first.snapshot().rooms.value, null, "nothing of the ended workspace is kept");
    opened.gate.release("/api/v1/whoami");
    await until(opened.changes, () => account(opened) === "alice", "alice's workspace of the new credential");
    assert.notEqual(tokenOf(opened), token, "the new credential");
    assert.deepEqual(opened.identified.slice(announced), [{ kind: "identity", userId: "alice", tokenId: tokenOf(opened) }], "the other tabs are told the new credential");
    opened.shell.dispose();
  } finally { await world.close(); }
});

test("C3: another tab's notice of another account while an own operation is in flight: the workspace is cleared at once and held; the identification waits for the settlement; nothing of the first account later", async () => {
  const world = await openWorld();
  try {
    const { alice, opened, first } = await signedInAlice(world, false);
    await opened.own.start();
    // Another tab of the same browser signed in as bob: the browser's cookie is bob's; no socket tells this page.
    alice.cookie.value = world.service.signIn("bob", alice.cookie.value);
    const calls = opened.api.calls.length;
    const seen: Array<string | null> = [];
    opened.changes.subscribe(() => { seen.push(account(opened)); });
    opened.shell.noticed({ kind: "identity", userId: "bob", tokenId: "bob's credential in the other tab" });
    assert.equal(kind(opened), "held", "held at the notice");
    assert.equal(first.snapshot().rooms.value, null, "nothing of alice's workspace at the notice");
    assert.equal(opened.api.calls.length, calls, "nothing read while the operation is in flight");
    // The operation settles without changing the cookie; its identification is held on its way.
    opened.gate.holdAnswers("/api/v1/whoami");
    await opened.own.settle();
    await opened.gate.arrived("/api/v1/whoami");
    assert.equal(kind(opened), "booting", "the ordinary identifying state, nothing of alice's");
    opened.gate.releaseAnswers("/api/v1/whoami");
    await until(opened.changes, () => account(opened) === "bob", "bob's workspace");
    assert.ok(!seen.includes("alice"), "alice's workspace never came back");
    assert.equal(opened.signedOut.length, 0, "the account module is not told of a sign-out");
    opened.shell.dispose();
  } finally { await world.close(); }
});

test("C3: the first identification's announcement survives a read that supersedes it: a second tab's delayed first 401 and its notice, after a link's reload", async () => {
  const world = await openWorld();
  try {
    const browser = world.signIn("alice");
    // The second tab opened after the old session ended; its first read's 401 is on its way.
    world.service.signOut(browser.cookie.value);
    const second = open(world, browser, false);
    second.gate.holdAnswers("/api/v1/whoami");
    second.shell.identify();
    await second.gate.arrived("/api/v1/whoami");
    // The redeeming tab reloaded with the cookie of the session the link started (bob's reset link); its first read.
    browser.cookie.value = world.service.signIn("bob", undefined);
    const redeeming = open(world, browser, false);
    redeeming.gate.holdAnswers("/api/v1/whoami");
    redeeming.shell.identify();
    await redeeming.gate.arrived("/api/v1/whoami");
    second.gate.releaseAnswers("/api/v1/whoami");
    await until(second.changes, () => kind(second) === "signed-out", "the second tab's 401");
    assert.deepEqual(second.identified, [{ kind: "signed-out" }], "the second tab announces signed out");
    redeeming.shell.noticed({ kind: "signed-out" });
    await redeeming.gate.arrivedAll("/api/v1/whoami", 2);
    redeeming.gate.releaseAnswers("/api/v1/whoami");
    await until(redeeming.changes, () => account(redeeming) === "bob", "the redeeming tab signed in");
    assert.deepEqual(redeeming.identified, [{ kind: "identity", userId: "bob", tokenId: tokenOf(redeeming) }], "the redeeming tab announces its identity");
    second.shell.noticed(redeeming.identified[0]!);
    await until(second.changes, () => account(second) === "bob", "the second tab signed in");
    for (const page of [second, redeeming]) page.shell.dispose();
  } finally { await world.close(); }
});

// ── C5: the identity read honours the server's Retry-After ───────────────────────────────────────────────────

type Trigger = "Retry" | "online" | "a rooms frame" | "a notice";
const TRIGGERS: readonly Trigger[] = ["Retry", "online", "a rooms frame", "a notice"];

/** Asks for the identity read as `trigger` does; resolves once what it caused besides has been applied. */
async function ask(world: World, alice: Person, opened: Opened, trigger: Trigger): Promise<void> {
  switch (trigger) {
    case "Retry": opened.shell.identify(); return;
    case "online": opened.shell.online(); return;
    case "a rooms frame": {
      const room = `joined-in-the-pause-${opened.api.calls.length}`;
      await world.join(alice, room);
      await until(opened.changes, () => (workspaceOf(opened)?.snapshot().rooms.value ?? []).some((entry) => entry.room.id === room), "the rooms frame's list");
      return;
    }
    case "a notice": opened.shell.noticed({ kind: "identity", userId: "alice", tokenId: "a credential of another tab" }); return;
  }
}

for (const code of ["rate-limited", "unavailable"] as const) {
  for (const triggers of [...TRIGGERS.map((trigger) => [trigger]), TRIGGERS]) {
    test(`C5: after ${code} with Retry-After no identity read before the deadline (${triggers.join(", ")}); one read at the deadline`, async () => {
      const world = await openWorld();
      try {
        const { alice, opened } = await signedInAlice(world, true);
        // Shorter than the heartbeat's interval: moving the page's clock to the deadline sends no ping that awaits a pong.
        const retryAfterMs = 2_000;
        world.service.fault = (operation) => operation === "whoami" ? new BlabberFailure(code, "wait", code === "rate-limited" ? 429 : 503, retryAfterMs, null) : null;
        opened.shell.identify();
        await opened.api.calls.at(-1)!.settled;
        world.service.fault = () => null;
        const before = whoamis(opened);
        for (const trigger of triggers) {
          await ask(world, alice, opened, trigger);
          assert.equal(whoamis(opened), before, `${trigger}: no read before the deadline`);
        }
        await world.page.advance(retryAfterMs - 1);
        assert.equal(whoamis(opened), before, "not a millisecond before the deadline");
        await world.page.advance(1);
        assert.equal(whoamis(opened), before + 1, "one read at the deadline");
        await opened.api.calls.filter((call) => call.name === "whoami").at(-1)!.settled;
        await until(opened.changes, () => account(opened) === "alice", "alice");
        assert.equal(whoamis(opened), before + 1, "only one");
        opened.shell.dispose();
      } finally { world.service.fault = () => null; await world.close(); }
    });
  }
}

test("C5: a workspace read's 401 during the Retry-After pause, after a trigger asked: exactly one identity read, at the deadline", async () => {
  const world = await openWorld();
  try {
    const { alice, opened, first } = await signedInAlice(world, false);
    const retryAfterMs = 2_000;
    world.service.fault = (operation) => operation === "whoami" ? new BlabberFailure("rate-limited", "wait", 429, retryAfterMs, null) : null;
    opened.shell.identify();
    await opened.api.calls.at(-1)!.settled;
    world.service.fault = () => null;
    const before = whoamis(opened);
    opened.shell.identify();
    world.service.signOut(alice.cookie.value);
    first.retryRooms();
    await until(opened.changes, () => kind(opened) === "signed-out", "the workspace's end");
    assert.equal(whoamis(opened), before, "no read before the deadline");
    await world.page.advance(retryAfterMs - 1);
    assert.equal(whoamis(opened), before, "not a millisecond before the deadline");
    await world.page.advance(1);
    assert.equal(whoamis(opened), before + 1, "one read at the deadline");
    await opened.api.calls.filter((call) => call.name === "whoami").at(-1)!.settled;
    assert.equal(kind(opened), "signed-out", "signed out by the identity read's answer");
    assert.equal(whoamis(opened), before + 1, "only one");
    opened.shell.dispose();
  } finally { world.service.fault = () => null; await world.close(); }
});
