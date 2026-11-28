/**
 * The authority epoch (U15-R01 to R05, R08): every way the page's caller or what it may show changes, through the real
 * shell and workspace against the in-memory service. The scene: the operator, an administrator and a member of `shared`,
 * reads it with the switch for others' direct messages on; a room only an administrator reads (`admin-only`) is in its
 * list. Answers of the old epoch are held at the gate, each carrying what must not come back: the list with
 * `admin-only`, the roster of `shared`, an older page of others' direct messages. Then a trigger:
 *
 * - nothing of the old epoch is in what a render reads once the trigger took effect (the shell's state and its
 *   workspace's snapshot; the reads of the new epoch are held, so nothing new has replaced it yet), and the workspace it
 *   replaced, if any, holds nothing as the first read of the new one starts;
 * - at no change and no start of a read is anything read with the switch shown while the switch is off;
 * - released, the held answers paint nothing, and the page converges on what the new authority may show.
 *
 * Time stands on both clocks; a case waits for change notices, a gate's arrivals and calls' settlement.
 */
import assert from "node:assert/strict";
import { READING } from "./view-props.ts";
import { test } from "node:test";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { Shell, SHELL_TIMING, type ShellState } from "../src/shell.ts";
import { Timeline } from "../src/Timeline.tsx";
import { WORKSPACE_TIMING, type Workspace, type WorkspaceSnapshot } from "../src/workspace.ts";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { browserFetch, Gate, heedlessFetch, NO_OWN_OPERATION, openWorld, RecordingApi, until, type Changes, type Person, type World } from "./support.ts";

const ROOMS = "/api/v1/rooms", ROSTER = "/api/v1/roster", HISTORY = "/api/v1/history";
const MINUTE_MS = 60_000;
const POSTS_PER_MINUTE = 20;

interface Scene {
  world: World;
  operator: Person;
  gate: Gate;
  api: RecordingApi;
  shell: Shell;
  changes: Changes;
  signedOut: number[];
  /** The operator's workspace of the scene's start, and its credential's id. */
  first: Workspace;
  firstTokenId: string;
}

/** The operator, alice and bob in `shared`: three room messages, then more direct messages between alice and bob than one
 * page holds; `admin-only`, of alice alone. */
async function rooms(world: World): Promise<Person> {
  const operator = world.signIn("operator");
  const alice = world.signIn("alice");
  const bob = world.signIn("bob");
  for (const person of [operator, alice, bob]) await world.join(person, "shared");
  await world.join(alice, "admin-only");
  let said = 0;
  const say = async (body: string, to: string[]) => { if (said > 0 && said % POSTS_PER_MINUTE === 0) await world.scheduler.advance(MINUTE_MS); said++; await world.say(alice, "shared", body, to); };
  for (let index = 0; index < 3; index++) await say(`room words ${index}`, []);
  for (let index = 0; index < WORKSPACE_TIMING.pageSize + 5; index++) await say(`alice to bob ${index}`, ["bob/human"]);
  return operator;
}

const signedIn = (state: ShellState): Workspace | null => state.kind === "signed-in" ? state.workspace : null;
const shown = (scene: Scene): WorkspaceSnapshot | null => signedIn(scene.shell.snapshot())?.snapshot() ?? null;
const privileged = (snapshot: WorkspaceSnapshot | null): number => (snapshot?.room?.timeline.messages ?? []).filter((message) => message.body.startsWith("alice to bob")).length;
const ordinary = (snapshot: WorkspaceSnapshot | null): number => (snapshot?.room?.timeline.messages ?? []).filter((message) => message.body.startsWith("room words")).length;
const listsAdminOnly = (snapshot: WorkspaceSnapshot | null): boolean => (snapshot?.rooms.value ?? []).some((entry) => entry.room.id === "admin-only");

/** `heedless`: the page's transport ignores aborts (`heedlessFetch`). */
/** The shell's change notices and those of whichever workspace it holds. */
function follows(shell: Shell): Changes {
  return {
    subscribe(listener) {
      let inner: (() => void) | null = null;
      const follow = () => { inner?.(); inner = signedIn(shell.snapshot())?.subscribe(listener) ?? null; };
      follow();
      const outer = shell.subscribe(() => { follow(); listener(); });
      return () => { outer(); inner?.(); };
    },
  };
}

