/**
 * The real account transport, with imperative accounts on (U19's table): sign-up and an invitation, enrollment with a
 * second factor, sign-in with the second factor, the profile, a password change, the indexing preference turned off and
 * on (the account's messages are then not found, then found again), token issue and revocation: each through the shared
 * account module in the browser against the native executable, behind the proxy.
 *
 * Readings (README "Readings of the block"): both sign-up (erin, approved by the operator) and an invitation (frank) are
 * run; "enrollment with a second factor" is the invitation's redemption with an authenticator set up, and frank then
 * requires a code at every sign-in, so that "sign-in with the second factor" is a sign-in through the login card's
 * second step. The password change passes when the change succeeds and the new password signs in (a fresh profile);
 * whether the tab stays signed in afterwards is journaled as an observation, not judged (the owner's open decision).
 * "Found" is a search by another member of the room (alice, lexical, through the API) for a word of frank's message.
 * A token is used through the HTTP API (`whoami` with the bearer token); after revocation it is refused (401).
 */
import assert from "node:assert/strict";
import { JoinRequest } from "@ponygirls/blabber-api/blabber/api/JoinRequest.js";
import { SayRequest } from "@ponygirls/blabber-api/blabber/api/SayRequest.js";
import { SearchRequest } from "@ponygirls/blabber-api/blabber/api/SearchRequest.js";
import { SearchMode } from "@ponygirls/blabber-api/blabber/api/SearchMode.js";
import type { Locator, Page } from "playwright-core";
import { BlabberFailure } from "../../contract-suite/src/client.ts";
import { accountMenu, loginCard, signInThroughPage, signOutThroughPage, userButton } from "../lib/browser.ts";
import { requestId, type Device } from "../lib/http.ts";
import type { Journal } from "../lib/journal.ts";
import { Authenticator } from "../lib/totp.ts";
import type { Scenario, World } from "../lib/world.ts";
import { randomBytes } from "node:crypto";

const never = new AbortController().signal;
const ERIN = "erin";
const FRANK = "frank";
const SIGNED_IN_BOUND_MS = 30_000;
/** How long the password change's observation waits for the tab to be signed in again (it is not judged). */
const OBSERVATION_BOUND_MS = 10_000;

