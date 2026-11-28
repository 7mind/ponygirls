/**
 * The shell (U15-02, U15-01): every identity read belongs to the transition that started it; a late answer of an earlier
 * read applies nothing; a credential that ended shows the signed-out state at once and the shell then finds out who is
 * signed in; a page the server refuses shows that state.
 */
import assert from "node:assert/strict";
import { test } from "node:test";
import { Shell, type ShellState } from "../src/shell.ts";
import { WORKSPACE_TIMING } from "../src/workspace.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { browserFetch, Gate, openWorld, RecordingApi, until, type Changes, type Person, type World } from "./support.ts";

interface Opened { shell: Shell; gate: Gate; api: RecordingApi; signedOut: number[]; changes: Changes }

/** A shell over the person's browser, its requests passing a gate; the workspace's own changes count as the shell's. */
function open(world: World, person: Person, live: boolean): Opened {
  const gate = new Gate();
  const api = new RecordingApi(browserFetch(person.cookie, world.bridge.origin, gate.before), world.bridge.origin);
  const signedOut: number[] = [];
  const shell = new Shell({ api, clock: world.page, live: live ? world.live(person) : null, timing: WORKSPACE_TIMING,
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
  return { shell, gate, api, signedOut, changes };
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
      timing: WORKSPACE_TIMING, signedOut: () => undefined, reconnected: () => undefined });
    failing.identify();
    await until(failing, () => failing.snapshot().kind === "unreachable", "unreachable");
    world.service.signOut(alice.cookie.value);
    const signedOut = open(world, alice, false);
    signedOut.shell.identify();
    await until(signedOut.changes, () => kind(signedOut) === "signed-out", "signed out");
    assert.equal(signedOut.signedOut.length, 0, "nothing to tear down at load");
  } finally { await world.close(); }
});
