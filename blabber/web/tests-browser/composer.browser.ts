/**
 * The composer (U16): views 5a to 5m, 5o to 5w and 6a to 6f, the frozen retry, refusals by code and reason, and another
 * account signing in while a message is not confirmed. What was sent is read from the service: its log of `say` requests
 * (recipients, reply link, request id) and its record of the room; "one message" is the service's count. Messages are
 * found by their sequence or their state; no failure prints a message's text.
 */
import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import type { Page, Route } from "playwright-core";
import { Accept } from "@ponygirls/blabber-api/blabber/api/Accept.js";
import { Activity } from "@ponygirls/blabber-api/blabber/api/Activity.js";
import { openWorld, type World } from "./harness.ts";
import { chips, composer, composerError, fillIn, pendingIn, picker, puller, says, send, storedBy, textArea } from "./participants.ts";
import { audit, goOffline, main, message, redacted, same, scene, shows, text, timeline, until } from "./scenes.ts";

let world: World;
before(async () => { world = await openWorld(); });
after(async () => { await world.close(); });

const SAY = "**/api/v1/say";
const failure = (code: string, message: string, reason: string | null) => JSON.stringify({ code, message, reason });

/** Holds the page's `say` requests until `release`; they then reach the service. */
async function holdSays(page: Page): Promise<() => void> {
  let release: () => void = () => undefined;
  const held = new Promise<void>((resolve) => { release = resolve; });
  await page.route(SAY, async (route) => { await held; await route.continue(); });
  return release;
}
/** The connection fails after the request left: the service acts on it, the page gets no answer. */
async function loseAnswers(page: Page): Promise<void> {
  await page.route(SAY, async (route: Route) => { await route.fetch(); await route.abort("connectionreset"); });
}
async function write(page: Page, body: string): Promise<void> {
  await fillIn(textArea(page), body);
  await textArea(page).press("Enter");
}
/** Adds `handle` through the picker by the keyboard: typed, then ArrowDown at most once per option until the option is
 * the active one (the selection asserted, the active option announced), then Enter. */
async function pick(page: Page, typed: string, handle: string): Promise<void> {
  await fillIn(picker(page), typed);
  const option = page.getByRole("option", { name: new RegExp(`^${handle.replace("/", "\\/")}`) });
  await option.waitFor();
  const options = await page.getByRole("option").count();
  for (let presses = 0; presses < options && await option.getAttribute("aria-selected") !== "true"; presses++) await picker(page).press("ArrowDown");
  same(await option.getAttribute("aria-selected"), "true", "the option chosen is the active one");
  same(await picker(page).getAttribute("aria-activedescendant"), await option.getAttribute("id"), "the active option is announced");
  await picker(page).press("Enter");
  same((await chips(page)).includes(handle), true, "the chosen recipient is a chip");
}
const outlookOf = (page: Page, seq: number) => message(page, seq).locator(".msg-outlook");