async function open(live: boolean, heedless: boolean): Promise<Scene> {
  const world = await openWorld();
  const operator = await rooms(world);
  const gate = new Gate();
  const transport = heedless ? heedlessFetch(operator.cookie, world.bridge.origin, gate) : browserFetch(operator.cookie, world.bridge.origin, gate.before, gate.after);
  const api = new RecordingApi(transport, world.bridge.origin);
  const signedOut: number[] = [];
  const shell = new Shell({ api, clock: world.page, live: live ? world.live(operator) : null, identity: SHELL_TIMING, identified: () => undefined, timing: WORKSPACE_TIMING,
    signedOut: () => signedOut.push(world.page.now()), reconnected: () => undefined, own: NO_OWN_OPERATION });
  const changes = follows(shell);
  shell.identify();
  const partial = { world, operator, gate, api, shell, changes, signedOut };
  await until(changes, () => shown(partial as Scene)?.identity.userId === "operator" && (!live || shown(partial as Scene)?.live.kind === "live"), "the operator's workspace");
  const first = signedIn(shell.snapshot())!;
  first.openRoom("shared", null);
  first.setOthersDirect(true);
  await until(changes, () => {
    const snapshot = first.snapshot();
    return privileged(snapshot) === WORKSPACE_TIMING.pageSize && snapshot.room?.timeline.loading === false && snapshot.room.roster.value !== null && listsAdminOnly(snapshot);
  }, "the room read with the switch, its roster, the list with admin-only");
  return { ...partial, first, firstTokenId: first.snapshot().identity.tokenId };
}

/** Answers of the old epoch held at the gate (computed by the server now, handed over later), each read started now. */
async function holdOldAnswers(scene: Scene, paths: readonly string[]): Promise<Array<Promise<void>>> {
  const start = scene.api.calls.length;
  for (const path of paths) scene.gate.holdAnswers(path);
  if (paths.includes(ROOMS)) scene.first.retryRooms();
  if (paths.includes(ROSTER)) scene.first.retryRoster("shared");
  if (paths.includes(HISTORY)) scene.first.loadOlder("shared");
  for (const path of paths) await scene.gate.arrived(path);
  return scene.api.calls.slice(start).map((call) => call.settled);
}

type Leftover = "room list" | "timeline" | "roster";

interface Trigger {
  name: string;
  live: boolean;
  /** The paths whose old answers are held (and whose new answers wait until the end). */
  held: readonly string[];
  /** What of the old epoch must be gone once the trigger took effect (anything read with the switch always). */
  gone: readonly Leftover[];
  fire(scene: Scene): void | Promise<void>;
  /** The trigger took effect. */
  effect(scene: Scene): boolean;
  /** Who is signed in afterwards; `previous`: the notice of view 3e; `adminOnly`: whether `admin-only` is listed then;
   * `moduleTold`: the page signed out by itself and tells the account module. */
  after: { account: "operator" | "carol" | null; previous: string | null; adminOnly: boolean; moduleTold: boolean };
}

const ALL = [ROOMS, ROSTER, HISTORY] as const;
const EVERYTHING: readonly Leftover[] = ["room list", "timeline", "roster"];
const replaceCookie = (scene: Scene, account: string) => { scene.operator.cookie.value = scene.world.service.signIn(account, scene.operator.cookie.value); };
const workspaceOf = (scene: Scene, account: string) => shown(scene)?.identity.userId === account && signedIn(scene.shell.snapshot()) !== scene.first;

