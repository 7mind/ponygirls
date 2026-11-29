/** Versions, `whoami` through each kind of credential, and the actor that binds a tab to its account. */
import assert from "node:assert/strict";
import type { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { RosterRequest } from "@ponygirls/blabber-api/blabber/api/RosterRequest.js";
import { FAILURE_CODE, FAILURE_REASON, PROTOCOL_VERSION } from "../client.ts";
import { agent, type ContractAccount, never, refusedBecause, refusedWith, type Scenario } from "./world.ts";

export function identityCases(scenario: Scenario): void {
  scenario("versions lists 0.2.0 as the current, the minimum and the only version", [], async (world) => {
    const info = await world.token("first").versions(never);
    assert.deepEqual([info.current, info.minimum, info.supported], [PROTOCOL_VERSION, PROTOCOL_VERSION, [PROTOCOL_VERSION]]);
  });

  scenario("whoami with a bearer token: the account's type, not a browser and never an administrator", [], async (world, room) => {
    const accounts: ReadonlyArray<[ContractAccount, string]> = [["first", "human"], ["administrator", "human"], ["service", "agent"]];
    for (const [account, type] of accounts) {
      const identity = await world.token(account).whoami(never);
      assert.deepEqual([identity.userType, identity.browser, identity.admin, identity.versions.current], [type, false, false, PROTOCOL_VERSION]);
      assert.notEqual(identity.tokenId, "");
      const attached = await agent(world, account, room, `as-${account}`);
      assert.equal(attached.owner, identity.userId, "the owner part of a handle is the account id");
    }
  });

  scenario("whoami reports the limits the service is configured with, the same for every caller and kind of credential", [], async (world, _room, profile) => {
    const declared = profile.limits;
    const expected = [declared.bodyBytes, declared.recipients, declared.postsPerMinute, declared.duplicateWindowMs, declared.participantsPerRoom,
      declared.aboutChars, declared.topicChars, declared.pullMaxLimit, declared.pullMaxWaitMs, declared.historyMaxLimit];
    const reported = (identity: Identity): number[] => {
      const limits = identity.limits;
      return [limits.bodyBytes, limits.recipients, limits.postsPerMinute, limits.duplicateWindowMs, limits.participantsPerRoom, limits.aboutChars,
        limits.topicChars, limits.pullLimit, limits.pullWaitMs, limits.historyLimit];
    };
    for (const account of ["first", "administrator", "service"] as const) assert.deepEqual(reported(await world.token(account).whoami(never)), expected);
  });

  scenario("whoami with a browser session reports the same limits", ["browsers"], async (world, _room, profile) => {
    const identity = await (await world.browser().signIn("administrator")).whoami(never);
    assert.deepEqual(identity.limits.toJSON(), (await world.token("service").whoami(never)).limits.toJSON());
    assert.equal(identity.limits.bodyBytes, profile.limits.bodyBytes);
  });

  scenario("whoami with a browser session: the account's actor, a session credential, and the administrator role for an administrator only", ["browsers"], async (world) => {
    const byToken = await world.token("first").whoami(never);
    const one = await (await world.browser().signIn("first")).whoami(never);
    const two = await (await world.browser().signIn("first")).whoami(never);
    for (const identity of [one, two]) {
      assert.deepEqual([identity.userId, identity.userType, identity.displayName, identity.actor, identity.browser, identity.admin],
        [byToken.userId, byToken.userType, byToken.displayName, byToken.actor, true, false]);
      assert.match(identity.tokenId, /^session-/);
    }
    assert.notEqual(one.tokenId, two.tokenId, "two browsers hold two sessions");
    const other = await (await world.browser().signIn("second")).whoami(never);
    assert.notEqual(other.userId, one.userId);
    assert.notEqual(other.actor, one.actor);
    const administrator = await (await world.browser().signIn("administrator")).whoami(never);
    assert.deepEqual([administrator.browser, administrator.admin], [true, true]);
  });

  scenario("a tab whose browser has since signed in to another account is refused with conflict, before any effect", ["browsers"], async (world, room) => {
    const browser = world.browser();
    const stale = await browser.signIn("first");
    const current = await browser.signIn("second");
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.actorMismatch, stale.join(new JoinRequest(room, "", undefined), never));
    await refusedBecause(FAILURE_CODE.conflict, FAILURE_REASON.actorMismatch, stale.rooms(never));
    assert.equal((await stale.whoami(never)).userId, (await world.token("second").whoami(never)).userId, "whoami answers for the session the browser holds");
    await refusedWith(FAILURE_CODE.notFound, current.roster(new RosterRequest(room), never));
  });
}