test("5a, 5g, 6a, 5q: a room message: Sending…, then Sent as #n with the room's summary; the service holds one message, to the room; an attached session pulls it", async () => {
  await world.join("alice", "c-room");
  await world.join("carol", "c-room");
  const worker = await puller(world, "alice", "worker", "c-room", { activity: Activity.Idle });
  const reviewer = await puller(world, "bob", "reviewer", "c-room", { activity: Activity.Busy });
  await scene(world, "alice", "#/room/c-room", async ({ page }) => {
    await composer(page).waitFor();
    await composer(page).locator(".composer-own").filter({ hasText: "Your own agents in this room (1)" }).waitFor();
    same(await text(composer(page).locator(".to-chips")), "Room: everyone in c-room", "N26: the room as a chip");
    same(await textArea(page).getAttribute("placeholder"), "Message c-room", "the placeholder");
    const release = await holdSays(page);
    await write(page, "a note to the room");
    await pendingIn(page, "pending").waitFor();
    await shows(pendingIn(page, "pending"), "Sending…", "5g");
    same(await textArea(page).inputValue(), "", "the composer is empty again");
    release();
    await until(page, () => document.querySelector('[role="log"] article[data-state="pending"]') === null, "the pending message replaced");
    const [mine] = await storedBy(world, "alice", "c-room", "alice/human");
    assert.ok(mine !== undefined, "stored");
    await outlookOf(page, mine.seq).waitFor();
    same(await text(outlookOf(page, mine.seq)), `Sent as #${mine.seq} · 3 others: 1 busy, 1 idle; people: 1 away · your own agent alice/worker treats it as coming from you`, "6a");
    same(await timeline(page).locator(`[data-seq="${mine.seq}"]`).count(), 1, "shown once");
    const sent = says(world, "alice", "c-room");
    same(sent.map((request) => [request.to, request.replyTo]), [[[], null]], "the service received one say, to the room");
    same((await storedBy(world, "bob", "c-room", "alice/human")).length, 1, "one message in the service's record");
    same((await reviewer.pull(Activity.Busy)).filter((pulled) => pulled.kind === "Chat").map((pulled) => [pulled.seq, pulled.to]), [[mine.seq, []]], "the attached session pulls it");
    void worker;
    await page.unroute(SAY);
  });
});

test("5b, 5c, 6b: direct to two recipients through the picker; the outlook per recipient with a person; the service received exactly those two; Shift+Enter is a new line", async () => {
  await world.join("alice", "d-room");
  await world.join("carol", "d-room");
  const reviewer = await puller(world, "bob", "reviewer", "d-room", { activity: Activity.Idle });
  const bystander = await puller(world, "bob", "bystander", "d-room", { activity: Activity.Idle });
  await scene(world, "alice", "#/room/d-room", async ({ page }) => {
    await composer(page).waitFor();
    await page.getByRole("complementary", { name: "Roster" }).locator(".h-handle", { hasText: "bob/bystander" }).waitFor();
    await pick(page, "rev", reviewer.handle);
    await pick(page, "carol", "carol/human");
    same(await chips(page), [reviewer.handle, "carol/human"], "5b: two chips");
    same(await textArea(page).getAttribute("placeholder"), "Direct message", "the placeholder of a direct message");
    await fillIn(textArea(page), "line one");
    await textArea(page).press("Shift+Enter");
    await redacted(() => textArea(page).pressSequentially("line two"), "type into the field");
    same(says(world, "alice", "d-room").length, 0, "Shift+Enter did not send");
    await textArea(page).press("Enter");
    await until(page, () => document.querySelector(".msg-outlook") !== null, "the outlook line");
    const [mine] = await storedBy(world, "alice", "d-room", "alice/human");
    same(await text(outlookOf(page, mine!.seq)), `Sent as #${mine!.seq} · ${reviewer.handle}: will be woken · carol/human: a person, away`, "6b");
    same(says(world, "alice", "d-room").map((request) => request.to), [[reviewer.handle, "carol/human"]], "the service received the two recipients");
    same((await bystander.pull(Activity.Idle)).filter((pulled) => pulled.kind === "Chat").length, 0, "a session not addressed pulls nothing");
    same(await chips(page), [reviewer.handle, "carol/human"], "the recipients stay shown");
    // "Message directly" from the roster adds a recipient (9.7).
    await page.getByRole("button", { name: `Actions for ${bystander.handle}` }).click();
    await page.getByRole("menu", { name: `Actions for ${bystander.handle}` }).getByRole("menuitem", { name: "Message directly" }).click();
    same(await chips(page), [reviewer.handle, "carol/human", bystander.handle], "Message directly fills the recipients");
  });
});