const TRIGGERS: readonly Trigger[] = [
  { name: "the switch goes off", live: false, held: ALL, gone: EVERYTHING,
    fire: (scene) => scene.first.setOthersDirect(false), effect: (scene) => shown(scene)?.othersDirect === false,
    after: { account: "operator", previous: null, adminOnly: true, moduleTold: false } },
  { name: "a demotion read by the identity", live: false, held: ALL, gone: EVERYTHING,
    fire: (scene) => { scene.world.service.changeAccount("operator", "demote"); scene.shell.identify(); },
    effect: (scene) => shown(scene)?.othersDirect === false, after: { account: "operator", previous: null, adminOnly: false, moduleTold: false } },
  { name: "a demotion announced by the socket's rooms frame", live: true, held: ALL, gone: EVERYTHING,
    fire: (scene) => scene.world.service.changeAccount("operator", "demote"),
    effect: (scene) => shown(scene)?.othersDirect === false, after: { account: "operator", previous: null, adminOnly: false, moduleTold: false } },
  { name: "a forbidden answer to a read with the switch", live: false, held: ALL, gone: ["room list", "roster"],
    fire: (scene) => {
      // Only a read with the switch is refused (the service no longer grants it); the log's last entry is the request.
      scene.world.service.fault = (operation) => operation === "history" && (scene.world.service.log.at(-1)!.request as { othersDirect: boolean }).othersDirect
        ? new BlabberFailure("forbidden", "othersDirect is not allowed", 403, null, null) : null;
      scene.gate.passAnswers(HISTORY);
      scene.first.retryTimeline("shared");
    },
    effect: (scene) => shown(scene)?.othersDirect === false, after: { account: "operator", previous: null, adminOnly: true, moduleTold: false } },
  { name: "the socket closes with 4401 (signed out elsewhere)", live: true, held: ALL, gone: EVERYTHING,
    fire: (scene) => scene.world.service.signOut(scene.operator.cookie.value),
    effect: (scene) => scene.shell.snapshot().kind === "signed-out", after: { account: null, previous: null, adminOnly: false, moduleTold: true } },
  { name: "a request answered 401", live: false, held: [ROOMS, HISTORY], gone: EVERYTHING,
    fire: (scene) => { scene.world.service.signOut(scene.operator.cookie.value); scene.first.retryRoster("shared"); },
    effect: (scene) => scene.shell.snapshot().kind === "signed-out", after: { account: null, previous: null, adminOnly: false, moduleTold: true } },
  { name: "a request answered actor-mismatch (another account signed in)", live: false, held: [ROOMS, HISTORY], gone: EVERYTHING,
    fire: (scene) => { replaceCookie(scene, "carol"); scene.first.retryRoster("shared"); },
    effect: (scene) => workspaceOf(scene, "carol"), after: { account: "carol", previous: "operator", adminOnly: false, moduleTold: false } },
  { name: "the account module's sign-out event", live: false, held: ALL, gone: EVERYTHING,
    fire: (scene) => { scene.world.service.signOut(scene.operator.cookie.value); scene.shell.moduleChanged(); },
    effect: (scene) => scene.shell.snapshot().kind !== "signed-in" || (scene.shell.snapshot() as { workspace: Workspace }).workspace.snapshot().rooms.value === null,
    after: { account: null, previous: null, adminOnly: false, moduleTold: true } },
  { name: "another tab's sign-in notice (another account)", live: false, held: ALL, gone: EVERYTHING,
    fire: (scene) => { replaceCookie(scene, "carol"); scene.shell.noticed({ kind: "identity", userId: "carol", tokenId: "session-of-another-tab" }); },
    effect: (scene) => scene.shell.snapshot().kind !== "signed-in" || workspaceOf(scene, "carol"), after: { account: "carol", previous: "operator", adminOnly: false, moduleTold: false } },
  { name: "an identity of the same account with another tokenId (its session replaced)", live: false, held: ALL, gone: EVERYTHING,
    // P1 as amended, P9: the same actor keeps its workspace (its acts); what was read under the old credential goes.
    fire: (scene) => { replaceCookie(scene, "operator"); scene.shell.identify(); },
    effect: (scene) => shown(scene)?.identity.userId === "operator" && shown(scene)?.identity.tokenId !== scene.firstTokenId, after: { account: "operator", previous: null, adminOnly: true, moduleTold: false } },
  { name: "an identity of another account", live: false, held: ALL, gone: EVERYTHING,
    fire: (scene) => { replaceCookie(scene, "carol"); scene.shell.identify(); },
    effect: (scene) => workspaceOf(scene, "carol"), after: { account: "carol", previous: "operator", adminOnly: false, moduleTold: false } },
];