const button = (page: Page | Locator, name: string) => page.getByRole("button", { name, exact: true });
const dialog = (page: Page, name: string) => page.getByRole("dialog", { name, exact: true });
const toast = (page: Page, text: string) => page.locator("[data-account-toasts]").getByText(text, { exact: true }).waitFor();
const section = (page: Page, view: string) => page.locator(`[data-account-outlet] section[data-view="${view}"]`);
const userRow = (page: Page, id: string) => section(page, "users").locator(`tr[data-row-id="${id}"]`);
async function accountNav(page: Page, label: string, view: string): Promise<void> {
  await page.getByRole("navigation", { name: "Account sections" }).getByRole("link", { name: label }).click();
  await section(page, view).waitFor();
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
  const passwords = { erin: fresh(), frank: fresh(), frankChanged: fresh() };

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
  await signup.getByLabel("Password", { exact: true }).fill(passwords.erin);
  await signup.getByLabel("Enter the 6-digit code the app shows", { exact: true }).fill(erinKey.setupCode());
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
  await frank.page.goto(link);
  const form = frank.page.locator('form[data-view="enrollment"]');
  await form.getByRole("heading", { name: "Finish setting up your account" }).waitFor();
  const frankKey = await readKey(world, form);
  await form.getByLabel("E-mail", { exact: true }).fill(`${FRANK}@example.test`);
  await form.getByLabel("Password", { exact: true }).fill(passwords.frank);
  await form.getByLabel("Enter the 6-digit code the app shows", { exact: true }).fill(frankKey.setupCode());
  await button(form, "Create account and sign in").click();
  await userButton(frank.page, FRANK).waitFor({ timeout: SIGNED_IN_BOUND_MS });
  journal.check("frank: enrolled by invitation with an authenticator, signed in");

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

  journal.step("frank requires a code at every sign-in, signs out, and signs in with the second factor");
  await accountNav(frank.page, "Two-factor", "two-factor");
  await section(frank.page, "two-factor").getByRole("checkbox", { name: /^Require a code at every sign-in/ }).click();
  const confirm = dialog(frank.page, "Require a code at every sign-in?");
  await confirm.getByLabel("Authenticator code", { exact: true }).fill(await frankKey.nextCode(journal, "require a code"));
  await button(confirm, "Require codes").click();
  await toast(frank.page, "Codes are now required at sign-in");
  await signOutThroughPage(frank.page, FRANK);
  await signInThroughPage(frank.page, FRANK, passwords.frank, () => frankKey.nextCode(journal, "sign-in second step"));
  await userButton(frank.page, FRANK).waitFor();
  journal.check("frank: signed in with password and code");

  journal.step("password change through the module");
  await world.open(frank.page, "#account/password");
  const passwordSection = section(frank.page, "password");
  await passwordSection.waitFor();
  await passwordSection.getByLabel("Current password", { exact: true }).fill(passwords.frank);
  await passwordSection.getByLabel("New password", { exact: true }).fill(passwords.frankChanged);
  const changed = frank.page.waitForResponse((response) => new URL(response.url()).pathname === "/api/account/v1/profile/password");
  await button(passwordSection, "Change password").click();
  const answer = await changed;
  assert.equal(answer.status(), 200, `the password change succeeded (${answer.status()})`);
  // Observation only (not judged): what the tab shows first, and whether it is signed in as frank within the bound.
  const first = await Promise.race([
    loginCard(frank.page).waitFor().then(() => "the login card", () => "neither the login card nor the notice"),
    frank.page.getByText("Password changed.", { exact: false }).waitFor().then(() => "the notice \"Password changed.\"", () => "neither the login card nor the notice"),
  ]);
  const settled = await userButton(frank.page, FRANK).waitFor({ timeout: OBSERVATION_BOUND_MS }).then(() => "signed in as frank", () => `not signed in within ${OBSERVATION_BOUND_MS / 1000} s`);
  const cookieWorks = (await frank.context.request.get(`${world.origin}/api/v1/whoami`, { headers: { "X-Blabber-Version": "0.2.0" } })).status();
  journal.observation(`after the password change the tab first showed ${first}; then ${settled}, showing ${await loginCard(frank.page).count() > 0 ? "the login card" : "no login card"}; the profile's cookie answers whoami with ${cookieWorks}`);

  journal.step("the new password signs in (a fresh profile, with the code)");
  const later = await world.tab();
  await world.open(later.page, "");
  await signInThroughPage(later.page, FRANK, passwords.frankChanged, () => frankKey.nextCode(journal, "sign-in with the new password"));
  await userButton(later.page, FRANK).waitFor();
  journal.check("the new password signs in");

  journal.step("indexing: frank's message is found, then not after turning indexing off, then found again after turning it on");
  const room = world.unique("indexing");
  const word = `quartz${randomBytes(4).toString("hex")}`;
  world.secrets.add(word);
  const frankDevice = await world.deviceOf(later);
  const alice = await world.signedIn("alice");
  await frankDevice.person().join(new JoinRequest(room, "", undefined), never);
  await alice.person().join(new JoinRequest(room, "", undefined), never);
  const posted = await frankDevice.person().say(new SayRequest(room, [], world.body(`notes about ${word}`), undefined, requestId()), never);
  assert.deepEqual(await found(alice, room, word), [posted.seq], "found while indexing is on");
  await accountMenu(later.page, FRANK, "Account");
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
  assert.equal(identity.userId, FRANK, "the issued token is frank's");
  await button(later.page, `Revoke ${tokenName}`).click();
  await button(dialog(later.page, `Revoke “${tokenName}”?`), "Revoke token").click();
  await later.page.getByText("Revoked", { exact: false }).first().waitFor();
  const refused = await world.session(token).whoami(never).then(() => null, (error: unknown) => error);
  assert.ok(refused instanceof BlabberFailure && refused.status === 401, `the revoked token is refused (${refused instanceof BlabberFailure ? refused.status : "no failure"})`);
  journal.check("the token answered whoami as frank, and 401 after its revocation");
}

export const accountTransport: Scenario = {
  name: "account-transport",
  part: "A",
  criterion: "Sign-up or an invitation, enrollment with a second factor, sign-in with the second factor, the profile, a password change (after C3, the tab stays signed in: recorded as an observation, not judged), the indexing preference turned off and on (the account's messages are then not found, then found again), token issue and revocation: each through the shared account module in the browser against the native executable.",
  run,
};