test("5p, 5u, 5v, 5w, 5r, 6c to 6f: own agents before and after sending, by their activity", async () => {
  await world.join("alice", "own-room");
  const spent = await puller(world, "alice", "spent", "own-room", { activity: Activity.IdleBudgetSpent });
  const held = await puller(world, "alice", "held", "own-room", { activity: Activity.IdleHeld });
  const off = await puller(world, "alice", "off", "own-room", { activity: Activity.IdleNoWake });
  const others = await puller(world, "bob", "held", "own-room", { activity: Activity.IdleHeld });
  await scene(world, "alice", "#/room/own-room", async ({ page }) => {
    await composer(page).waitFor();
    await page.getByRole("complementary", { name: "Roster" }).locator(".h-handle", { hasText: others.handle }).waitFor();
    const lines = async () => composer(page).locator(".composer-own, .composer-note").evaluateAll((elements) => elements.map((element) => (element.textContent ?? "").trim()));
    const cases: Array<[typeof spent, string, string]> = [
      [spent, `${spent.handle} has spent its wake budget; your message restores it and wakes it.`, "wake budget restored, will be woken, treats it as coming from you"],
      [held, `${held.handle} is held: you aborted its run, or it restarted. It reads this when you type a prompt in its terminal; a message from here does not wake it.`, "held: waits for a prompt in its terminal, treats it as coming from you"],
      [off, `${off.handle} has waking by chat switched off; it reads this at its next run.`, "reads it at its next run, treats it as coming from you"],
    ];
    for (const [agent, state, outlook] of cases) {
      await pick(page, agent.handle.split("/")[1]!, agent.handle);
      same(await lines(), [`${agent.handle} is your own agent: it treats this as coming from you, and it may change what it is working on.`, state], `5p and the Q213 line of ${agent.handle}`);
      if (agent === held) assert.equal(await composer(page).locator(".composer-held").count(), 1, "5v: the attention colour");
      await write(page, `to ${agent.handle}`);
      await until(page, (seq) => document.querySelectorAll(".msg-outlook").length === seq, "the outlook line", cases.indexOf(cases.find(([candidate]) => candidate === agent)!) + 1);
      const mine = (await storedBy(world, "alice", "own-room", "alice/human")).at(-1)!;
      same(await text(outlookOf(page, mine.seq)), `Sent as #${mine.seq} · ${agent.handle}: ${outlook}`, `6c to 6e (${agent.handle})`);
      await composer(page).getByRole("button", { name: `Remove ${agent.handle} from recipients` }).click();
    }
    await pick(page, "bob", others.handle);
    same(await lines(), [], "5r: no own agent addressed, no line");
    await write(page, "to another account's held session");
    await until(page, () => document.querySelectorAll(".msg-outlook").length === 4, "the outlook line");
    const mine = (await storedBy(world, "alice", "own-room", "alice/human")).at(-1)!;
    same(await text(outlookOf(page, mine.seq)), `Sent as #${mine.seq} · ${others.handle}: idle, will not wake`, "6f");
    same(says(world, "alice", "own-room").map((request) => request.to), [[spent.handle], [held.handle], [off.handle], [others.handle]], "each to the one chosen");
  });
});

