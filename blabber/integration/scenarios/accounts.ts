/**
 * The real account transport, with imperative accounts on (U19's table): sign-up and an invitation, enrollment with a
 * second factor, sign-in with the second factor, the profile, a password change, the indexing preference turned off and
 * on (the account's messages are then not found, then found again), token issue and revocation: each through the shared
 * account module in the browser against the native executable, behind the proxy.
 *
 * Readings (README "Readings of the block"): both sign-up (erin, approved by the operator) and an invitation (frank) are
 * run; "enrollment with a second factor" is the invitation's redemption with an authenticator set up and a code
 * required at every sign-in (chosen in the enrollment form), so that "sign-in with the second factor" is frank's sign-in
 * through the login card's second step. The password change is erin's, an account without a second factor: no account
 * needs more than two steps of the authenticator's accepted window, and the run never waits for a step. It passes when
 * the change succeeds; the tab and a second tab of erin's profile (open before the change) then show erin signed in, in
 * their documents (no reload by the driver), on a new session (the profile's cookie changed, it answers whoami, the old
 * one is refused); and the new password signs in (a fresh profile). The indexing preference and the tokens are
 * erin's. "Found" is a search by another member of the room (alice, lexical, through the API) for a word of erin's
 * message.
 * A token is used through the HTTP API (`whoami` with the bearer token); after revocation it is refused (401).
 */
import assert from "node:assert/strict";
import { decodeUeba, UEBA_MEDIA_TYPE } from "@ponygirls/blabber-api/BaboonSharedRuntime.js";
import { Identity } from "@ponygirls/blabber-api/blabber/api/Identity.js";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { BrowserContext, Locator, Page, WebSocket } from "playwright-core";
import { PLAIN_HTTP_COOKIE, readFailure, VERSION_HEADER } from "../../contract-suite/src/http.ts";
import { BlabberFailure, PROTOCOL_VERSION } from "../../contract-suite/src/client.ts";
import { accountMenu, loginCard, redacted, signInThroughPage, signOutThroughPage, userButton } from "../lib/browser.ts";
import { within } from "../lib/deadline.ts";
import { raw, requestId, uebaBody, type Device } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import { Authenticator } from "../lib/totp.ts";
import type { Scenario, World } from "../lib/world.ts";
import { randomBytes } from "node:crypto";

const never = new AbortController().signal;
const ERIN = "erin";
const FRANK = "frank";
const SIGNED_IN_BOUND_MS = 30_000;

const button = (page: Page | Locator, name: string) => page.getByRole("button", { name, exact: true });
const dialog = (page: Page, name: string) => page.getByRole("dialog", { name, exact: true });
const toast = (page: Page, text: string) => page.locator("[data-account-toasts]").getByText(text, { exact: true }).waitFor();
const section = (page: Page, view: string) => page.locator(`[data-account-outlet] section[data-view="${view}"]`);
const userRow = (page: Page, id: string) => section(page, "users").locator(`tr[data-row-id="${id}"]`);
async function accountNav(page: Page, label: string, view: string): Promise<void> {
  await page.getByRole("navigation", { name: "Account sections" }).getByRole("link", { name: label }).click();
  await section(page, view).waitFor();
}
/** The profile's session cookie (a secret of the run). */
async function sessionCookie(world: World, context: BrowserContext): Promise<string> {
  const cookie = (await context.cookies()).find((entry) => entry.name === PLAIN_HTTP_COOKIE);
  if (cookie === undefined) throw new assert.AssertionError({ message: "the profile holds no session cookie" });
  return world.secrets.add(cookie.value);
}
async function readKey(world: World, form: ReturnType<Page["locator"]>): Promise<Authenticator> {
  const key = (await form.locator("[data-account-totp-key]").innerText()).replace(/\s+/g, "");
  return new Authenticator(world.secrets.add(key), world.secrets);
}

/** Lexical search by `searcher` for `word` in `room`: the sequences of the hits. */
async function found(searcher: Device, room: string, word: string): Promise<number[]> {
  const result = await searcher.person().search(new SearchRequest(word, SearchMode.Lexical, room, undefined, undefined, false, false, 0, 10), never);
  return result.hits.map((hit) => hit.message.seq);
}