for (const trigger of TRIGGERS) {
  test(`the authority epoch: ${trigger.name}`, async () => {
    const scene = await open(trigger.live, false);
    try {
      const old = await holdOldAnswers(scene, trigger.held);
      const violations: string[] = [];
      const look = (when: string) => {
        const snapshot = shown(scene);
        if (snapshot !== null && !snapshot.othersDirect && privileged(snapshot) > 0) violations.push(`read with the switch shown without it (${when})`);
        if (snapshot !== null && !trigger.after.adminOnly && trigger.effect(scene) && listsAdminOnly(snapshot)) violations.push(`the administrator's room listed (${when})`);
        const current = signedIn(scene.shell.snapshot());
        const first = scene.first.snapshot();
        if (current !== scene.first && (first.rooms.value !== null || first.room !== null)) violations.push(`the replaced workspace kept data (${when})`);
      };
      const stop = scene.changes.subscribe(() => look("a change"));
      scene.api.starting = () => look("a read starting");
      await trigger.fire(scene);
      await until(scene.changes, () => trigger.effect(scene), "the trigger's effect");
      const now = shown(scene);
      const left: Leftover[] = [];
      if (now?.rooms.value != null) left.push("room list");
      if ((now?.room?.timeline.messages.length ?? 0) > 0) left.push("timeline");
      if (now?.room?.roster.value != null) left.push("roster");
      assert.deepEqual(left.filter((leftover) => trigger.gone.includes(leftover)), [], "nothing of the old epoch in what a render reads");
      assert.equal(privileged(now), 0, "nothing read with the switch");
      if (signedIn(scene.shell.snapshot()) !== scene.first) assert.ok(scene.first.snapshot().rooms.value === null && scene.first.snapshot().room === null, "the replaced workspace holds nothing");
      // The held answers, old and new, are handed over: the old paint nothing, the page converges.
      for (const path of trigger.held) scene.gate.releaseAnswers(path);
      await Promise.all(old);
      const after = trigger.after;
      await until(scene.changes, () => after.account === null ? scene.shell.snapshot().kind === "signed-out" : shown(scene)?.identity.userId === after.account, "who is signed in now");
      // A new workspace opens the room of the route, as the page does.
      const current = signedIn(scene.shell.snapshot());
      if (current !== null && current !== scene.first) current.openRoom("shared", null);
      if (after.account !== null) await until(scene.changes, () => {
        const snapshot = shown(scene)!;
        if (snapshot.rooms.value === null || snapshot.rooms.loading || snapshot.room === null) return false;
        return after.account === "carol" ? snapshot.room.access === "not-found"
          : ordinary(snapshot) === 3 && !snapshot.room.timeline.loading && snapshot.room.roster.value !== null && !snapshot.room.roster.loading;
      }, "the page under the new authority");
      const state = scene.shell.snapshot();
      if (after.account !== null) {
        assert.ok(state.kind === "signed-in" && state.previous === after.previous, "the notice of view 3e as it applies");
        assert.equal(listsAdminOnly(shown(scene)), after.adminOnly, "the administrator's room listed only for an administrator");
        if (after.account === "carol") assert.ok(!(shown(scene)!.rooms.value ?? []).some((entry) => entry.room.id === "shared"), "nothing of the operator's rooms for carol");
      }
      assert.equal(scene.signedOut.length > 0, after.moduleTold, "the account module told of the page's own sign-out, and only then");
      assert.equal(privileged(shown(scene)), 0, "no late answer painted what was read with the switch");
      const room = shown(scene)?.room ?? null;
      if (room !== null) {
        const markup = renderToStaticMarkup(createElement(Timeline, { room: room.id, view: room.timeline, names: { account: after.account ?? "", displayName: () => null },
          directOnly: false, retentionDays: 30, loadOlder: () => undefined, ...READING }));
        assert.equal(markup.split('data-others="true"').length - 1, 0, "the rendered timeline marks nothing as read through the switch");
      }
      stop();
      scene.api.starting = () => undefined;
      assert.deepEqual(violations, [], "no change and no read showed the old epoch");
    } finally {
      scene.shell.dispose();
      await scene.world.close();
    }
  });
}