test("5d, 5e, 5s, 5t, 5f: replies: the participants without the person and without who left; R14 in the picker; Send without the reply link; Escape", async () => {
  await world.join("alice", "r-room");
  await world.join("carol", "r-room");
  const reviewer = await puller(world, "bob", "reviewer", "r-room", { activity: Activity.Idle });
  const flaky = await puller(world, "bob", "flaky", "r-room");
  const ci = await puller(world, "ci", "runner", "r-room", { activity: Activity.Idle });
  const direct = await reviewer.post("is the flaky test kept out?", ["alice/human", "carol/human", flaky.handle]);
  const lonely = await flaky.post("retried three times", ["alice/human"]);
  const roomNote = await reviewer.post("a note to the room");
  await flaky.detach();
  await scene(world, "alice", "#/room/r-room", async ({ page }) => {
    await message(page, roomNote).waitFor();
    await page.getByRole("complementary", { name: "Roster" }).locator(".roster-left").waitFor();
    // 5e: a direct message of three participants of whom one left.
    await message(page, direct).hover();
    await message(page, direct).getByRole("button", { name: `Reply to message ${direct}` }).click();
    same(await text(composer(page).locator(".composer-reply")), `Replying to #${direct} ${reviewer.handle}: is the flaky test kept out? Send without the reply link`, "the reply bar");
    same(await chips(page), [reviewer.handle, "carol/human"], "choice 8: the participants without the person and without who left");
    await shows(composer(page), `${flaky.handle} took part but has left the room; it was taken out of the recipients.`, "who left is named");
    await shows(composer(page), "A reply to a direct message can only go to the accounts that took part (bob, alice and carol): their active sessions and persons. Nobody else and not the room.", "the lock line");
    assert.equal(await textArea(page).evaluate((element) => element === document.activeElement), true, "the text area has the focus");
    // 5s: the picker lists the room and other accounts as unavailable, with the reason.
    await picker(page).click();
    await page.getByRole("option", { name: /^Room: everyone in r-room/ }).waitFor();
    same(await page.getByRole("option", { name: /^Room: everyone in r-room/ }).getAttribute("aria-disabled"), "true", "the room unavailable");
    const ciOption = page.getByRole("option", { name: new RegExp(`^${ci.handle}`) });
    same([await ciOption.getAttribute("aria-disabled"), await text(ciOption.locator("span").last())], ["true", `not available: ci did not take part in #${direct}`], "another account unavailable, with the reason");
    await picker(page).press("Escape");
    assert.equal(await page.getByRole("listbox").count(), 0, "Escape closes the list first");
    await write(page, "kept out until 2.5");
    await until(page, () => document.querySelectorAll(".msg-outlook").length === 1, "the reply confirmed");
    // 5t: without the reply link, the recipients are free again.
    await message(page, direct).hover();
    await message(page, direct).getByRole("button", { name: `Reply to message ${direct}` }).click();
    await composer(page).getByRole("button", { name: "Send without the reply link" }).click();
    assert.equal(await composer(page).locator(".composer-reply").count(), 0, "the reference is gone");
    await shows(composer(page), `The reply link to #${direct} was removed: this is a new message, and any participant or the room can be addressed.`, "5t's note");
    await pick(page, "runner", ci.handle);
    await write(page, "now for the runner too");
    await until(page, () => document.querySelectorAll(".msg-outlook").length === 2, "the unlinked message confirmed");
    // 5d: a reply to a room message goes to the room; Escape clears the reference.
    for (const handle of await chips(page)) await composer(page).getByRole("button", { name: `Remove ${handle} from recipients` }).click();
    await message(page, roomNote).hover();
    await message(page, roomNote).getByRole("button", { name: `Reply to message ${roomNote}` }).click();
    same(await text(composer(page).locator(".to-chips")), "Room: everyone in r-room", "to the room");
    await textArea(page).press("Escape");
    assert.equal(await composer(page).locator(".composer-reply").count(), 0, "Escape cleared the reference");
    await message(page, roomNote).hover();
    await message(page, roomNote).getByRole("button", { name: `Reply to message ${roomNote}` }).click();
    await write(page, "agreed");
    await until(page, () => document.querySelectorAll(".msg-outlook").length === 3, "the room reply confirmed");
    same(says(world, "alice", "r-room").map((request) => [request.to, request.replyTo]), [
      [[reviewer.handle, "carol/human"], direct], [[reviewer.handle, "carol/human", ci.handle], null], [[], roomNote],
    ], "what the service received for each");
    same((await ci.pull(Activity.Idle)).filter((pulled) => pulled.sender === "alice/human").map((pulled) => pulled.replyTo ?? null), [null, roomNote], "the other account's session got only the unlinked message and the room reply");
    // 5f: the only other participant left: nobody preset; Send waits for a recipient.
    await message(page, lonely).hover();
    await message(page, lonely).getByRole("button", { name: `Reply to message ${lonely}` }).click();
    await shows(composer(page), `${flaky.handle}, the only other participant, has left the room, so nobody is preset. Choose an active session or person of bob or alice, or send without the reply link.`, "5f's note");
    same(await text(composer(page).locator(".to-chips")), "Room: not available for a reply to a direct message", "the room chip unavailable");
    await fillIn(textArea(page), "anyone?");
    await shows(composer(page).locator(".composer-why"), "Choose a recipient", "Send waits for a recipient");
    assert.equal(await send(page).isDisabled(), true, "Send disabled");
  });
});

