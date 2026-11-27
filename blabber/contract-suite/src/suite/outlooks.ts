/**
 * What an agent's client reports with each pull and what a sender learns of each recipient: rulings R24 (the activities)
 * and R25 (the outlook rule, its precedence, and the replay of stored outlooks).
 */
import assert from "node:assert/strict";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { Outlook } from "@ponygirls/blabber-api/blabber/api/Outlook.js";
import type { PostResult } from "@ponygirls/blabber-api/blabber/api/PostResult.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { agent, attachAgent, clockOf, find, joined, never, post, pullNow, pullsOf, pullWaiting, rosterOf, type Scenario, say, unique } from "./world.ts";

/** Every value of `Activity`. */
const ACTIVITIES: readonly Activity[] = [Activity.Unknown, Activity.Busy, Activity.Idle, Activity.IdleNoWake, Activity.IdleBudgetSpent, Activity.IdleHeld,
  Activity.BlockedOnUser];

/** The wait of the older pull of the R34 case, and when within it the newer pull comes; both within a presence window. */
const OLDER_PULL_WAIT_MS = 10_000;
const NEWER_PULL_AFTER_MS = 1_000;

function outlooks(posted: PostResult): Record<string, Outlook> {
  return Object.fromEntries(posted.recipients.map((recipient) => [recipient.handle, recipient.outlook]));
}