test("the authority epoch: identity reads go through one place; an older answer is never applied after a newer read started", async () => {
  const scene = await open(false, false);
  try {
    // The workspace asks for fresh authority (the 60 s catch-up); its read is held, then a newer one is started.
    scene.gate.holdAnswers("/api/v1/whoami");
    await scene.world.page.advance(WORKSPACE_TIMING.catchUpMs);
    await scene.gate.arrived("/api/v1/whoami");
    const older = scene.api.calls.filter((call) => call.name === "whoami").at(-1)!;
    // The account is demoted after the older read was answered (it still says administrator).
    scene.world.service.changeAccount("operator", "demote");
    scene.gate.passAnswers("/api/v1/whoami");
    scene.shell.identify();
    await until(scene.changes, () => shown(scene)?.othersDirect === false && shown(scene)?.identity.admin === false, "the newer identity applied: demoted");
    scene.gate.releaseAnswers("/api/v1/whoami");
    await older.settled;
    assert.equal(shown(scene)!.identity.admin, false, "the older answer (still an administrator) is not applied after the newer");
    assert.equal(scene.api.calls.filter((call) => call.name === "whoami").length, scene.world.service.log.filter((call) => call.operation === "whoami" && call.account === "operator").length,
      "every identity read is the shell's (one client)");
  } finally {
    scene.shell.dispose();
    await scene.world.close();
  }
});

test("the authority epoch: a new reading of a room is a new generation of its timeline (the views' own state starts afresh)", async () => {
  const scene = await open(false, false);
  try {
    const before = scene.first.snapshot().room!.timeline.generation;
    scene.first.setOthersDirect(false);
    const after = scene.first.snapshot().room!.timeline.generation;
    assert.notEqual(after, before, "the switch going off starts a new generation");
    await until(scene.changes, () => ordinary(shown(scene)) === 3 && shown(scene)!.room!.timeline.loading === false, "the ordinary history");
    assert.equal(shown(scene)!.room!.timeline.generation, after, "reading forward keeps the generation");
  } finally {
    scene.shell.dispose();
    await scene.world.close();
  }
});

const WHOAMI = "/api/v1/whoami";
const whoamiCalls = (scene: Scene) => scene.api.calls.filter((call) => call.name === "whoami");

for (const way of ["the role confirmed (a room created)", "a demotion", "the identity read failing"] as const) {
  test(`AUTH-01: a rooms frame purges privileged data before any read; nothing privileged until the identity confirms the role (${way})`, async () => {
    const scene = await open(true, false);
    try {
      const violations: string[] = [];
      // From the frame until the role is confirmed: nothing privileged rendered, no read with the switch started.
      let guarded = false;
      const look = (when: string) => {
        if (!guarded) return;
        const snapshot = shown(scene);
        if (privileged(snapshot) > 0) violations.push(`read with the switch shown (${when})`);
        if (listsAdminOnly(snapshot)) violations.push(`the administrator's room listed (${when})`);
      };
      scene.api.starting = (_name, othersDirect) => { look("a read starting"); if (guarded && othersDirect) violations.push("a read with the switch started"); };
      const stop = scene.changes.subscribe(() => look("a change"));
      // The identity read after the frame and the data reads are held: what is rendered meanwhile is checked.
      scene.gate.hold(WHOAMI);
      for (const path of ALL) scene.gate.holdAnswers(path);
      const before = whoamiCalls(scene).length;
      const fromFrame = scene.api.calls.length;
      guarded = true;
      if (way === "a demotion") scene.world.service.changeAccount("operator", "demote");
      else await scene.world.join(scene.world.signIn("alice"), "created-meanwhile");
      if (way === "the identity read failing") scene.world.service.fault = (operation) => operation === "whoami" ? new BlabberFailure("unavailable", "service unavailable", 503, null, null) : null;
      await scene.gate.arrived(WHOAMI);
      assert.ok(whoamiCalls(scene).length > before, "the identity is read after the frame");
      const now = shown(scene);
      assert.equal(privileged(now), 0, "nothing read with the switch is rendered while the identity read waits");
      assert.equal(listsAdminOnly(now), false, "no room of which the operator is no member is listed while it waits");
      assert.ok((now?.rooms.value ?? []).some((entry) => entry.room.id === "shared"), "member rooms stay listed");
      assert.ok(scene.api.calls.every((call) => !call.othersDirect || call.signal.aborted), "every read with the switch was aborted");
      // The data answers arrive; then the identity's.
      for (const path of ALL) scene.gate.releaseAnswers(path);
      await until(scene.changes, () => {
        const snapshot = shown(scene);
        return snapshot !== null && snapshot.rooms.value !== null && !snapshot.rooms.loading && snapshot.room !== null && snapshot.room.roster.value !== null && !snapshot.room.roster.loading;
      }, "the list and the member room's roster read again");
      // P11: the switch keeps the person's choice and the timeline waits in its loading state; it is not read without the
      // switch meanwhile (that would contradict the switch's banner).
      const waiting = shown(scene)!;
      assert.equal(waiting.othersDirect, true, "the switch keeps the person's choice while the role awaits its confirmation");
      assert.equal(waiting.room!.timeline.loading, true, "the timeline shows its loading state");
      assert.equal(waiting.room!.timeline.messages.length, 0, "the timeline shows no message");
      assert.ok(scene.api.calls.slice(fromFrame).every((call) => call.name !== "history"), "no timeline read while the role awaits its confirmation");
      const identity = whoamiCalls(scene).at(-1)!;
      if (way === "the role confirmed (a room created)") guarded = false;
      scene.gate.release(WHOAMI);
      await identity.settled;
      if (way === "the identity read failing") {
        assert.equal(privileged(shown(scene)), 0, "a failed identity read restores nothing privileged");
        assert.equal(listsAdminOnly(shown(scene)), false);
        scene.world.service.fault = () => null;
        // The shell reads the identity again after its back-off; that read confirms the role.
        guarded = false;
        await scene.world.page.advance(SHELL_TIMING.firstRetryMs);
      }
      if (way === "a demotion") {
        await until(scene.changes, () => shown(scene)?.identity.admin === false && ordinary(shown(scene)) === 3 && shown(scene)!.rooms.value !== null, "demoted");
        assert.equal(shown(scene)!.othersDirect, false);
      } else await until(scene.changes, () => privileged(shown(scene)) === WORKSPACE_TIMING.pageSize && listsAdminOnly(shown(scene)), "the privileged reads again once the role is confirmed");
      stop();
      assert.deepEqual(violations, [], "nothing privileged rendered or read before the role was confirmed");
    } finally {
      scene.world.service.fault = () => null;
      scene.shell.dispose();
      await scene.world.close();
    }
  });
}