test("5h: Not confirmed: the connection failed after the request left; Retry sends the same request; one message, also after an archive", async () => {
  await world.join("alice", "h-room");
  const reader = await puller(world, "bob", "reader", "h-room", { activity: Activity.Idle });
  await scene(world, "alice", "#/room/h-room", async ({ page }) => {
    await composer(page).waitFor();
    await page.getByRole("complementary", { name: "Roster" }).locator(".h-handle", { hasText: reader.handle }).waitFor();
    await pick(page, "reader", reader.handle);
    await loseAnswers(page);
    await write(page, "exactly once, please");
    const uncertain = pendingIn(page, "uncertain");
    await uncertain.waitFor();
    await shows(uncertain, "Not confirmed", "the title");
    await shows(uncertain, "The connection failed after the message was sent; the server may have stored it. Retry sends the same message again and cannot post it twice.", "N2's words");
    assert.equal(await uncertain.getByRole("button", { name: "Copy text" }).count(), 1, "Copy text");
    same((await storedBy(world, "alice", "h-room", "alice/human")).length, 1, "the server stored it");
    // The composer moves on; the frozen message does not follow it.
    await composer(page).getByRole("button", { name: `Remove ${reader.handle} from recipients` }).click();
    await fillIn(textArea(page), "a new draft");
    await world.archive("h-room", true);
    await page.unroute(SAY);
    await uncertain.getByRole("button", { name: "Retry" }).click();
    await until(page, () => document.querySelector('[role="log"] article[data-state="uncertain"]') === null, "confirmed");
    const [mine] = await storedBy(world, "alice", "h-room", "alice/human");
    await outlookOf(page, mine!.seq).waitFor();
    same(await text(outlookOf(page, mine!.seq)), `Sent as #${mine!.seq} · ${reader.handle}: will be woken`, "the stored outlooks replayed");
    const sent = says(world, "alice", "h-room");
    same(sent.length, 2, "two requests");
    same([sent[1]!.to, sent[1]!.replyTo, sent[1]!.requestId, sent[1]!.body === sent[0]!.body], [sent[0]!.to, sent[0]!.replyTo, sent[0]!.requestId, true], "the retry is the same request");
    same(sent[0]!.to, [reader.handle], "with the recipients shown at Send");
    same((await storedBy(world, "bob", "h-room", "alice/human")).length, 1, "one message in the service's record");
    await composer(page).waitFor({ state: "detached" });
    await shows(main(page), "This room is archived. Its history stays readable; nobody can post or join.", "5o once the archive is read");
  });
});

