/**
 * Accounts and rooms a scenario prepares through the APIs (not its subject): imperative accounts the operator invites
 * (redeemed by the driver with an authenticator of the run), an account's administrator flag and its enablement as the
 * operator's account plane changes them, and a room where alice and bob exchange direct messages.
 */
import { randomBytes } from "node:crypto";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { requestId, type Device } from "./http.ts";
import { Authenticator } from "./totp.ts";
import type { World } from "./world.ts";

const never = new AbortController().signal;

export interface Invited { device: Device; password: string; authenticator: Authenticator }

/** The operator invites `username`; the driver redeems the link (an authenticator set up, no code required at sign-in);
 * the redemption signs the new account in on `device`. */
export async function invite(world: World, operator: Device, username: string): Promise<Invited> {
  const issued = await operator.admin("/enrollments", { username }, "invitation") as { code: string };
  world.secrets.add(issued.code);
  const device = world.device();
  const password = world.secrets.add(randomBytes(18).toString("base64url"));
  const authenticator = Authenticator.fresh(world.secrets);
  await device.account("POST", "/enrollments/redeem", { code: issued.code, email: `${username}@example.test`, password,
    totpSecret: authenticator.key, totpCode: authenticator.setupCode(), requireTotp: false }, "redemption", false);
  await device.read();
  return { device, password, authenticator };
}

export async function setAdmin(world: World, operator: Device, id: string, admin: boolean): Promise<void> {
  await operator.admin(`/users/${encodeURIComponent(id)}/admin`, { admin, currentPassword: world.password("operator") }, admin ? "grant admin" : "revoke admin");
}

export async function setEnabled(operator: Device, id: string, enabled: boolean): Promise<void> {
  await operator.admin(`/users/${encodeURIComponent(id)}/enabled`, { enabled }, enabled ? "enable" : "disable");
}

export interface Message { seq: number; body: string }
export interface Seeded {
  room: string;
  /** A room message of alice. */
  plain: Message;
  /** Direct messages between alice and bob. */
  others: Message[];
  /** Direct messages between `member` and alice (empty without a member). */
  own: Message[];
}

/** `room` with alice and bob (and `member`, a person of another account, when given): a room message, two direct
 * messages between alice and bob, and when `member` joined, one it sent to alice and one alice sent to it. */
export async function seed(world: World, room: string, member: { device: Device; id: string } | null): Promise<Seeded> {
  const alice = await world.signedIn("alice"), bob = await world.signedIn("bob");
  for (const device of [alice, bob, ...(member === null ? [] : [member.device])]) await device.person().join(new JoinRequest(room, "", undefined), never);
  const say = async (device: Device, to: string[], words: string): Promise<Message> => {
    const body = world.body(words);
    const result = await device.person().say(new SayRequest(room, to, body, undefined, requestId()), never);
    return { seq: result.seq, body };
  };
  const plain = await say(alice, [], "a room message");
  const others = [await say(alice, ["bob/human"], "between alice and bob"), await say(bob, ["alice/human"], "between bob and alice")];
  const own = member === null ? [] : [await say(member.device, ["alice/human"], "from the member to alice"), await say(alice, [`${member.id}/human`], "from alice to the member")];
  return { room, plain, others, own };
}