test("AUTH-01: a workspace without privileged data keeps its view on a rooms frame and reads the list and the identity again", async () => {
  const world = await openWorld();
  try {
    await rooms(world);
    const alice = world.signIn("alice");
    const gate = new Gate();
    const api = new RecordingApi(browserFetch(alice.cookie, world.bridge.origin, gate.before, gate.after), world.bridge.origin);
    const shell = new Shell({ api, clock: world.page, live: world.live(alice), identity: SHELL_TIMING, identified: () => undefined, timing: WORKSPACE_TIMING,
      signedOut: () => undefined, reconnected: () => undefined, own: NO_OWN_OPERATION });
    shell.identify();
    const scene = { shell } as Scene;
    const changes = follows(shell);
    await until(changes, () => shown(scene)?.live.kind === "live", "alice live");
    const workspace = signedIn(shell.snapshot())!;
    workspace.openRoom("shared", null);
    await until(workspace, () => workspace.snapshot().room?.timeline.loading === false && workspace.snapshot().room!.roster.value !== null, "alice's room");
    const read = workspace.snapshot().room!.timeline.messages.length;
    assert.ok(read > 0);
    gate.hold(WHOAMI);
    await world.join(alice, "joined-meanwhile");
    await gate.arrived(WHOAMI);
    assert.equal(workspace.snapshot().room!.timeline.messages.length, read, "the timeline stays");
    assert.ok(workspace.snapshot().room!.roster.value !== null && workspace.snapshot().rooms.value !== null, "the roster and the list stay");
    gate.release(WHOAMI);
    await until(workspace, () => (workspace.snapshot().rooms.value ?? []).some((entry) => entry.room.id === "joined-meanwhile"), "the list read again");
    shell.dispose();
  } finally { await world.close(); }
});