test("5j, 5k, 5l, 5i, 413, reply-audience, an unknown reason: refusals in place, by code and reason; the frozen text comes back", async () => {
  await world.join("alice", "x-room");
  const leaving = await puller(world, "bob", "leaving", "x-room", { activity: Activity.Idle });
  await scene(world, "alice", "#/room/x-room", async ({ page }) => {
    await composer(page).waitFor();
    // 5j: the byte counter from 7/8 of the limit; beyond it, Send is disabled with the words; nothing is sent.
    await fillIn(textArea(page), "a".repeat(7_167));
    assert.equal(await composer(page).locator(".byte-count").count(), 0, "no counter below 7,168 bytes");
    await fillIn(textArea(page), "a".repeat(9_412));
    same(await text(composer(page).locator(".byte-count")), "9,412 / 8,192 bytes", "N4: the counter");
    same(await composer(page).locator(".byte-count").getAttribute("class"), "byte-count is-over", "over the limit");
    same(await text(composerError(page)), "Too large: 9,412 bytes; a message may have at most 8,192 bytes.", "5j");
    assert.equal(await send(page).isDisabled(), true, "Send disabled");
    // 5k: the same text twice within the window.
    await write(page, "the same words");
    await until(page, () => document.querySelectorAll(".msg-outlook").length === 1, "the first confirmed");
    await write(page, "the same words");
    await composerError(page).waitFor();
    same(await text(composerError(page)), "You sent the same text less than a minute ago. Change it, or wait.", "5k");
    same(await textArea(page).inputValue(), "the same words", "the text came back");
    // 5l: a recipient that left.
    await fillIn(textArea(page), "");
    await pick(page, "leaving", leaving.handle);
    await leaving.detach();
    await write(page, "to one who left");
    await shows(composerError(page), `${leaving.handle} has left the room. Remove it from the recipients to send.`, "5l");
    same(await chips(page), [leaving.handle], "the frozen recipients came back");
    await composer(page).getByRole("button", { name: `Remove ${leaving.handle} from recipients` }).click();
    assert.equal(await composerError(page).count(), 0, "a change of the draft clears the refusal");
    // P2: removing the last recipient leaves a direct draft without a recipient, never a room message.
    await shows(composer(page).locator(".composer-why"), "Choose a recipient, or the room", "Send waits for a choice");
    assert.equal(await send(page).isDisabled(), true, "Send disabled");
    const before5l = says(world, "alice", "x-room").length;
    await textArea(page).press("Enter");
    same(says(world, "alice", "x-room").length, before5l, "Enter sends nothing");
    await composer(page).getByRole("button", { name: "Choose the room: everyone in x-room" }).click();
    same(await text(composer(page).locator(".to-chips")), "Room: everyone in x-room", "the room, chosen explicitly");
    // Refusals the page itself prevents, answered by the server: by code first, then reason; else the server's message.
    const answered: Array<[number, string, Record<string, string>, string]> = [
      [413, failure("too-large", "body too large", null), {}, "Too large: 5 bytes; a message may have at most 8,192 bytes."],
      [400, failure("invalid", "a reply to a direct message can only be addressed to its participants", "reply-audience"), {}, "a reply to a direct message can only be addressed to its participants"],
      [409, failure("conflict", "a refusal this page does not know", "a-reason-of-tomorrow"), {}, "a refusal this page does not know"],
      [400, failure("invalid", "duplicate-body is no reason of invalid", "duplicate-body"), {}, "duplicate-body is no reason of invalid"],
      [429, failure("rate-limited", "too many posts", null), { "Retry-After": "34" }, "Rate limit: 20 messages per minute. You can send again in 34 s."],
    ];
    for (const [status, body, headers, words] of answered) {
      await page.route(SAY, (route) => route.fulfill({ status, contentType: "application/json", headers, body }));
      await write(page, "small");
      await shows(composerError(page), words, `the words of ${status}`);
      same(await textArea(page).inputValue(), "small", "the text came back");
      await page.unroute(SAY);
      if (status !== 429) await fillIn(textArea(page), "");
    }
    // 5i: Send waits for Retry-After, whatever asks; the wait runs on the page's clock.
    assert.equal(await send(page).isDisabled(), true, "Send disabled during the wait");
    const before = says(world, "alice", "x-room").length;
    await textArea(page).press("Enter");
    same(says(world, "alice", "x-room").length, before, "Enter sends nothing during the wait");
    await world.advance(34_000);
    await until(page, () => !(document.querySelector('form[data-composer] button[type="submit"]') as HTMLButtonElement).disabled, "Send enabled after the wait");
    assert.equal(await composerError(page).count(), 0, "the wait's words are gone");
  });
});