async function run(world: World, journal: Journal): Promise<void> {
  const fresh = () => world.secrets.add(randomBytes(18).toString("base64url"));
  const passwords = { erin: fresh(), erinChanged: fresh(), frank: fresh() };

  journal.step("the operator signs in through the page");
  const admin = await world.tab();
  await world.open(admin.page, "");
  await signInThroughPage(admin.page, "operator", world.password("operator"));
  await userButton(admin.page, "operator").waitFor();

  journal.step("sign-up: erin creates an account with an authenticator; it waits for approval");
  const erin = await world.tab();
  await world.open(erin.page, "");
  await loginCard(erin.page).getByRole("link", { name: "Create an account", exact: true }).click();
  const signup = erin.page.locator('form[data-view="signup"]');
  await signup.waitFor();
  const erinKey = await readKey(world, signup);
  await signup.getByLabel("Username", { exact: true }).fill(ERIN);
  await signup.getByLabel("E-mail", { exact: true }).fill(`${ERIN}@example.test`);
  await redacted(() => signup.getByLabel("Password", { exact: true }).fill(passwords.erin), "type erin's password into the sign-up form");
  const erinSetup = erinKey.setupCode();
  await redacted(() => signup.getByLabel("Enter the 6-digit code the app shows", { exact: true }).fill(erinSetup), "type erin's setup code");
  await button(signup, "Create account").click();
  await erin.page.locator('[data-view="signup-pending"]').getByRole("heading", { name: "Account created — waiting for approval" }).waitFor();

  journal.step("the operator approves erin in Users; erin signs in");
  await accountMenu(admin.page, "operator", "Users");
  await userRow(admin.page, ERIN).getByText("Pending approval", { exact: true }).waitFor();
  await button(userRow(admin.page, ERIN), `Approve ${ERIN}…`).click();
  await button(dialog(admin.page, `Application of “${ERIN}”`), "Approve").click();
  await toast(admin.page, `${ERIN} approved`);
  await userRow(admin.page, ERIN).getByText("Active", { exact: true }).waitFor();
  await button(erin.page.locator('[data-view="signup-pending"]'), "Go to sign-in").click();
  await signInThroughPage(erin.page, ERIN, passwords.erin);
  await userButton(erin.page, ERIN).waitFor();
  journal.check("erin: signed up, approved, signed in");

  journal.step("invitation: the operator creates frank's one-time link");
  await button(section(admin.page, "users"), "Enroll user").click();
  const enroll = admin.page.locator("form[data-account-enroll-form]");
  await enroll.getByLabel("Username", { exact: true }).fill(FRANK);
  await button(enroll, "Create invitation link").click();
  const panel = admin.page.locator("[data-account-link]").filter({ hasText: `Invitation link for “${FRANK}” — shown once` });
  await panel.waitFor();
  const link = world.secrets.add(await panel.getByLabel("One-time link", { exact: true }).inputValue());
  assert.ok(link.startsWith(`${world.origin}/#account-enroll=`), "the link is an enrollment fragment on the proxy's origin");
  await button(panel, "Copy link").click();
  await button(panel, "I have sent it").click();
  await button(dialog(admin.page, "Hide the link for good?"), "Yes, I have sent it").click();
  await panel.waitFor({ state: "detached" });

  journal.step("enrollment: frank redeems the link with an authenticator and is signed in");
  const frank = await world.tab();
  await redacted(() => frank.page.goto(link), "open frank's invitation link");
  const form = frank.page.locator('form[data-view="enrollment"]');
  await form.getByRole("heading", { name: "Finish setting up your account" }).waitFor();
  const frankKey = await readKey(world, form);
  await form.getByLabel("E-mail", { exact: true }).fill(`${FRANK}@example.test`);
  await redacted(() => form.getByLabel("Password", { exact: true }).fill(passwords.frank), "type frank's password into the enrollment form");
  const frankSetup = frankKey.setupCode();
  await redacted(() => form.getByLabel("Enter the 6-digit code the app shows", { exact: true }).fill(frankSetup), "type frank's setup code");
  // The requirement is set at enrollment: frank's key then proves itself once and signs in once, two steps of the window.
  await form.getByRole("checkbox", { name: /^Also require a code at every sign-in/ }).check();
  await button(form, "Create account and sign in").click();
  await userButton(frank.page, FRANK).waitFor({ timeout: SIGNED_IN_BOUND_MS });
  journal.check("frank: enrolled by invitation with an authenticator, a code required at every sign-in, signed in");

  journal.step("the profile: frank changes the e-mail; it persists");
  await accountMenu(frank.page, FRANK, "Account");
  const profile = section(frank.page, "profile");
  await profile.waitFor();
  const changedEmail = `${FRANK}.changed@example.test`;
  await profile.getByLabel("E-mail", { exact: true }).fill(changedEmail);
  await button(profile, "Save e-mail").click();
  await toast(frank.page, "E-mail saved");
  await frank.page.reload();
  await section(frank.page, "profile").waitFor();
  assert.equal(await section(frank.page, "profile").getByLabel("E-mail", { exact: true }).inputValue(), changedEmail, "the e-mail persists");

  journal.step("frank signs out and signs in with the second factor");
  await signOutThroughPage(frank.page, FRANK);
  await signInThroughPage(frank.page, FRANK, passwords.frank, () => frankKey.nextCode("sign-in second step"));
  await userButton(frank.page, FRANK).waitFor();
  journal.check("frank: signed in with password and code");

  journal.step("password change through the module (erin, an account without a second factor), with a second tab of erin's profile open");
  const second = await world.browsers.tab(erin.context, erin.errors);
  await world.open(second, "");
  await userButton(second, ERIN).waitFor();
  const before = await sessionCookie(world, erin.context);
  // A mark of each document: a reload would lose it (the driver reloads neither).
  for (const page of [erin.page, second]) await page.evaluate(() => { document.documentElement.dataset.integrationMark = "before the password change"; });
  await world.open(erin.page, "#account/password");
  const passwordSection = section(erin.page, "password");
  await passwordSection.waitFor();
  await redacted(() => passwordSection.getByLabel("Current password", { exact: true }).fill(passwords.erin), "type erin's current password");
  await redacted(() => passwordSection.getByLabel("New password", { exact: true }).fill(passwords.erinChanged), "type erin's new password");
  const changed = erin.page.waitForResponse((response) => new URL(response.url()).pathname === "/api/account/v1/profile/password");
  // Armed before the change, for each original page by itself: an authenticated request of the page answered 200 with
  // another cookie than the one before the change, and a live socket the page opens after it.
  const changeLines = world.env.requests.length;
  const own = [erin.page, second].map((page) => {
    const socket = new Promise<void>((resolve) => {
      const listener = (socket: WebSocket) => {
        if (new URL(socket.url()).pathname !== "/api/v1/live") return;
        page.off("websocket", listener);
        resolve();
      };
      page.on("websocket", listener);
    });
    const request = page.waitForResponse(async (response) => new URL(response.url()).pathname.startsWith("/api/v1/") && response.status() === 200
      && !(((await response.request().headerValue("cookie")) ?? "").includes(`${PLAIN_HTTP_COOKIE}=${before}`)), { timeout: SIGNED_IN_BOUND_MS });
    // Awaited below in order; a rejection before its turn (the scenario failed meanwhile) is not left unhandled.
    request.catch(() => undefined);
    return { socket, request };
  });
  await button(passwordSection, "Change password").click();
  const answer = await changed;
  assert.equal(answer.status(), 200, `the password change succeeded (${answer.status()})`);
  const after = await sessionCookie(world, erin.context);
  assert.notEqual(after, before, "the profile holds a new session cookie");
  const whoami = (cookie: string) => raw(world.env.ports.listener, "GET", "/api/v1/whoami", { Host: new URL(world.origin).host,
    Accept: UEBA_MEDIA_TYPE, [VERSION_HEADER]: PROTOCOL_VERSION, Cookie: `${PLAIN_HTTP_COOKIE}=${cookie}` }, null);
  const current = await whoami(after);
  assert.equal(current.status, 200, "the new session answers whoami");
  const replacement = decodeUeba(Identity.binCodec(), uebaBody(current)).tokenId;
  const stale = await whoami(before);
  assert.equal(stale.status, 401, "the session before the change is ended");
  assert.equal(readFailure(stale.status, uebaBody(stale)).code, "unauthorized");
  for (const [index, [name, page]] of ([["the tab", erin.page], ["the second tab", second]] as const).entries()) {
    const response = await own[index]!.request.catch((error: unknown) => { throw error instanceof Error && error.name === "TimeoutError" ? new assert.AssertionError({ message: `${name} made no authenticated request after the change within ${SIGNED_IN_BOUND_MS / 1000} s` }) : error; });
    assert.ok(((await response.request().headerValue("cookie")) ?? "").includes(`${PLAIN_HTTP_COOKIE}=${after}`), `${name}'s own request after the change carries the replacement session`);
    await within(own[index]!.socket, SIGNED_IN_BOUND_MS, `${name} opened no live socket after the change within ${SIGNED_IN_BOUND_MS / 1000} s`);
    // Signed in: erin's account button and no login card at once, in the same document (no reload).
    await page.waitForFunction((id) => document.querySelector(`button[aria-label="Account: ${id}"]`) !== null && document.querySelector("form[data-account-login]") === null,
      ERIN, { timeout: SIGNED_IN_BOUND_MS }).catch(() => { throw new assert.AssertionError({ message: `${name} is not signed in as erin within ${SIGNED_IN_BOUND_MS / 1000} s of the change` }); });
    assert.equal(await page.evaluate(() => document.documentElement.dataset.integrationMark ?? null), "before the password change", `${name} is the same document`);
  }
  // The pages' live sockets after the change, each on the replacement session (the server's upgrade lines name it).
  const upgradesAfter = () => world.env.requests.slice(changeLines).filter((line) => line.route === "live" && line.status === 101);
  await world.env.request(() => upgradesAfter().filter((line) => line.tokenId === replacement).length >= 2, SIGNED_IN_BOUND_MS, "two live upgrades on the replacement session", changeLines);
  const upgrades = upgradesAfter();
  assert.ok(upgrades.every((line) => line.tokenId === replacement), "every live upgrade after the change is on the replacement session");
  assert.equal(await sessionCookie(world, erin.context), after, "both tabs are on the new session (one profile, one cookie)");
  journal.check(`after the change each original page, by itself in its document: a request answered 200 with the replacement cookie and a new live socket; the server's upgrades after the change: ${upgrades.length}, each on the replacement session; the old session is refused (401); both pages show erin, signed in`);

  journal.step("the new password signs in (a fresh profile)");
  const later = await world.tab();
  await world.open(later.page, "");
  await signInThroughPage(later.page, ERIN, passwords.erinChanged);
  await userButton(later.page, ERIN).waitFor();
  journal.check("the new password signs in");

  journal.step("indexing: erin's message is found, then not after turning indexing off, then found again after turning it on");
  const room = world.unique("indexing");
  const word = `quartz${randomBytes(4).toString("hex")}`;
  world.secrets.add(word);
  const erinDevice = await world.deviceOf(later);
  const alice = await world.signedIn("alice");
  await erinDevice.person().join(new JoinRequest(room, "", undefined), never);
  await alice.person().join(new JoinRequest(room, "", undefined), never);
  const posted = await erinDevice.person().say(new SayRequest(room, [], world.body(`notes about ${word}`), undefined, requestId()), never);
  assert.deepEqual(await found(alice, room, word), [posted.seq], "found while indexing is on");
  await accountMenu(later.page, ERIN, "Account");
  const indexingCard = section(later.page, "profile").getByRole("region", { name: "Indexing", exact: true });
  const toggle = indexingCard.getByRole("checkbox", { name: "Index my data", exact: true });
  await indexingCard.getByText("On", { exact: true }).waitFor();
  await toggle.click();
  await button(dialog(later.page, "Turn indexing off?"), "Turn indexing off").click();
  await indexingCard.getByText("Off", { exact: true }).waitFor();
  assert.deepEqual(await found(alice, room, word), [], "not found while indexing is off");
  await toggle.click();
  await button(dialog(later.page, "Turn indexing on?"), "Turn indexing on").click();
  await indexingCard.getByText("On", { exact: true }).waitFor();
  assert.deepEqual(await found(alice, room, word), [posted.seq], "found again after indexing is on");
  journal.check("found, not found, found again");

  journal.step("token issue and revocation in Access tokens; the token is used and then refused");
  await accountNav(later.page, "Access tokens", "tokens");
  await button(later.page, "New token").first().click();
  const tokenForm = later.page.locator("form[data-account-token-form]");
  const tokenName = "integration probe";
  await tokenForm.getByLabel("Name", { exact: true }).fill(tokenName);
  await button(tokenForm, "Create token").click();
  const secretPanel = later.page.locator("[data-account-secret]");
  await secretPanel.waitFor();
  await button(secretPanel, "Reveal").click();
  const token = world.secrets.add(await secretPanel.getByLabel("One-time token secret", { exact: true }).inputValue());
  await button(secretPanel, "I have saved it").click();
  await button(dialog(later.page, "Hide the secret for good?"), "Yes, I have saved it").click();
  await secretPanel.waitFor({ state: "detached" });
  const identity = await world.session(token).whoami(never);
  assert.equal(identity.userId, ERIN, "the issued token is erin's");
  await button(later.page, `Revoke ${tokenName}`).click();
  await button(dialog(later.page, `Revoke “${tokenName}”?`), "Revoke token").click();
  await later.page.getByText("Revoked", { exact: false }).first().waitFor();
  const refused = await world.session(token).whoami(never).then(() => null, (error: unknown) => error);
  assert.ok(refused instanceof BlabberFailure && refused.status === 401, `the revoked token is refused (${refused instanceof BlabberFailure ? refused.status : "no failure"})`);
  journal.check("the token answered whoami as erin, and 401 after its revocation");
}

export const accountTransport: Scenario = {
  name: "account-transport",
  part: "A",
  criterion: "Sign-up or an invitation, enrollment with a second factor, sign-in with the second factor, the profile, a password change (after C3, the tab stays signed in: it and a second tab of the profile end signed in on the new session, without a reload by the driver), the indexing preference turned off and on (the account's messages are then not found, then found again), token issue and revocation: each through the shared account module in the browser against the native executable.",
  run,
};