test("AUTH-02: losing a room read under the epoch reduces it: nothing of another room's cached privileged timeline renders", async () => {
  const scene = await open(false, false);
  try {
    // A second room, read as administrator; then the demotion, unannounced (no socket).
    scene.first.openRoom("admin-only", null);
    await until(scene.changes, () => shown(scene)?.room?.id === "admin-only" && shown(scene)!.room!.roster.value !== null && !shown(scene)!.room!.timeline.loading, "the administrator's room read");
    scene.world.service.changeAccount("operator", "demote");
    for (const path of [ROOMS, HISTORY]) scene.gate.holdAnswers(path);
    scene.first.retryRoster("admin-only");
    await until(scene.changes, () => shown(scene)?.rooms.value === null, "the epoch reduced by the room's not-found");
    // Back to the member room: its fresh read waits.
    scene.first.openRoom("shared", null);
    assert.equal(privileged(shown(scene)), 0, "nothing of the cached privileged timeline");
    assert.equal(shown(scene)!.room!.timeline.messages.length, 0, "nothing cached for the member room");
    assert.ok(whoamiCalls(scene).length > 0 && scene.api.calls.at(-1) !== undefined, "the identity is read again");
    for (const path of [ROOMS, HISTORY]) scene.gate.releaseAnswers(path);
    await until(scene.changes, () => shown(scene)?.identity.admin === false && ordinary(shown(scene)) === 3 && !shown(scene)!.room!.timeline.loading, "the member room under the new authority");
    assert.equal(privileged(shown(scene)), 0);
    assert.equal(shown(scene)!.othersDirect, false);
  } finally {
    scene.shell.dispose();
    await scene.world.close();
  }
});

test("TEST-01: obsolete answers delivered despite the abort apply nothing: an identity success and a refusal, a privileged page", async () => {
  const scene = await open(false, true);
  try {
    // An identity refusal and then a success of another account, both answered after newer reads started.
    for (const obsolete of ["401", "another account"] as const) {
      const held = whoamiCalls(scene).length;
      scene.gate.holdAnswers(WHOAMI);
      if (obsolete === "401") scene.world.service.fault = (operation) => operation === "whoami" ? new BlabberFailure("unauthorized", "sign in", 401, null, null) : null;
      else scene.operator.cookie.value = scene.world.service.signIn("carol", scene.operator.cookie.value);
      scene.shell.identify();
      await scene.gate.arrived(WHOAMI);
      const older = whoamiCalls(scene)[held]!;
      scene.world.service.fault = () => null;
      if (obsolete === "another account") scene.operator.cookie.value = scene.world.service.signIn("operator", scene.operator.cookie.value);
      scene.shell.identify();
      await scene.gate.arrivedAll(WHOAMI, 2);
      assert.equal(older.signal.aborted, true, "the older read was aborted at the newer one");
      const workspace = signedIn(scene.shell.snapshot());
      // Only the older answer is handed over: the newer is still held.
      scene.gate.releaseOne(WHOAMI);
      await older.settled;
      assert.ok(workspace !== null && signedIn(scene.shell.snapshot()) === workspace && shown(scene)!.identity.userId === "operator", `the obsolete ${obsolete} is not applied`);
      assert.equal(scene.signedOut.length, 0, "nothing signed out");
      scene.gate.releaseAnswers(WHOAMI);
      await whoamiCalls(scene).at(-1)!.settled;
    }
    // A privileged page answered despite the abort, while the ordinary read of the new epoch waits.
    await until(scene.changes, () => shown(scene)?.identity.userId === "operator" && shown(scene)!.othersDirect === false || privileged(shown(scene)) === WORKSPACE_TIMING.pageSize, "settled");
    const current = signedIn(scene.shell.snapshot())!;
    if (!current.snapshot().othersDirect) { current.openRoom("shared", null); current.setOthersDirect(true); }
    await until(scene.changes, () => privileged(current.snapshot()) === WORKSPACE_TIMING.pageSize && !current.snapshot().room!.timeline.loading, "the switch's page");
    scene.gate.holdAnswers(HISTORY);
    current.loadOlder("shared");
    await scene.gate.arrived(HISTORY);
    const page = scene.api.calls.filter((call) => call.othersDirect).at(-1)!;
    current.setOthersDirect(false);
    assert.equal(page.signal.aborted, true, "the privileged read was aborted at the switch going off");
    await scene.gate.arrivedAll(HISTORY, 2);
    scene.gate.releaseOne(HISTORY);
    await page.settled;
    assert.equal(privileged(current.snapshot()), 0, "the obsolete privileged page is not applied");
    scene.gate.releaseAnswers(HISTORY);
  } finally {
    scene.world.service.fault = () => null;
    scene.shell.dispose();
    await scene.world.close();
  }
});