test("rate-limited for every trigger: during Retry-After, Retry of a message not confirmed waits and shows the wait", async () => {
  await world.join("alice", "paced");
  await scene(world, "alice", "#/room/paced", async ({ page }) => {
    await composer(page).waitFor();
    await loseAnswers(page);
    await write(page, "not confirmed first");
    await pendingIn(page, "uncertain").waitFor();
    await page.unroute(SAY);
    await page.route(SAY, (route) => route.fulfill({ status: 429, contentType: "application/json", headers: { "Retry-After": "20" }, body: failure("rate-limited", "too many posts", null) }));
    await write(page, "then refused");
    await composerError(page).waitFor();
    const retry = pendingIn(page, "uncertain").getByRole("button", { name: /^Retry/ });
    same([await retry.isDisabled(), await text(retry)], [true, "Retry in 20 s"], "Retry waits for the server's deadline");
    const before = says(world, "alice", "paced").length;
    await page.unroute(SAY);
    await world.advance(20_000);
    await until(page, () => !(document.querySelector('[role="log"] article[data-state="uncertain"] .notice-actions button') as HTMLButtonElement).disabled, "Retry enabled");
    same(says(world, "alice", "paced").length, before, "nothing sent during the wait");
    await retry.click();
    await until(page, () => document.querySelector('[role="log"] article[data-state="uncertain"]') === null, "confirmed by the replay");
    same((await storedBy(world, "alice", "paced", "alice/human")).length, 1, "one message");
  });
});

test("5m: offline: Send disabled with the reason, the draft kept; 5o: an archived room replaces the composer", async () => {
  await world.join("alice", "m-room");
  await world.join("alice", "o-room");
  await world.archive("o-room", true);
  await scene(world, "alice", "#/room/m-room", async ({ page }) => {
    await composer(page).waitFor();
    await fillIn(textArea(page), "a draft while offline");
    await goOffline(world, page, "alice");
    await shows(composer(page).locator(".composer-why"), "Offline: your draft is kept", "5m");
    assert.equal(await send(page).isDisabled(), true, "Send disabled");
    same(await textArea(page).inputValue(), "a draft while offline", "the draft is kept");
    await page.evaluate(() => { location.hash = "#/room/o-room"; });
    await shows(main(page).getByRole("region", { name: "Composer" }), "This room is archived. Its history stays readable; nobody can post or join.", "5o");
    await page.evaluate(() => { location.hash = "#/room/m-room"; });
    same(await textArea(page).inputValue(), "a draft while offline", "the draft of the room is there on return (9.6)");
  });
});

test("3e with a message not confirmed: another account signs in in this browser; the Retry is refused (actor-mismatch); bob sees nothing of alice's; nothing is stored under bob", async () => {
  await world.join("alice", "e-room");
  await world.join("bob", "e-room");
  await scene(world, "alice", "#/room/e-room", async ({ page, context }) => {
    await composer(page).waitFor();
    await loseAnswers(page);
    await write(page, "alice's unconfirmed words");
    await pendingIn(page, "uncertain").waitFor();
    await page.unroute(SAY);
    await fillIn(textArea(page), "alice's draft");
    await audit(page, "while a draft and a message not confirmed are shown");
    await world.signIn(context, "bob");
    await pendingIn(page, "uncertain").getByRole("button", { name: "Retry" }).click();
    await shows(main(page), "You are now signed in as bob. What was shown for alice has been cleared, with alice's drafts and unconfirmed messages.", "3e");
    assert.equal(await page.getByRole("log").count(), 0, "the room list, not alice's room");
    await page.evaluate(() => { location.hash = "#/room/e-room"; });
    await composer(page).waitFor();
    same(await textArea(page).inputValue(), "", "bob's composer holds nothing of alice's");
    assert.equal(await pendingIn(page, "uncertain").count(), 0, "no message of alice's offered to bob");
    same(says(world, "bob", "e-room").length, 0, "no say was admitted under bob");
    same((await storedBy(world, "bob", "e-room", "alice/human")).length, 1, "only alice's first send, which the server had stored");
    await audit(page, "after another account signed in");
    await page.getByRole("button", { name: "Account: bob" }).click();
    await page.getByRole("menu", { name: "Account" }).getByRole("menuitem", { name: "Sign out" }).click();
    await page.locator("form[data-account-login]").waitFor();
    await audit(page, "after sign-out");
  });
});