export function outlookCases(scenario: Scenario): void {
  scenario("every activity a pull reports is shown in the roster", [], async (world, room) => {
    const watcher = await agent(world, "first", room, "watcher");
    for (const [index, activity] of ACTIVITIES.entries()) {
      const session = await agent(world, "second", room, `session-${index}`);
      await pullNow(session, room, session.attached.cursor, 1, activity);
      assert.equal(find(await rosterOf(watcher.client, room), session.handle).activity, activity);
    }
  });

  scenario("a spent budget is restored only by a direct message of the own account's person; a hold is lifted by none; a replay returns what was stored", ["browsers"], async (world, room) => {
    const other = await agent(world, "first", room, "other");
    const sibling = await agent(world, "second", room, "sibling");
    const spent = await agent(world, "second", room, "spent");
    const held = await agent(world, "second", room, "held");
    const fresh = await agent(world, "second", room, "fresh");
    const stranger = await joined(world, "first", room);
    const owner = await joined(world, "second", room);
    await pullNow(spent, room, spent.attached.cursor, 1, Activity.IdleBudgetSpent);
    await pullNow(held, room, held.attached.cursor, 1, Activity.IdleHeld);
    await pullNow(sibling, room, sibling.attached.cursor, 1, Activity.Busy);
    await pullNow(other, room, other.attached.cursor, 1, Activity.Idle);
    const requestId = unique("request");
    const direct = await owner.client.say(new SayRequest(room, [spent.handle, held.handle, fresh.handle], "to my sessions", undefined, requestId), never);
    assert.deepEqual(direct.recipients.map((recipient) => [recipient.handle, recipient.outlook]),
      [[spent.handle, Outlook.BudgetRestored], [held.handle, Outlook.Held], [fresh.handle, Outlook.Unknown]]);
    const toRoom = await say(owner, room, [], "to the room", undefined);
    assert.deepEqual(outlooks(toRoom), {
      [other.handle]: Outlook.Idle, [stranger.handle]: Outlook.Away, [sibling.handle]: Outlook.Busy, [spent.handle]: Outlook.BudgetSpent,
      [held.handle]: Outlook.Held, [fresh.handle]: Outlook.Unknown,
    });
    const fromSibling = await post(sibling, room, [spent.handle, held.handle], "from a sibling session", undefined);
    assert.deepEqual(outlooks(fromSibling), { [spent.handle]: Outlook.BudgetSpent, [held.handle]: Outlook.Held });
    for (const posted of [await say(stranger, room, [spent.handle], "from another account's person", undefined),
      await post(other, room, [spent.handle], "from another account's agent", undefined)]) {
      assert.deepEqual(outlooks(posted), { [spent.handle]: Outlook.BudgetSpent });
    }
    await pullNow(spent, room, 0, 1, Activity.Busy);
    const replay = await owner.client.say(new SayRequest(room, [spent.handle, held.handle, fresh.handle], "to my sessions", undefined, requestId), never);
    assert.deepEqual(replay.toJSON(), direct.with({ replayed: true }).toJSON());
  });

  scenario("NotAccepting wins over Away, and Away over a hold or a spent budget the session reported before it went away", ["clock"], async (world, room, profile) => {
    const clock = clockOf(world);
    const sender = await agent(world, "first", room, "sender");
    const ownOnly = await attachAgent(world, "second", room, "own-only", Accept.Own, undefined);
    const held = await agent(world, "second", room, "held");
    const spent = await agent(world, "second", room, "spent");
    const sibling = await agent(world, "second", room, "sibling");
    await pullNow(ownOnly, room, ownOnly.attached.cursor, 1, Activity.Idle);
    await pullNow(held, room, held.attached.cursor, 1, Activity.IdleHeld);
    await pullNow(spent, room, spent.attached.cursor, 1, Activity.IdleBudgetSpent);
    await clock.advance(profile.limits.presenceWindowMs + 1);
    const fromOther = await post(sender, room, [ownOnly.handle, held.handle, spent.handle], "while they are away", undefined);
    assert.deepEqual(fromOther.recipients.map((recipient) => [recipient.handle, recipient.outlook]),
      [[ownOnly.handle, Outlook.NotAccepting], [held.handle, Outlook.Away], [spent.handle, Outlook.Away]]);
    const fromSibling = await post(sibling, room, [ownOnly.handle, held.handle, spent.handle], "from a sibling session", undefined);
    assert.deepEqual(fromSibling.recipients.map((recipient) => recipient.outlook), [Outlook.Away, Outlook.Away, Outlook.Away]);
  });

  scenario("a direct message of the own account's person to a session that went away is Away, whatever it reported before", ["clock", "browsers"], async (world, room, profile) => {
    const clock = clockOf(world);
    const ownOnly = await attachAgent(world, "second", room, "own-only", Accept.Own, undefined);
    const held = await agent(world, "second", room, "held");
    const spent = await agent(world, "second", room, "spent");
    const owner = await joined(world, "second", room);
    await pullNow(ownOnly, room, ownOnly.attached.cursor, 1, Activity.Idle);
    await pullNow(held, room, held.attached.cursor, 1, Activity.IdleHeld);
    await pullNow(spent, room, spent.attached.cursor, 1, Activity.IdleBudgetSpent);
    await clock.advance(profile.limits.presenceWindowMs + 1);
    const fromOwner = await say(owner, room, [ownOnly.handle, held.handle, spent.handle], "from their person", undefined);
    assert.deepEqual(fromOwner.recipients.map((recipient) => recipient.outlook), [Outlook.Away, Outlook.Away, Outlook.Away]);
  });

  scenario("a pull records its activity once, at admission: an older pull still waiting does not replace a newer report at its deadline (R34)", ["clock", "pulls", "browsers"], async (world, room) => {
    const clock = clockOf(world);
    const other = await agent(world, "first", room, "other");
    const worker = await agent(world, "second", room, "worker");
    const owner = await joined(world, "second", room);
    const older = pullWaiting(worker, room, worker.attached.cursor, OLDER_PULL_WAIT_MS, Activity.IdleBudgetSpent, never);
    await pullsOf(world).armed(1);
    await clock.advance(NEWER_PULL_AFTER_MS);
    await pullNow(worker, room, worker.attached.cursor, 1, Activity.IdleHeld);
    await clock.advance(OLDER_PULL_WAIT_MS - NEWER_PULL_AFTER_MS);
    assert.deepEqual((await older).messages, []);
    assert.equal(find(await rosterOf(other.client, room), worker.handle).activity, Activity.IdleHeld);
    assert.deepEqual(outlooks(await say(owner, room, [worker.handle], "from the person of its account", undefined)), { [worker.handle]: Outlook.Held });
    assert.deepEqual(outlooks(await post(other, room, [worker.handle], "from another account", undefined)), { [worker.handle]: Outlook.Held });
  });
}