test("invalid-response: a say answered with a body that is not its result, or a refusal that is not a Failure, is Not confirmed, never a refusal; Retry yields one message", async () => {
  await world.join("alice", "askew-room");
  await scene(world, "alice", "#/room/askew-room", async ({ page }) => {
    await composer(page).waitFor();
    const bodies: Array<[number, string]> = [[200, JSON.stringify({ seq: "not a number" })], [409, JSON.stringify({ code: "conflict", message: "no reason member" })]];
    for (const [index, [status, body]] of bodies.entries()) {
      // The service acts on the request; its answer is replaced by one of the wrong shape.
      await page.route(SAY, async (route) => { await route.fetch(); await route.fulfill({ status, contentType: "application/json", body }); });
      await write(page, `askew ${index}`);
      const uncertain = pendingIn(page, "uncertain");
      await uncertain.waitFor();
      await shows(uncertain, "The server's answer did not confirm the message; the server may have stored it. Retry sends the same message again and cannot post it twice.", `the words of an unclear answer (${status})`);
      assert.equal(await composerError(page).count(), 0, `no refusal in the composer (${status})`);
      await page.unroute(SAY);
      await uncertain.getByRole("button", { name: "Retry" }).click();
      await until(page, () => document.querySelector('[role="log"] article[data-state="uncertain"]') === null, "confirmed by the replay");
      same((await storedBy(world, "alice", "askew-room", "alice/human")).length, index + 1, `one message per act of sending (${status})`);
      same(new Set(says(world, "alice", "askew-room").slice(index * 2).map((request) => request.requestId)).size, 1, "the retry with the same request id");
    }
    // A join answered with a body of the wrong shape: no answer the page can read, never a refusal.
    await page.route("**/api/v1/join", (route) => route.fulfill({ status: 200, contentType: "application/json", body: "{}" }));
    await page.evaluate(() => { location.hash = "#/rooms"; });
    const form = page.getByRole("form", { name: "Join or create a room" });
    await fillIn(form.getByLabel("Room id"), "askew-join");
    await form.getByRole("button", { name: "Join", exact: true }).click();
    await shows(form.getByRole("alert"), "The server's answer could not be read. Try again.", "the join's words");
    await page.unroute("**/api/v1/join");
  });
});

test("closing the tab with a message not confirmed asks first (9.6)", async () => {
  await world.join("alice", "closing-room");
  await scene(world, "alice", "#/room/closing-room", async ({ page, context, errors }) => {
    await composer(page).waitFor();
    await loseAnswers(page);
    await write(page, "unconfirmed at closing");
    await pendingIn(page, "uncertain").waitFor();
    const asked = new Promise<string>((resolve) => page.once("dialog", (dialog) => { resolve(dialog.type()); void dialog.dismiss(); }));
    await page.close({ runBeforeUnload: true });
    same(await asked, "beforeunload", "the browser asks before the tab closes");
    // A tab with nothing unconfirmed closes without asking.
    const other = await world.tab(context, errors, 0);
    await other.goto(`${world.origin}/#/room/closing-room`);
    await composer(other).waitFor();
    await fillIn(textArea(other), "only a draft");
    let dialogs = 0;
    other.on("dialog", (dialog) => { dialogs++; void dialog.dismiss(); });
    await other.close({ runBeforeUnload: true });
    await other.waitForEvent("close");
    same(dialogs, 0, "a draft alone does not ask (9.6)");
  });
});
